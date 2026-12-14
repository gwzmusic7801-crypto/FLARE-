package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

private val Context.cookieDataStore: DataStore<Preferences> by preferencesDataStore(name = "ig_cookie_jar")

class DataStoreCookieJar(
    private val context: Context,
    private val gson: Gson = Gson(),
) : CookieJar {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cookieDictKey = stringPreferencesKey("cookie_dict_json")
    private val memoryCookies = ConcurrentHashMap<String, String>()

    @Volatile
    private var initialized = false

    private fun ensureLoaded() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val savedJson = runBlocking(Dispatchers.IO) {
                context.cookieDataStore.data.map { it[cookieDictKey] ?: "{}" }.first()
            }
            val parsed = parseDict(savedJson)
            memoryCookies.putAll(parsed)
            initialized = true
        }
    }

    fun seedFromHeader(cookieHeader: String) {
        ensureLoaded()
        if (cookieHeader.isBlank()) {
            memoryCookies.clear()
        } else {
            val incoming = parseHeaderString(cookieHeader)
            memoryCookies.clear()
            memoryCookies.putAll(incoming)
        }
        persistAsync()
    }

    fun currentCookieMap(): Map<String, String> {
        ensureLoaded()
        return memoryCookies.toMap()
    }

    fun currentCookieHeader(): String {
        ensureLoaded()
        return memoryCookies.entries
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
            .joinToString("; ") { "${it.key}=${it.value}" }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!url.host.endsWith("instagram.com")) return
        ensureLoaded()
        var changed = false
        for (cookie in cookies) {
            if (cookie.expiresAt < System.currentTimeMillis()) {
                if (memoryCookies.remove(cookie.name) != null) changed = true
            } else {
                val previous = memoryCookies.put(cookie.name, cookie.value)
                if (previous != cookie.value) changed = true
            }
        }
        if (changed) {
            persistAsync()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!url.host.endsWith("instagram.com")) return emptyList()
        ensureLoaded()
        return memoryCookies.entries.mapNotNull { (name, value) ->
            Cookie.Builder()
                .name(name)
                .value(value)
                .domain("instagram.com")
                .path("/")
                .secure()
                .build()
        }
    }

    private fun persistAsync() {
        val snapshot = memoryCookies.toMap()
        scope.launch {
            val json = gson.toJson(snapshot)
            context.cookieDataStore.edit { prefs ->
                prefs[cookieDictKey] = json
            }
        }
    }

    private fun parseDict(json: String): Map<String, String> {
        return runCatching {
            val type = object : TypeToken<Map<String, String>>() {}.type
            gson.fromJson<Map<String, String>>(json, type) ?: emptyMap()
        }.getOrDefault(emptyMap())
    }

    companion object {
        fun parseHeaderString(header: String): Map<String, String> {
            val result = linkedMapOf<String, String>()
            header.split(";").forEach { part ->
                val trimmed = part.trim()
                val eqIndex = trimmed.indexOf('=')
                if (eqIndex > 0) {
                    val key = trimmed.substring(0, eqIndex).trim()
                    val value = trimmed.substring(eqIndex + 1).trim()
                    if (key.isNotEmpty()) {
                        result[key] = value
                    }
                }
            }
            return result
        }
    }
}
