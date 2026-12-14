package com.example.network

import com.example.data.DataStoreCookieJar
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

enum class IgErrorCode {
    FEEDBACK_REQUIRED,
    CHECKPOINT,
    CHALLENGE,
    RATE_LIMITED,
    UA_MISMATCH,
    UNAUTHORIZED,
    HTTP_ERROR,
    NETWORK_ERROR,
    PARSE_ERROR,
}

sealed class SessionInfo {
    data class Valid(
        val userId: String,
        val username: String,
        val followingCount: Int,
        val followerCount: Int,
    ) : SessionInfo()

    data class Error(
        val code: IgErrorCode,
        val message: String,
        val httpCode: Int? = null,
    ) : SessionInfo()
}

sealed class FollowResult {
    data class Success(val uid: String, val outgoingRequest: Boolean) : FollowResult()
    data class Uncertain(val uid: String, val reason: String) : FollowResult()
    data class Error(val code: IgErrorCode, val message: String, val httpCode: Int? = null) : FollowResult()
}

sealed class UnfollowResult {
    data class Success(val uid: String) : UnfollowResult()
    data class Uncertain(val uid: String, val reason: String) : UnfollowResult()
    data class Error(val code: IgErrorCode, val message: String, val httpCode: Int? = null) : UnfollowResult()
}

sealed class FriendshipState {
    data class Loaded(
        val uid: String,
        val following: Boolean,
        val outgoingRequest: Boolean,
        val followedBy: Boolean,
    ) : FriendshipState()

    data class Error(val code: IgErrorCode, val message: String, val httpCode: Int? = null) : FriendshipState()
}

sealed class Page {
    data class Loaded(
        val userIds: List<String>,
        val usernames: List<String>,
        val nextMaxId: String?,
        val bigList: Boolean,
    ) : Page()

    data class Error(val code: IgErrorCode, val message: String, val httpCode: Int? = null) : Page()
}

sealed class UidLookupResult {
    data class Found(val uid: String) : UidLookupResult()
    data object NotFound : UidLookupResult()
    data class Error(val code: IgErrorCode, val message: String) : UidLookupResult()
}

class InstagramHttpClient(
    private val cookieJar: DataStoreCookieJar,
    private val gson: Gson = Gson(),
) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private data class MobileProfile(
        val userAgent: String,
        val secChUa: String,
        val platform: String,
    )

    private val mobileProfiles = listOf(
        MobileProfile(
            userAgent = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36",
            secChUa = "\"Not/A)Brand\";v=\"8\", \"Chromium\";v=\"126\", \"Google Chrome\";v=\"126\"",
            platform = "\"Android\"",
        ),
        MobileProfile(
            userAgent = "Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.6422.165 Mobile Safari/537.36",
            secChUa = "\"Google Chrome\";v=\"125\", \"Chromium\";v=\"125\", \"Not.A/Brand\";v=\"24\"",
            platform = "\"Android\"",
        ),
        MobileProfile(
            userAgent = "Mozilla/5.0 (Linux; Android 14; OnePlus CPH2581) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.6367.179 Mobile Safari/537.36",
            secChUa = "\"Chromium\";v=\"124\", \"Google Chrome\";v=\"124\", \"Not-A.Brand\";v=\"99\"",
            platform = "\"Android\"",
        ),
    )

    @Volatile
    private var activeProfileIndex = 0

    private fun currentProfile(): MobileProfile = mobileProfiles[activeProfileIndex % mobileProfiles.size]

    private fun rotateProfile() {
        activeProfileIndex = (activeProfileIndex + 1) % mobileProfiles.size
    }

    suspend fun verifySession(): SessionInfo {
        val cookies = cookieJar.currentCookieMap()
        val uid = cookies["ds_user_id"].orEmpty()
        if (uid.isBlank()) {
            return SessionInfo.Error(
                code = IgErrorCode.UNAUTHORIZED,
                message = "Cookie is missing ds_user_id or sessionid",
            )
        }
        val url = "https://www.instagram.com/api/v1/users/$uid/info/"
        return when (val resp = executeWithRetry(url = url, refererUsername = null, postBody = null)) {
            is HttpOutcome.Failure -> SessionInfo.Error(resp.code, resp.message, resp.httpCode)
            is HttpOutcome.Success -> {
                val root = parseJsonObject(resp.body)
                    ?: return SessionInfo.Error(IgErrorCode.PARSE_ERROR, "Invalid user info JSON")
                val userObj = root.getAsJsonObject("user")
                    ?: return SessionInfo.Error(IgErrorCode.PARSE_ERROR, "Missing user field in response")
                val username = userObj.getStringOrNull("username").orEmpty()
                val followingCount = userObj.getIntOrDefault("following_count", 0)
                val followerCount = userObj.getIntOrDefault("follower_count", 0)
                val pk = userObj.getStringOrNull("pk") ?: uid
                if (username.isBlank()) {
                    SessionInfo.Error(IgErrorCode.PARSE_ERROR, "Empty username in session response")
                } else {
                    SessionInfo.Valid(
                        userId = pk,
                        username = username,
                        followingCount = followingCount,
                        followerCount = followerCount,
                    )
                }
            }
        }
    }

    suspend fun resolveUid(username: String): String? {
        return when (val result = resolveUidDetailed(username)) {
            is UidLookupResult.Found -> result.uid
            else -> null
        }
    }

    suspend fun resolveUidDetailed(username: String): UidLookupResult {
        val clean = username.trim().lowercase().removePrefix("@")
        val primaryUrl = "https://www.instagram.com/api/v1/users/web_profile_info/?username=$clean"
        when (val primary = executeWithRetry(primaryUrl, refererUsername = clean, postBody = null)) {
            is HttpOutcome.Success -> {
                val root = parseJsonObject(primary.body)
                val uid = root?.getAsJsonObject("data")
                    ?.getAsJsonObject("user")
                    ?.getStringOrNull("id")
                if (!uid.isNullOrBlank()) {
                    return UidLookupResult.Found(uid)
                }
            }
            is HttpOutcome.Failure -> {
                if (primary.code == IgErrorCode.CHECKPOINT ||
                    primary.code == IgErrorCode.CHALLENGE ||
                    primary.code == IgErrorCode.RATE_LIMITED ||
                    primary.code == IgErrorCode.FEEDBACK_REQUIRED ||
                    primary.code == IgErrorCode.UNAUTHORIZED
                ) {
                    return UidLookupResult.Error(primary.code, primary.message)
                }
            }
        }

        val fallbackUrl = "https://i.instagram.com/api/v1/users/$clean/usernameinfo/"
        return when (val fallback = executeWithRetry(fallbackUrl, refererUsername = clean, postBody = null)) {
            is HttpOutcome.Success -> {
                val root = parseJsonObject(fallback.body)
                val uid = root?.getAsJsonObject("user")?.getStringOrNull("pk")
                    ?: root?.getAsJsonObject("user")?.getStringOrNull("id")
                if (!uid.isNullOrBlank()) {
                    UidLookupResult.Found(uid)
                } else {
                    UidLookupResult.NotFound
                }
            }
            is HttpOutcome.Failure -> {
                if (fallback.httpCode == 404) {
                    UidLookupResult.NotFound
                } else {
                    UidLookupResult.Error(fallback.code, fallback.message)
                }
            }
        }
    }

    suspend fun follow(uid: String, usernameHint: String? = null): FollowResult {
        val cleanUid = uid.trim()
        val url = "https://www.instagram.com/api/v1/friendships/create/$cleanUid/"
        val formBody = FormBody.Builder()
            .add("user_id", cleanUid)
            .build()

        return when (val resp = executeWithRetry(url, refererUsername = usernameHint, postBody = formBody)) {
            is HttpOutcome.Failure -> FollowResult.Error(resp.code, resp.message, resp.httpCode)
            is HttpOutcome.Success -> {
                if (resp.httpCode != 200) {
                    return FollowResult.Error(
                        code = IgErrorCode.HTTP_ERROR,
                        message = "Unexpected HTTP ${resp.httpCode}",
                        httpCode = resp.httpCode,
                    )
                }
                when (val verified = checkFriendship(cleanUid, usernameHint)) {
                    is FriendshipState.Loaded -> {
                        if (verified.following || verified.outgoingRequest) {
                            FollowResult.Success(
                                uid = cleanUid,
                                outgoingRequest = verified.outgoingRequest && !verified.following,
                            )
                        } else {
                            FollowResult.Uncertain(
                                uid = cleanUid,
                                reason = "HTTP 200 returned, but friendships/show reports following=false",
                            )
                        }
                    }
                    is FriendshipState.Error -> {
                        FollowResult.Uncertain(
                            uid = cleanUid,
                            reason = "Follow returned 200, verification failed: ${verified.message}",
                        )
                    }
                }
            }
        }
    }

    suspend fun follow(uid: String): FollowResult = follow(uid, usernameHint = null)

    suspend fun unfollow(uid: String, usernameHint: String? = null): UnfollowResult {
        val cleanUid = uid.trim()
        val url = "https://www.instagram.com/api/v1/friendships/destroy/$cleanUid/"
        val formBody = FormBody.Builder()
            .add("user_id", cleanUid)
            .build()

        return when (val resp = executeWithRetry(url, refererUsername = usernameHint, postBody = formBody)) {
            is HttpOutcome.Failure -> UnfollowResult.Error(resp.code, resp.message, resp.httpCode)
            is HttpOutcome.Success -> {
                if (resp.httpCode != 200) {
                    return UnfollowResult.Error(
                        code = IgErrorCode.HTTP_ERROR,
                        message = "Unexpected HTTP ${resp.httpCode}",
                        httpCode = resp.httpCode,
                    )
                }
                when (val verified = checkFriendship(cleanUid, usernameHint)) {
                    is FriendshipState.Loaded -> {
                        if (!verified.following && !verified.outgoingRequest) {
                            UnfollowResult.Success(cleanUid)
                        } else {
                            UnfollowResult.Uncertain(
                                uid = cleanUid,
                                reason = "Destroy returned 200, but friendship still active",
                            )
                        }
                    }
                    is FriendshipState.Error -> {
                        UnfollowResult.Uncertain(
                            uid = cleanUid,
                            reason = "Unfollow verification failed: ${verified.message}",
                        )
                    }
                }
            }
        }
    }

    suspend fun unfollow(uid: String): UnfollowResult = unfollow(uid, usernameHint = null)

    suspend fun fetchFollowingPage(userId: String, maxId: String?): Page {
        val base = "https://www.instagram.com/api/v1/friendships/$userId/following/?count=50"
        val url = if (maxId.isNullOrBlank()) base else "$base&max_id=$maxId"
        return when (val resp = executeWithRetry(url, refererUsername = null, postBody = null)) {
            is HttpOutcome.Failure -> Page.Error(resp.code, resp.message, resp.httpCode)
            is HttpOutcome.Success -> {
                val root = parseJsonObject(resp.body)
                    ?: return Page.Error(IgErrorCode.PARSE_ERROR, "Invalid following page JSON")
                val users = root.getAsJsonArray("users")
                val ids = mutableListOf<String>()
                val names = mutableListOf<String>()
                if (users != null) {
                    for (elem in users) {
                        if (elem.isJsonObject) {
                            val obj = elem.asJsonObject
                            obj.getStringOrNull("pk")?.let { ids.add(it) }
                            obj.getStringOrNull("username")?.let { names.add(it) }
                        }
                    }
                }
                val nextMax = root.getStringOrNull("next_max_id")
                val bigList = root.getBooleanOrFalse("big_list")
                Page.Loaded(ids, names, nextMax, bigList)
            }
        }
    }

    suspend fun checkFriendship(uid: String, usernameHint: String? = null): FriendshipState {
        val cleanUid = uid.trim()
        val url = "https://www.instagram.com/api/v1/friendships/show/$cleanUid/"
        return when (val resp = executeWithRetry(url, refererUsername = usernameHint, postBody = null)) {
            is HttpOutcome.Failure -> FriendshipState.Error(resp.code, resp.message, resp.httpCode)
            is HttpOutcome.Success -> {
                val root = parseJsonObject(resp.body)
                    ?: return FriendshipState.Error(IgErrorCode.PARSE_ERROR, "Invalid friendship JSON")
                FriendshipState.Loaded(
                    uid = cleanUid,
                    following = root.getBooleanOrFalse("following"),
                    outgoingRequest = root.getBooleanOrFalse("outgoing_request"),
                    followedBy = root.getBooleanOrFalse("followed_by"),
                )
            }
        }
    }

    suspend fun checkFriendship(uid: String): FriendshipState = checkFriendship(uid, usernameHint = null)

    private sealed class HttpOutcome {
        data class Success(val httpCode: Int, val body: String) : HttpOutcome()
        data class Failure(val code: IgErrorCode, val message: String, val httpCode: Int? = null) : HttpOutcome()
    }

    private suspend fun executeWithRetry(
        url: String,
        refererUsername: String?,
        postBody: FormBody?,
    ): HttpOutcome = withContext(Dispatchers.IO) {
        val backoffDelaysMs = longArrayOf(2_000L, 4_000L, 8_000L)
        var lastError: HttpOutcome.Failure? = null

        for (attempt in 0 until 3) {
            try {
                val request = buildRequest(url, refererUsername, postBody)
                client.newCall(request).execute().use { response ->
                    val code = response.code
                    val body = response.body?.string().orEmpty()

                    val bodyMarker = detectBodyMarker(body)
                    if (bodyMarker != null) {
                        if (bodyMarker == IgErrorCode.UA_MISMATCH) {
                            rotateProfile()
                        }
                        return@withContext HttpOutcome.Failure(
                            code = bodyMarker,
                            message = extractErrorMessage(body) ?: bodyMarker.name,
                            httpCode = code,
                        )
                    }

                    if (code == 401 || code == 403) {
                        return@withContext HttpOutcome.Failure(
                            code = IgErrorCode.UNAUTHORIZED,
                            message = extractErrorMessage(body) ?: "HTTP $code unauthorized",
                            httpCode = code,
                        )
                    }

                    if (code == 429) {
                        return@withContext HttpOutcome.Failure(
                            code = IgErrorCode.RATE_LIMITED,
                            message = extractErrorMessage(body) ?: "HTTP 429 rate limited",
                            httpCode = code,
                        )
                    }

                    if (!response.isSuccessful) {
                        return@withContext HttpOutcome.Failure(
                            code = IgErrorCode.HTTP_ERROR,
                            message = extractErrorMessage(body) ?: "HTTP $code",
                            httpCode = code,
                        )
                    }

                    return@withContext HttpOutcome.Success(code, body)
                }
            } catch (e: SocketTimeoutException) {
                lastError = HttpOutcome.Failure(IgErrorCode.NETWORK_ERROR, "Timeout: ${e.message}")
            } catch (e: SSLException) {
                lastError = HttpOutcome.Failure(IgErrorCode.NETWORK_ERROR, "SSL error: ${e.message}")
            } catch (e: IOException) {
                lastError = HttpOutcome.Failure(IgErrorCode.NETWORK_ERROR, "Network error: ${e.message}")
            }

            if (attempt < 2) {
                delay(backoffDelaysMs[attempt])
            }
        }

        lastError ?: HttpOutcome.Failure(IgErrorCode.NETWORK_ERROR, "Request failed after retries")
    }

    private fun buildRequest(
        url: String,
        refererUsername: String?,
        postBody: FormBody?,
    ): Request {
        val cookies = cookieJar.currentCookieMap()
        val csrf = cookies["csrftoken"].orEmpty()
        val mid = cookies["mid"].orEmpty()
        val fullCookie = cookieJar.currentCookieHeader()
        val profile = currentProfile()
        val referer = if (!refererUsername.isNullOrBlank()) {
            "https://www.instagram.com/${refererUsername.trim().removePrefix("@")}/"
        } else {
            "https://www.instagram.com/"
        }

        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", profile.userAgent)
            .header("X-IG-App-ID", "936619743392459")
            .header("X-ASBD-ID", "359341")
            .header("X-CSRFToken", csrf)
            .header("X-Mid", mid)
            .header("Cookie", fullCookie)
            .header("Accept", "*/*")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Origin", "https://www.instagram.com")
            .header("Referer", referer)
            .header("sec-ch-ua", profile.secChUa)
            .header("sec-ch-ua-mobile", "?1")
            .header("sec-ch-ua-platform", profile.platform)
            .header("X-Requested-With", "XMLHttpRequest")

        if (postBody != null) {
            builder
                .header("Content-Type", "application/x-www-form-urlencoded")
                .post(postBody)
        } else {
            builder.get()
        }
        return builder.build()
    }

    private fun detectBodyMarker(body: String): IgErrorCode? {
        if (body.isBlank()) return null
        val lower = body.lowercase()
        return when {
            lower.contains("feedback_required") -> IgErrorCode.FEEDBACK_REQUIRED
            lower.contains("checkpoint_required") -> IgErrorCode.CHECKPOINT
            lower.contains("challenge_required") -> IgErrorCode.CHALLENGE
            lower.contains("rate_limited") -> IgErrorCode.RATE_LIMITED
            lower.contains("useragent mismatch") -> IgErrorCode.UA_MISMATCH
            else -> null
        }
    }

    private fun extractErrorMessage(body: String): String? {
        val obj = parseJsonObject(body) ?: return null
        return obj.getStringOrNull("message")
            ?: obj.getStringOrNull("feedback_message")
            ?: obj.getStringOrNull("error_type")
    }

    private fun parseJsonObject(raw: String): JsonObject? {
        return runCatching {
            val elem: JsonElement = gson.fromJson(raw, JsonElement::class.java) ?: return null
            if (elem.isJsonObject) elem.asJsonObject else null
        }.getOrNull()
    }

    private fun JsonObject.getStringOrNull(key: String): String? {
        val elem = get(key) ?: return null
        if (elem.isJsonNull) return null
        return runCatching { elem.asString }.getOrNull()
    }

    private fun JsonObject.getIntOrDefault(key: String, default: Int): Int {
        val elem = get(key) ?: return default
        if (elem.isJsonNull) return default
        return runCatching { elem.asInt }.getOrDefault(default)
    }

    private fun JsonObject.getBooleanOrFalse(key: String): Boolean {
        val elem = get(key) ?: return false
        if (elem.isJsonNull) return false
        return runCatching { elem.asBoolean }.getOrDefault(false)
    }
}
