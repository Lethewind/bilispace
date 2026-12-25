package dev.lethewind.bilispace.player

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

fun isLoginOrigin(url: String): Boolean {
    val origin = url.toHttpUrlOrNull() ?: return false
    return origin.isHttps && origin.port == 443 && origin.host in setOf(
        "passport.bilibili.com", "www.bilibili.com", "account.bilibili.com", "m.bilibili.com",
    )
}
