package com.example.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class AutomationConfig(
    val igCookieHeader: String = "",
    val igUsername: String = "",
    val igFollowingCount: Int = 0,
    val prApiBaseUrl: String = DEFAULT_PR_API_BASE_URL,
    val prApiToken: String = "",
    val prExtraHeadersJson: String = "",
    val followThreshold: Int = 80,
    val followDelayMinMs: Long = 30_000L,
    val followDelayMaxMs: Long = 90_000L,
    val unfollowDelayMinMs: Long = 20_000L,
    val unfollowDelayMaxMs: Long = 60_000L,
    val hourlyFollowLimit: Int = 20,
    val dailyFollowLimit: Int = 100,
    val onlyUnfollowSelfFollowed: Boolean = true,
) {
    fun parsedExtraHeaders(gson: Gson = Gson()): Map<String, String> {
        if (prExtraHeadersJson.isBlank()) return emptyMap()
        return runCatching {
            val type = object : TypeToken<Map<String, String>>() {}.type
            gson.fromJson<Map<String, String>>(prExtraHeadersJson, type) ?: emptyMap()
        }.getOrDefault(emptyMap())
    }

    companion object {
        const val DEFAULT_PR_API_BASE_URL = "https://api.pr.social/api/v1"
    }
}
