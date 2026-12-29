package dev.lethewind.bilispace.api

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.core.content.edit
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl

internal object BiliCookies {
    private val cdn = setOf("buvid3", "buvid4")
    val device = cdn + "b_nut"
    val names = device + listOf("SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5")
    private val passport = "https://passport.bilibili.com/".toHttpUrl()

    fun merge(old: Map<String, String>, headers: List<String>, now: Long = System.currentTimeMillis()) =
        old.toMutableMap().apply {
            headers.forEach { header ->
                val cookie = Cookie.parse(passport, header) ?: return@forEach
                if (cookie.name !in names) return@forEach
                if (cookie.expiresAt <= now || cookie.value.isBlank()) remove(cookie.name)
                else put(cookie.name, cookie.value)
            }
        }.toMap()

    fun header(values: Map<String, String>, deviceOnly: Boolean = false) =
        (if (deviceOnly) cdn else names).mapNotNull { name ->
            values[name]?.takeIf { v -> v.isNotBlank() && v.all { it in '!'..'~' && it != ';' } }
                ?.let { "$name=$it" }
        }.joinToString("; ")
}

class BiliCookieStore internal constructor(
    initial: Map<String, String>,
    private val persist: (Map<String, String>) -> Unit,
) {
    constructor(context: Context) : this(context.getSharedPreferences("bili_cookies", Context.MODE_PRIVATE))

    private constructor(prefs: android.content.SharedPreferences) : this(
        BiliCookies.names.mapNotNull { key -> prefs.getString(key, null)?.let { key to it } }.toMap(),
        { values -> prefs.edit {
            BiliCookies.names.forEach { putString(it, values[it]) }
        } },
    )

    // A queued write belongs to the login that created it, even if the network starts later.
    internal class LoginSession
    internal var loginSession = LoginSession()
        private set

    @Volatile private var values = initial.toMap()
        set(next) {
            if (field["SESSDATA"] != next["SESSDATA"] || field["DedeUserID"] != next["DedeUserID"] ||
                field["bili_jct"] != next["bili_jct"]) loginSession = LoginSession()
            field = next
        }
    fun header(deviceOnly: Boolean = false) = BiliCookies.header(values, deviceOnly)
    internal fun hasDeviceCookies() = BiliCookies.device.all { !values[it].isNullOrBlank() }
    internal fun accountSessionKey(): String = "${values["SESSDATA"].orEmpty()}|${values["DedeUserID"].orEmpty()}"
    val csrf get() = values["bili_jct"].orEmpty()

    @Synchronized fun save(headers: List<String>) {
        values = BiliCookies.merge(values, headers)
        persist(values)
    }

    @Synchronized fun importWebLogin(rawCookieHeader: String): Boolean {
        if (rawCookieHeader.any { it == '\r' || it == '\n' }) return false
        val login = BiliCookies.merge(emptyMap(), rawCookieHeader.split(';').map(String::trim))
            .filterKeys { it !in BiliCookies.device }
        if (login["SESSDATA"].isNullOrBlank() || login["bili_jct"].isNullOrBlank()) return false
        values = values.filterKeys { it in BiliCookies.device } + login
        persist(values)
        return true
    }

    @Synchronized internal fun commitLogin(pending: BiliCookieStore) {
        val login = BiliCookies.merge(emptyMap(), pending.header().split("; "))
        require("SESSDATA" in login)
        values = values.filterKeys { it in BiliCookies.device } + login
        persist(values)
    }

    // Independent cleanup paths for devices without a working WebView provider.
    internal fun clearWebSession() {
        runCatching {
            CookieManager.getInstance().removeAllCookies {
                runCatching { CookieManager.getInstance().flush() }
            }
        }
        runCatching { WebStorage.getInstance().deleteAllData() }
    }

    @Synchronized fun logout() {
        values = values.filterKeys { it in BiliCookies.device }
        persist(values)
    }
}
