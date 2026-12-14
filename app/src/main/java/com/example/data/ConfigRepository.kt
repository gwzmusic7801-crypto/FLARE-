package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

private val Context.configDataStore: DataStore<Preferences> by preferencesDataStore(name = "automation_config")

class ConfigRepository(
    private val context: Context,
    private val cookieJar: DataStoreCookieJar,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private object Keys {
        val IG_COOKIE_HEADER = stringPreferencesKey("ig_cookie_header")
        val IG_USERNAME = stringPreferencesKey("ig_username")
        val IG_FOLLOWING_COUNT = intPreferencesKey("ig_following_count")
        val PR_API_BASE_URL = stringPreferencesKey("pr_api_base_url")
        val PR_API_TOKEN = stringPreferencesKey("pr_api_token")
        val PR_EXTRA_HEADERS_JSON = stringPreferencesKey("pr_extra_headers_json")
        val FOLLOW_THRESHOLD = intPreferencesKey("follow_threshold")
        val FOLLOW_DELAY_MIN_MS = longPreferencesKey("follow_delay_min_ms")
        val FOLLOW_DELAY_MAX_MS = longPreferencesKey("follow_delay_max_ms")
        val UNFOLLOW_DELAY_MIN_MS = longPreferencesKey("unfollow_delay_min_ms")
        val UNFOLLOW_DELAY_MAX_MS = longPreferencesKey("unfollow_delay_max_ms")
        val HOURLY_FOLLOW_LIMIT = intPreferencesKey("hourly_follow_limit")
        val DAILY_FOLLOW_LIMIT = intPreferencesKey("daily_follow_limit")
        val ONLY_UNFOLLOW_SELF_FOLLOWED = booleanPreferencesKey("only_unfollow_self_followed")
        val SERVICE_SHOULD_RUN = booleanPreferencesKey("service_should_run")
    }

    val configFlow: Flow<AutomationConfig> = context.configDataStore.data.map { prefs ->
        AutomationConfig(
            igCookieHeader = prefs[Keys.IG_COOKIE_HEADER] ?: "",
            igUsername = prefs[Keys.IG_USERNAME] ?: "",
            igFollowingCount = prefs[Keys.IG_FOLLOWING_COUNT] ?: 0,
            prApiBaseUrl = (prefs[Keys.PR_API_BASE_URL] ?: AutomationConfig.DEFAULT_PR_API_BASE_URL)
                .trim()
                .ifEmpty { AutomationConfig.DEFAULT_PR_API_BASE_URL },
            prApiToken = prefs[Keys.PR_API_TOKEN] ?: "",
            prExtraHeadersJson = prefs[Keys.PR_EXTRA_HEADERS_JSON] ?: "",
            followThreshold = prefs[Keys.FOLLOW_THRESHOLD] ?: 80,
            followDelayMinMs = prefs[Keys.FOLLOW_DELAY_MIN_MS] ?: 30_000L,
            followDelayMaxMs = prefs[Keys.FOLLOW_DELAY_MAX_MS] ?: 90_000L,
            unfollowDelayMinMs = prefs[Keys.UNFOLLOW_DELAY_MIN_MS] ?: 20_000L,
            unfollowDelayMaxMs = prefs[Keys.UNFOLLOW_DELAY_MAX_MS] ?: 60_000L,
            hourlyFollowLimit = prefs[Keys.HOURLY_FOLLOW_LIMIT] ?: 20,
            dailyFollowLimit = prefs[Keys.DAILY_FOLLOW_LIMIT] ?: 100,
            onlyUnfollowSelfFollowed = prefs[Keys.ONLY_UNFOLLOW_SELF_FOLLOWED] ?: true,
        )
    }

    val configState: StateFlow<AutomationConfig> = configFlow.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = AutomationConfig(),
    )

    val serviceShouldRunFlow: Flow<Boolean> = context.configDataStore.data.map { prefs ->
        prefs[Keys.SERVICE_SHOULD_RUN] ?: false
    }

    suspend fun setIgCookieHeader(cookieHeader: String) {
        val cleaned = cookieHeader.trim()
        cookieJar.seedFromHeader(cleaned)
        context.configDataStore.edit { prefs ->
            prefs[Keys.IG_COOKIE_HEADER] = cleaned
        }
    }

    suspend fun setIgSessionMeta(username: String, followingCount: Int) {
        context.configDataStore.edit { prefs ->
            prefs[Keys.IG_USERNAME] = username
            prefs[Keys.IG_FOLLOWING_COUNT] = followingCount
        }
    }

    suspend fun setIgFollowingCount(followingCount: Int) {
        context.configDataStore.edit { prefs ->
            prefs[Keys.IG_FOLLOWING_COUNT] = followingCount
        }
    }

    suspend fun setPrApiConfig(baseUrl: String, token: String, extraHeadersJson: String? = null) {
        val normalizedUrl = baseUrl.trim().trimEnd('/').ifEmpty { AutomationConfig.DEFAULT_PR_API_BASE_URL }
        context.configDataStore.edit { prefs ->
            prefs[Keys.PR_API_BASE_URL] = normalizedUrl
            prefs[Keys.PR_API_TOKEN] = token.trim()
            if (extraHeadersJson != null) {
                prefs[Keys.PR_EXTRA_HEADERS_JSON] = extraHeadersJson.trim()
            }
        }
    }

    suspend fun setAutomationParams(
        followThreshold: Int,
        followDelayMinMs: Long,
        followDelayMaxMs: Long,
        unfollowDelayMinMs: Long,
        unfollowDelayMaxMs: Long,
        hourlyFollowLimit: Int,
        dailyFollowLimit: Int,
        onlyUnfollowSelfFollowed: Boolean,
    ) {
        context.configDataStore.edit { prefs ->
            prefs[Keys.FOLLOW_THRESHOLD] = followThreshold.coerceIn(10, 300)
            prefs[Keys.FOLLOW_DELAY_MIN_MS] = followDelayMinMs.coerceAtLeast(10_000L)
            prefs[Keys.FOLLOW_DELAY_MAX_MS] = followDelayMaxMs.coerceAtLeast(followDelayMinMs)
            prefs[Keys.UNFOLLOW_DELAY_MIN_MS] = unfollowDelayMinMs.coerceAtLeast(10_000L)
            prefs[Keys.UNFOLLOW_DELAY_MAX_MS] = unfollowDelayMaxMs.coerceAtLeast(unfollowDelayMinMs)
            prefs[Keys.HOURLY_FOLLOW_LIMIT] = hourlyFollowLimit.coerceAtLeast(1)
            prefs[Keys.DAILY_FOLLOW_LIMIT] = dailyFollowLimit.coerceAtLeast(1)
            prefs[Keys.ONLY_UNFOLLOW_SELF_FOLLOWED] = onlyUnfollowSelfFollowed
        }
    }

    suspend fun setServiceShouldRun(shouldRun: Boolean) {
        context.configDataStore.edit { prefs ->
            prefs[Keys.SERVICE_SHOULD_RUN] = shouldRun
        }
    }
}
