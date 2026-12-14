package com.example.engine

import com.example.data.AutomationConfig
import com.example.data.ConfigRepository
import com.example.data.db.ActionLog
import com.example.data.db.ActionType
import com.example.data.db.TaskQueueDao
import com.example.network.FollowResult
import com.example.network.FriendshipState
import com.example.network.IgErrorCode
import com.example.network.InstagramHttpClient
import com.example.network.Page
import com.example.network.PrErrorCode
import com.example.network.PrSocialHttpClient
import com.example.network.ServicesFetchOutcome
import com.example.network.SessionInfo
import com.example.network.UidLookupResult
import com.example.network.UnfollowResult
import com.example.network.extractInstagramUsername
import com.example.network.instagramFollows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.ThreadLocalRandom

sealed class EngineState {
    data object Idle : EngineState()
    data class Following(val current: String, val followingCount: Int) : EngineState()
    data object WaitingForUnfollow : EngineState()
    data class Unfollowing(val current: String, val remaining: Int) : EngineState()
    data class Paused(
        val reason: String,
        val requiresApiConfig: Boolean = false,
        val requiresBrowserVerify: Boolean = false,
    ) : EngineState()

    data class Throttled(val retryAfterMs: Long) : EngineState()
    data object Stopped : EngineState()
}

class AutomationEngine(
    private val configRepository: ConfigRepository,
    private val dao: TaskQueueDao,
    private val igClient: InstagramHttpClient,
    private val prClient: PrSocialHttpClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private val _tokenInvalidFlag = MutableStateFlow(false)
    val tokenInvalidFlag: StateFlow<Boolean> = _tokenInvalidFlag.asStateFlow()

    private val manualPause = MutableStateFlow(false)

    private var engineJob: Job? = null
    private var consecutiveThrottles = 0
    private var lastAlertHandler: ((title: String, message: String, openBrowser: Boolean, openApi: Boolean) -> Unit)? = null

    fun setAlertHandler(handler: (title: String, message: String, openBrowser: Boolean, openApi: Boolean) -> Unit) {
        lastAlertHandler = handler
    }

    fun isRunning(): Boolean = engineJob?.isActive == true

    fun start() {
        if (engineJob?.isActive == true) {
            if (manualPause.value) {
                manualPause.value = false
            }
            return
        }
        manualPause.value = false
        consecutiveThrottles = 0
        _tokenInvalidFlag.value = false
        _state.value = EngineState.Idle
        engineJob = scope.launch {
            runLoop()
        }
    }

    fun pause(reason: String = "Paused by user") {
        manualPause.value = true
        _state.value = EngineState.Paused(reason = reason)
    }

    fun resume() {
        manualPause.value = false
        _tokenInvalidFlag.value = false
        if (engineJob?.isActive != true) {
            start()
        } else {
            _state.value = EngineState.Idle
        }
    }

    fun stop() {
        manualPause.value = false
        engineJob?.cancel()
        engineJob = null
        _state.value = EngineState.Stopped
    }

    private suspend fun runLoop() {
        dao.log(ActionLog(type = ActionType.ENGINE, username = "-", result = "STARTED"))
        try {
            while (true) {
                if (manualPause.value) {
                    _state.value = EngineState.Paused("Paused by user")
                    manualPause.filter { !it }.first()
                    continue
                }

                val config = configRepository.configState.value

                if (config.prApiToken.isBlank() || config.prApiBaseUrl.isBlank()) {
                    _tokenInvalidFlag.value = true
                    _state.value = EngineState.Paused(
                        reason = "no pr.social token",
                        requiresApiConfig = true,
                    )
                    awaitPrApiConfigChange(config)
                    continue
                }

                if (config.igCookieHeader.isBlank()) {
                    _state.value = EngineState.Paused("Instagram cookie not configured")
                    awaitIgCookieChange(config)
                    continue
                }

                var followingCount = config.igFollowingCount
                if (followingCount <= 0 || config.igUsername.isBlank()) {
                    when (val session = igClient.verifySession()) {
                        is SessionInfo.Valid -> {
                            followingCount = session.followingCount
                            configRepository.setIgSessionMeta(session.username, session.followingCount)
                        }
                        is SessionInfo.Error -> {
                            if (handleIgError(session.code, session.message, username = "-")) {
                                continue
                            }
                            if (session.code == IgErrorCode.UNAUTHORIZED) {
                                _state.value = EngineState.Paused("Instagram session expired — update cookie")
                                awaitIgCookieChange(config)
                                continue
                            }
                        }
                    }
                }

                if (followingCount >= config.followThreshold) {
                    runUnfollowCycle(config)
                    val refreshed = refreshFollowingCount(config)
                    consecutiveThrottles = 0
                    dao.log(
                        ActionLog(
                            type = ActionType.UNFOLLOW,
                            username = "-",
                            result = "CYCLE_COMPLETE",
                            error = "following=$refreshed",
                        )
                    )
                    continue
                }

                if (isFollowQuotaReached(config)) {
                    _state.value = EngineState.Paused("Follow quota reached — waiting for window reset")
                    delay(60_000L)
                    continue
                }

                val next = dao.nextPending(1).firstOrNull()
                if (next == null) {
                    val fetchHandled = fetchAndEnqueueServices()
                    if (!fetchHandled) {
                        continue
                    }
                    val newlyAvailable = dao.nextPending(1).firstOrNull()
                    delay(if (newlyAvailable == null) 30_000L else 3_000L)
                    continue
                }

                when (val uidLookup = igClient.resolveUidDetailed(next.username)) {
                    is UidLookupResult.NotFound -> {
                        dao.markFailed(next.username, "USER_NOT_FOUND")
                        dao.log(ActionLog(type = ActionType.FOLLOW, username = next.username, result = "FAILED", error = "USER_NOT_FOUND"))
                        continue
                    }
                    is UidLookupResult.Error -> {
                        if (handleIgError(uidLookup.code, uidLookup.message, next.username)) {
                            continue
                        }
                        dao.markFailed(next.username, uidLookup.message)
                        dao.log(ActionLog(type = ActionType.FOLLOW, username = next.username, result = "FAILED", error = uidLookup.message))
                        continue
                    }
                    is UidLookupResult.Found -> {
                        val uid = uidLookup.uid
                        when (val pre = igClient.checkFriendship(uid, next.username)) {
                            is FriendshipState.Loaded -> {
                                if (pre.following || pre.outgoingRequest) {
                                    dao.markFollowed(next.username, uid)
                                    dao.log(ActionLog(type = ActionType.FOLLOW, username = next.username, result = "ALREADY_FOLLOWING"))
                                    continue
                                }
                            }
                            is FriendshipState.Error -> {
                                if (handleIgError(pre.code, pre.message, next.username)) {
                                    continue
                                }
                            }
                        }

                        _state.value = EngineState.Following(next.username, followingCount)
                        when (val followResult = igClient.follow(uid, next.username)) {
                            is FollowResult.Success -> {
                                consecutiveThrottles = 0
                                dao.markFollowed(next.username, uid)
                                val label = if (followResult.outgoingRequest) "REQUESTED" else "SUCCESS"
                                dao.log(ActionLog(type = ActionType.FOLLOW, username = next.username, result = label))
                                refreshFollowingCount(config)
                                delay(randomDelay(config.followDelayMinMs, config.followDelayMaxMs))
                            }
                            is FollowResult.Uncertain -> {
                                dao.markFailed(next.username, followResult.reason)
                                dao.log(
                                    ActionLog(
                                        type = ActionType.FOLLOW,
                                        username = next.username,
                                        result = "UNCERTAIN",
                                        error = followResult.reason,
                                    )
                                )
                            }
                            is FollowResult.Error -> {
                                if (!handleIgError(followResult.code, followResult.message, next.username)) {
                                    dao.markFailed(next.username, followResult.message)
                                    dao.log(
                                        ActionLog(
                                            type = ActionType.FOLLOW,
                                            username = next.username,
                                            result = "FAILED",
                                            error = "${followResult.code.name}: ${followResult.message}",
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: CancellationException) {
            dao.log(ActionLog(type = ActionType.ENGINE, username = "-", result = "STOPPED"))
            _state.value = EngineState.Stopped
        }
    }

    private suspend fun fetchAndEnqueueServices(): Boolean {
        while (true) {
            val activeConfig = configRepository.configState.value
            if (activeConfig.prApiToken.isBlank() || activeConfig.prApiBaseUrl.isBlank()) {
                return false
            }

            val outcome = executeCancellableFetch(activeConfig) ?: continue

            when (outcome) {
                is ServicesFetchOutcome.Success -> {
                    _tokenInvalidFlag.value = false
                    if (outcome.schemaWarningRawBody != null && dao.countApiSchemaLogs() == 0) {
                        dao.log(
                            ActionLog(
                                type = ActionType.API_SCHEMA,
                                username = "-",
                                result = "UNEXPECTED_WRAPPER",
                                error = outcome.schemaWarningRawBody.take(1200),
                            )
                        )
                    }
                    val usernames = outcome.services
                        .instagramFollows()
                        .mapNotNull { it.extractInstagramUsername() }
                        .distinct()
                    dao.insertUsernames(usernames)
                    dao.log(
                        ActionLog(
                            type = ActionType.FETCH_SERVICES,
                            username = "-",
                            result = "QUEUED_${usernames.size}",
                            error = "total_services=${outcome.services.size}",
                        )
                    )
                    return true
                }
                is ServicesFetchOutcome.Failure -> {
                    when (outcome.errorCode) {
                        PrErrorCode.TOKEN_INVALID -> {
                            _tokenInvalidFlag.value = true
                            dao.log(
                                ActionLog(
                                    type = ActionType.FETCH_SERVICES,
                                    username = "-",
                                    result = "TOKEN_INVALID",
                                    error = outcome.errorMessage,
                                )
                            )
                            _state.value = EngineState.Paused(
                                reason = "pr.social token invalid — tap ⚙ API",
                                requiresApiConfig = true,
                            )
                            lastAlertHandler?.invoke(
                                "pr.social token invalid",
                                "⚠ pr.social token missing — tap to configure",
                                false,
                                true,
                            )
                            awaitPrApiConfigChange(activeConfig)
                            return false
                        }
                        PrErrorCode.SCHEMA_MISMATCH -> {
                            if (dao.countApiSchemaLogs() == 0) {
                                dao.log(
                                    ActionLog(
                                        type = ActionType.API_SCHEMA,
                                        username = "-",
                                        result = "SCHEMA_MISMATCH",
                                        error = (outcome.rawBody ?: outcome.errorMessage).take(1200),
                                    )
                                )
                            } else {
                                dao.log(
                                    ActionLog(
                                        type = ActionType.FETCH_SERVICES,
                                        username = "-",
                                        result = "SCHEMA_MISMATCH",
                                        error = outcome.errorMessage,
                                    )
                                )
                            }
                            delay(30_000L)
                            return false
                        }
                        PrErrorCode.RATE_LIMITED -> {
                            val waitMs = ((outcome.retryAfterSeconds ?: 60L) * 1000L).coerceAtLeast(10_000L)
                            dao.log(
                                ActionLog(
                                    type = ActionType.FETCH_SERVICES,
                                    username = "-",
                                    result = "RATE_LIMITED",
                                    error = outcome.errorMessage,
                                )
                            )
                            _state.value = EngineState.Throttled(waitMs)
                            delay(waitMs)
                            return false
                        }
                        else -> {
                            dao.log(
                                ActionLog(
                                    type = ActionType.FETCH_SERVICES,
                                    username = "-",
                                    result = outcome.errorCode.name,
                                    error = outcome.errorMessage,
                                )
                            )
                            delay(30_000L)
                            return false
                        }
                    }
                }
            }
        }
    }

    /**
     * Runs PrSocialHttpClient.fetchServicesDetailed while watching ConfigRepository.configState.
     * If prApiBaseUrl or prApiToken changes while the HTTP call is in flight, cancels the call
     * immediately and returns null so the caller immediately retries with the new config.
     */
    private suspend fun executeCancellableFetch(activeConfig: AutomationConfig): ServicesFetchOutcome? =
        coroutineScope {
            val fetchDeferred = async {
                prClient.fetchServicesDetailed(
                    apiBaseUrl = activeConfig.prApiBaseUrl,
                    token = activeConfig.prApiToken,
                    extraHeaders = activeConfig.parsedExtraHeaders(),
                )
            }
            val watcherJob = launch {
                configRepository.configState
                    .map { it.prApiBaseUrl to it.prApiToken }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { (newUrl, newToken) ->
                        if (newUrl != activeConfig.prApiBaseUrl || newToken != activeConfig.prApiToken) {
                            fetchDeferred.cancel(ConfigChangedCancellation())
                        }
                    }
            }
            try {
                val result = fetchDeferred.await()
                watcherJob.cancel()
                result
            } catch (_: ConfigChangedCancellation) {
                watcherJob.cancel()
                null
            } finally {
                watcherJob.cancel()
            }
        }

    private class ConfigChangedCancellation : CancellationException("API config changed during fetch")

    private suspend fun runUnfollowCycle(config: AutomationConfig) {
        _state.value = EngineState.WaitingForUnfollow
        val selfFollowed = dao.listSelfFollowedNotYetUnfollowed().shuffled()

        if (selfFollowed.isNotEmpty()) {
            selfFollowed.forEachIndexed { idx, entry ->
                if (manualPause.value) {
                    _state.value = EngineState.Paused("Paused during unfollow")
                    manualPause.filter { !it }.first()
                }
                val latestConfig = configRepository.configState.value
                val remaining = selfFollowed.size - idx
                _state.value = EngineState.Unfollowing(entry.username, remaining)
                when (val result = igClient.unfollow(entry.uid, entry.username)) {
                    is UnfollowResult.Success -> {
                        dao.markUnfollowed(entry.username)
                        dao.log(ActionLog(type = ActionType.UNFOLLOW, username = entry.username, result = "SUCCESS"))
                        refreshFollowingCount(latestConfig)
                        delay(randomDelay(latestConfig.unfollowDelayMinMs, latestConfig.unfollowDelayMaxMs))
                    }
                    is UnfollowResult.Uncertain -> {
                        dao.log(ActionLog(type = ActionType.UNFOLLOW, username = entry.username, result = "UNCERTAIN", error = result.reason))
                    }
                    is UnfollowResult.Error -> {
                        if (handleIgError(result.code, result.message, entry.username)) {
                            return
                        }
                        dao.log(ActionLog(type = ActionType.UNFOLLOW, username = entry.username, result = "FAILED", error = result.message))
                    }
                }
            }
        } else if (!config.onlyUnfollowSelfFollowed) {
            val uid = configRepository.configState.value.let { cfg ->
                if (cfg.igUsername.isBlank()) {
                    (igClient.verifySession() as? SessionInfo.Valid)?.userId
                } else {
                    (igClient.verifySession() as? SessionInfo.Valid)?.userId
                }
            }
            if (!uid.isNullOrBlank()) {
                when (val page = igClient.fetchFollowingPage(uid, null)) {
                    is Page.Loaded -> {
                        val targets = page.userIds.zip(page.usernames).shuffled().take(10)
                        targets.forEachIndexed { idx, (targetUid, targetName) ->
                            val latestConfig = configRepository.configState.value
                            _state.value = EngineState.Unfollowing(targetName, targets.size - idx)
                            when (val unfollowRes = igClient.unfollow(targetUid, targetName)) {
                                is UnfollowResult.Success -> {
                                    dao.log(ActionLog(type = ActionType.UNFOLLOW, username = targetName, result = "SUCCESS"))
                                    delay(randomDelay(latestConfig.unfollowDelayMinMs, latestConfig.unfollowDelayMaxMs))
                                }
                                is UnfollowResult.Error -> {
                                    if (handleIgError(unfollowRes.code, unfollowRes.message, targetName)) return
                                }
                                is UnfollowResult.Uncertain -> {
                                    dao.log(ActionLog(type = ActionType.UNFOLLOW, username = targetName, result = "UNCERTAIN", error = unfollowRes.reason))
                                }
                            }
                        }
                    }
                    is Page.Error -> {
                        dao.log(ActionLog(type = ActionType.UNFOLLOW, username = "-", result = "PAGE_ERROR", error = page.message))
                    }
                }
            }
        } else {
            _state.value = EngineState.Paused("Threshold reached, no self-followed accounts left to unfollow")
            delay(30_000L)
        }
    }

    private suspend fun handleIgError(code: IgErrorCode, message: String, username: String): Boolean {
        return when (code) {
            IgErrorCode.FEEDBACK_REQUIRED, IgErrorCode.RATE_LIMITED -> {
                consecutiveThrottles += 1
                dao.log(ActionLog(type = ActionType.FOLLOW, username = username, result = code.name, error = message))
                if (consecutiveThrottles >= 2) {
                    _state.value = EngineState.Stopped
                    lastAlertHandler?.invoke(
                        "Instagram throttle limit",
                        "Consecutive throttle detected — wait 12h before resuming",
                        false,
                        false,
                    )
                    dao.log(ActionLog(type = ActionType.ENGINE, username = "-", result = "STOPPED_WAIT_12H", error = "2nd consecutive throttle"))
                    engineJob?.cancel()
                    true
                } else {
                    val backoffMs = computeThrottleBackoffMs(consecutiveThrottles)
                    _state.value = EngineState.Throttled(backoffMs)
                    delay(backoffMs)
                    true
                }
            }
            IgErrorCode.CHECKPOINT, IgErrorCode.CHALLENGE -> {
                dao.log(ActionLog(type = ActionType.SESSION, username = username, result = code.name, error = message))
                _state.value = EngineState.Paused(
                    reason = "${code.name}: verify in browser",
                    requiresBrowserVerify = true,
                )
                lastAlertHandler?.invoke(
                    "Instagram verification required",
                    "Account hit ${code.name.lowercase()} — tap to verify in browser",
                    true,
                    false,
                )
                manualPause.value = true
                manualPause.filter { !it }.first()
                true
            }
            IgErrorCode.UNAUTHORIZED -> {
                dao.log(ActionLog(type = ActionType.SESSION, username = username, result = "UNAUTHORIZED", error = message))
                _state.value = EngineState.Paused("Instagram session expired — update cookie")
                awaitIgCookieChange(configRepository.configState.value)
                true
            }
            else -> false
        }
    }

    private fun computeThrottleBackoffMs(throttleCount: Int): Long {
        val minutes = when {
            throttleCount <= 1 -> 15L
            throttleCount == 2 -> 30L
            throttleCount == 3 -> 60L
            else -> 120L
        }
        return minutes * 60_000L
    }

    private suspend fun refreshFollowingCount(config: AutomationConfig): Int {
        return when (val session = igClient.verifySession()) {
            is SessionInfo.Valid -> {
                configRepository.setIgSessionMeta(session.username, session.followingCount)
                session.followingCount
            }
            is SessionInfo.Error -> config.igFollowingCount
        }
    }

    private suspend fun isFollowQuotaReached(config: AutomationConfig): Boolean {
        val now = System.currentTimeMillis()
        val hourly = dao.countSuccessfulFollowsSince(now - 3_600_000L)
        if (hourly >= config.hourlyFollowLimit) return true
        val daily = dao.countSuccessfulFollowsSince(now - 86_400_000L)
        return daily >= config.dailyFollowLimit
    }

    private suspend fun awaitPrApiConfigChange(previous: AutomationConfig) {
        configRepository.configState
            .filter {
                (it.prApiToken != previous.prApiToken || it.prApiBaseUrl != previous.prApiBaseUrl) &&
                    it.prApiToken.isNotBlank() &&
                    it.prApiBaseUrl.isNotBlank()
            }
            .first()
        _tokenInvalidFlag.value = false
    }

    private suspend fun awaitIgCookieChange(previous: AutomationConfig) {
        configRepository.configState
            .filter { it.igCookieHeader != previous.igCookieHeader && it.igCookieHeader.isNotBlank() }
            .first()
    }

    private fun randomDelay(minMs: Long, maxMs: Long): Long {
        val safeMin = minMs.coerceAtLeast(1_000L)
        val safeMax = maxMs.coerceAtLeast(safeMin)
        return if (safeMin == safeMax) safeMin else ThreadLocalRandom.current().nextLong(safeMin, safeMax + 1)
    }
}
