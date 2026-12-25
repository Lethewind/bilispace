package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.WbiSigner
import org.junit.Assert.*
import org.junit.Test

class WbiSignerTest {
    private val signer = WbiSigner("7cd084941338484aae1ad9425b84077c", "4932caff0ff746eab6f01bf08b70ac45")

    @Test fun fixedVectorIncludesTimeAndSortedParameters() {
        assertEquals(
            "bar=514&baz=1919810&foo=114&wts=1702204169&w_rid=6149fdadf571698ca7e6a567265cd0ee",
            signer.sign(mapOf("foo" to "114", "bar" to "514", "baz" to "1919810"), 1702204169),
        )
    }

    @Test fun filtersBeforeEncodingAndReplacesOldSignature() {
        assertEquals(
            "a=%E7%A9%BA%20%2B~%2F%25&b=&wts=1&w_rid=b559648556e18a41b46d5854405b8180",
            signer.sign(mapOf("b" to "!'()*", "a" to "空 +~/%", "w_rid" to "old", "wts" to "0"), 1),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsShortKeys() {
        WbiSigner("a", "b")
    }
}
