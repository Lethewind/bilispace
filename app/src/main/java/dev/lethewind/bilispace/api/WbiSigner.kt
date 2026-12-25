package dev.lethewind.bilispace.api

import java.net.URLEncoder
import java.security.MessageDigest

class WbiSigner(imgKey: String, subKey: String) {
    private val mixin = (imgKey + subKey).let { key ->
        require(imgKey.length == 32 && subKey.length == 32) { "签名参数无效" }
        MIXIN_KEY_ENC_TAB.take(32).map { key[it] }.joinToString("")
    }

    fun sign(params: Map<String, String>, wts: Long = System.currentTimeMillis() / 1000): String {
        val query = ((params - "w_rid") + ("wts" to wts.toString())).toSortedMap()
            .entries.joinToString("&") { (key, value) ->
                encode(key) + "=" + encode(value.filterNot { it in "!'()*" })
            }
        val digest = MessageDigest.getInstance("MD5").digest((query + mixin).toByteArray())
        return query + "&w_rid=" + digest.joinToString("") { "%02x".format(it) }
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")
        .replace("+", "%20").replace("%7E", "~")

    companion object {
        private val MIXIN_KEY_ENC_TAB = intArrayOf(
            46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
            27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
            37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
            22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
        )
    }
}
