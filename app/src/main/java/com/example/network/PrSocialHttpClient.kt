package com.example.network

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class PrService(
    val id: String,
    val network: String,
    val action: String,
    val target: String,
    val reward: Double,
    val raw: Map<String, Any?>,
)

enum class PrErrorCode {
    TOKEN_INVALID,
    WRONG_BASE_URL,
    RATE_LIMITED,
    SERVER_ERROR,
    SCHEMA_MISMATCH,
    NETWORK_ERROR,
    INVALID_URL,
}

sealed class TestResult {
    data class Success(val serviceCount: Int, val latencyMs: Long) : TestResult()
    data class Failure(
        val httpCode: Int,
        val errorMessage: String,
        val errorCode: PrErrorCode? = null,
    ) : TestResult()
}

sealed class ServicesFetchOutcome {
    data class Success(
        val services: List<PrService>,
        val schemaWarningRawBody: String? = null,
    ) : ServicesFetchOutcome()

    data class Failure(
        val errorCode: PrErrorCode,
        val httpCode: Int? = null,
        val errorMessage: String,
        val retryAfterSeconds: Long? = null,
        val rawBody: String? = null,
    ) : ServicesFetchOutcome()
}

class PrSocialException(
    val errorCode: PrErrorCode,
    val httpCode: Int? = null,
    val retryAfterSeconds: Long? = null,
    val rawBody: String? = null,
    message: String,
) : Exception(message)

class PrSocialHttpClient(
    private val gson: Gson = Gson(),
) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun fetchServices(apiBaseUrl: String, token: String): List<PrService> {
        return when (val outcome = fetchServicesDetailed(apiBaseUrl, token)) {
            is ServicesFetchOutcome.Success -> outcome.services
            is ServicesFetchOutcome.Failure -> throw PrSocialException(
                errorCode = outcome.errorCode,
                httpCode = outcome.httpCode,
                retryAfterSeconds = outcome.retryAfterSeconds,
                rawBody = outcome.rawBody,
                message = outcome.errorMessage,
            )
        }
    }

    suspend fun fetchServicesDetailed(
        apiBaseUrl: String,
        token: String,
        extraHeaders: Map<String, String> = emptyMap(),
        limit: Int? = null,
    ): ServicesFetchOutcome = withContext(Dispatchers.IO) {
        val cleanBase = apiBaseUrl.trim().trimEnd('/')
        val parsedBase = "$cleanBase/services".toHttpUrlOrNull()
            ?: return@withContext ServicesFetchOutcome.Failure(
                errorCode = PrErrorCode.INVALID_URL,
                errorMessage = "Invalid base URL: $apiBaseUrl",
            )

        val urlBuilder = parsedBase.newBuilder()
            .addQueryParameter("api_token", token.trim())
        if (limit != null && limit > 0) {
            urlBuilder.addQueryParameter("limit", limit.toString())
        }
        val requestUrl = urlBuilder.build()

        val reqBuilder = Request.Builder()
            .url(requestUrl)
            .header("Accept", "application/json")
            .get()
        extraHeaders.forEach { (k, v) ->
            if (k.isNotBlank()) reqBuilder.header(k, v)
        }

        try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                val code = response.code
                val body = response.body?.string().orEmpty()

                when {
                    code == 401 || code == 403 -> return@withContext ServicesFetchOutcome.Failure(
                        errorCode = PrErrorCode.TOKEN_INVALID,
                        httpCode = code,
                        errorMessage = "TOKEN_INVALID (HTTP $code)",
                        rawBody = body,
                    )
                    code == 404 -> return@withContext ServicesFetchOutcome.Failure(
                        errorCode = PrErrorCode.WRONG_BASE_URL,
                        httpCode = code,
                        errorMessage = "WRONG_BASE_URL (HTTP 404)",
                        rawBody = body,
                    )
                    code == 429 -> {
                        val retryAfter = response.header("Retry-After")?.toLongOrNull()
                        return@withContext ServicesFetchOutcome.Failure(
                            errorCode = PrErrorCode.RATE_LIMITED,
                            httpCode = code,
                            errorMessage = "RATE_LIMITED (HTTP 429)",
                            retryAfterSeconds = retryAfter,
                            rawBody = body,
                        )
                    }
                    code in 500..599 -> return@withContext ServicesFetchOutcome.Failure(
                        errorCode = PrErrorCode.SERVER_ERROR,
                        httpCode = code,
                        errorMessage = "SERVER_ERROR (HTTP $code)",
                        rawBody = body,
                    )
                    !response.isSuccessful -> return@withContext ServicesFetchOutcome.Failure(
                        errorCode = PrErrorCode.SERVER_ERROR,
                        httpCode = code,
                        errorMessage = "HTTP $code",
                        rawBody = body,
                    )
                }

                parseServicesBody(body)
            }
        } catch (e: IOException) {
            ServicesFetchOutcome.Failure(
                errorCode = PrErrorCode.NETWORK_ERROR,
                errorMessage = e.message ?: "Network error",
            )
        }
    }

    suspend fun testConnection(
        apiBaseUrl: String,
        token: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): TestResult {
        val startMs = System.currentTimeMillis()
        return when (val outcome = fetchServicesDetailed(apiBaseUrl, token, extraHeaders, limit = 50)) {
            is ServicesFetchOutcome.Success -> {
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                TestResult.Success(serviceCount = outcome.services.size, latencyMs = latency)
            }
            is ServicesFetchOutcome.Failure -> {
                TestResult.Failure(
                    httpCode = outcome.httpCode ?: 0,
                    errorMessage = outcome.errorMessage,
                    errorCode = outcome.errorCode,
                )
            }
        }
    }

    private fun parseServicesBody(body: String): ServicesFetchOutcome {
        val root: JsonElement = runCatching {
            gson.fromJson(body, JsonElement::class.java)
        }.getOrNull() ?: return ServicesFetchOutcome.Failure(
            errorCode = PrErrorCode.SCHEMA_MISMATCH,
            errorMessage = "SCHEMA_MISMATCH: invalid JSON",
            rawBody = body,
        )

        var schemaWarning: String? = null
        val servicesArray: JsonArray? = when {
            root.isJsonObject -> {
                val obj = root.asJsonObject
                when {
                    obj.has("services") && obj.get("services").isJsonArray -> obj.getAsJsonArray("services")
                    obj.has("data") && obj.get("data").isJsonArray -> {
                        schemaWarning = body
                        obj.getAsJsonArray("data")
                    }
                    obj.has("tasks") && obj.get("tasks").isJsonArray -> {
                        schemaWarning = body
                        obj.getAsJsonArray("tasks")
                    }
                    else -> null
                }
            }
            root.isJsonArray -> {
                schemaWarning = body
                root.asJsonArray
            }
            else -> null
        }

        if (servicesArray == null) {
            return ServicesFetchOutcome.Failure(
                errorCode = PrErrorCode.SCHEMA_MISMATCH,
                errorMessage = "SCHEMA_MISMATCH: missing 'services' array",
                rawBody = body,
            )
        }

        val mapType = object : TypeToken<Map<String, Any?>>() {}.type
        val parsedList = mutableListOf<PrService>()
        for (item in servicesArray) {
            if (!item.isJsonObject) continue
            val obj = item.asJsonObject
            val rawMap: Map<String, Any?> = runCatching {
                gson.fromJson<Map<String, Any?>>(obj, mapType) ?: emptyMap()
            }.getOrDefault(emptyMap())

            val id = obj.firstNonBlankString("id", "service_id", "task_id") ?: ""
            val network = obj.firstNonBlankString("network", "platform", "social_network") ?: ""
            val action = obj.firstNonBlankString("action", "type", "task_type") ?: ""
            val target = obj.firstNonBlankString("target", "url", "username", "link", "account") ?: ""
            val reward = obj.firstDouble("reward", "payout", "amount", "price") ?: 0.0

            parsedList.add(
                PrService(
                    id = id,
                    network = network,
                    action = action,
                    target = target,
                    reward = reward,
                    raw = rawMap,
                )
            )
        }

        return ServicesFetchOutcome.Success(
            services = parsedList,
            schemaWarningRawBody = schemaWarning,
        )
    }

    private fun JsonObject.firstNonBlankString(vararg keys: String): String? {
        for (key in keys) {
            val elem = get(key) ?: continue
            if (elem.isJsonNull) continue
            val str = runCatching { elem.asString }.getOrNull()?.trim()
            if (!str.isNullOrEmpty()) return str
        }
        return null
    }

    private fun JsonObject.firstDouble(vararg keys: String): Double? {
        for (key in keys) {
            val elem = get(key) ?: continue
            if (elem.isJsonNull) continue
            val d = runCatching { elem.asDouble }.getOrNull()
            if (d != null) return d
        }
        return null
    }
}

fun List<PrService>.instagramFollows(): List<PrService> =
    filter { it.network.equals("instagram", ignoreCase = true) && it.action.equals("follow", ignoreCase = true) }

private val IG_USERNAME_REGEX = Regex("^[a-z0-9._]{1,30}$")
private val RESERVED_IG_SEGMENTS = setOf("p", "reel", "reels", "stories", "explore", "accounts", "direct")

fun PrService.extractInstagramUsername(): String? {
    val trimmed = target.trim()
    if (trimmed.isEmpty()) return null
    val candidate = when {
        trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) -> {
            val url = trimmed.toHttpUrlOrNull() ?: return null
            val segments = url.pathSegments.filter { it.isNotBlank() }
            val first = segments.firstOrNull() ?: return null
            if (first.lowercase() in RESERVED_IG_SEGMENTS) return null
            first
        }
        trimmed.startsWith("@") -> trimmed.drop(1)
        else -> trimmed
    }.trim().trimEnd('/').lowercase()

    return candidate.takeIf { it.matches(IG_USERNAME_REGEX) }
}
