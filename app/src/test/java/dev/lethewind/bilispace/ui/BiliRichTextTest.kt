package dev.lethewind.bilispace.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class BiliRichTextTest {
    @Test fun acceptsTwoDigitMinutesAndSecondsIncludingBothEndpoints() {
        assertLinks(
            "00:00 01:02 59:59",
            timestamp("00:00", 0),
            timestamp("01:02", 62),
            timestamp("59:59", 3599),
        )
    }

    @Test fun acceptsOneOrMoreHourDigits() {
        assertLinks(
            "1:00:00 12:34:56 123:59:59",
            timestamp("1:00:00", 3600),
            timestamp("12:34:56", 45296),
            timestamp("123:59:59", 446399),
        )
    }

    @Test fun acceptsFullWidthColonsAndPreservesTheirSpelling() {
        assertLinks(
            "02：03，2：03：04",
            timestamp("02：03", 123),
            timestamp("2：03：04", 7384),
        )
    }

    @Test fun requiresExactlyTwoDigitsForMinutesAndSeconds() {
        assertLinks("1:23 01:2 001:23 01:234 1:2:03 1:02:3")
    }

    @Test fun rejectsOutOfRangeFieldsWithoutLinkingShorterFragments() {
        assertLinks("60:00 00:60 99：59 1:60:00 1:00:60 12：34：60")
    }

    @Test fun includesDurationLimitAndRejectsOneSecondOver() {
        assertLinks(
            "00:59 01:00 01:01",
            timestamp("00:59", 59),
            timestamp("01:00", 60),
            maxDurationSec = 60,
        )
    }

    @Test fun appliesDurationToEntireHourTimestamp() {
        assertLinks(
            "1：00：01 1:00:02 2:00:00",
            timestamp("1：00：01", 3601),
            maxDurationSec = 3601,
        )
    }

    @Test fun ignoresTimestampsTouchingAsciiLettersOrDigits() {
        assertLinks("a01:23 01:23Z 901:23 01:239 B1:02:03 1:02:03x 1:02:034")
    }

    @Test fun recognizesLinksDirectlyBetweenChineseCharacters() {
        assertLinks(
            "从03：05开始看视频BV1AbCdE1234的解说",
            timestamp("03：05", 185),
            video("BV1AbCdE1234"),
        )
    }

    @Test fun skipsTimestampsInUrlPathsQueriesAndFragments() {
        assertLinks("http://example.org/01:23?t=02:34#03:45")
    }

    @Test fun skipsVideoIdsInUrlsAndResumesAfterWhitespace() {
        assertLinks(
            "https://www.bilibili.com/video/BV1AbCdE1234/?t=01:23\nBV1987654321 02:34",
            video("BV1987654321"),
            timestamp("02:34", 154),
        )
    }

    @Test fun acceptsNineAlphanumericCharactersAfterBv1AndPreservesCase() {
        assertLinks(
            "BV1000000000、BV1aBcDeFgHi、BV1AbCdE1234",
            video("BV1000000000"),
            video("BV1aBcDeFgHi"),
            video("BV1AbCdE1234"),
        )
    }

    @Test fun rejectsWrongPrefixLengthAndNonAlphanumericVideoIds() {
        assertLinks("bv1AbCdE1234 BV2AbCdE1234 BV1AbCdE123 BV1AbCdE12345 BV1AbCd_1234 BV1AbCd-1234")
    }

    @Test fun ignoresVideoIdsTouchingAsciiLettersOrDigits() {
        assertLinks("aBV1AbCdE1234 BV1AbCdE1234Z 0BV1AbCdE1234 BV1AbCdE12349")
    }

    @Test fun keepsRepeatedAndMixedLinksInOrderAlongsideInvalidText() {
        assertLinks(
            "  🎬 00:05\tBV1AbCdE1234\r\n60:01（00:05）01:01，BV1987654321！  ",
            timestamp("00:05", 5),
            video("BV1AbCdE1234"),
            timestamp("00:05", 5),
            video("BV1987654321"),
            maxDurationSec = 60,
        )
    }

    @Test fun preservesEmptyAndPlainText() {
        assertLinks("")
        assertLinks(" \t纯文本\n没有链接。  ")
    }

    private data class Link(val text: String, val timestampSec: Int?, val bvid: String?)

    private fun timestamp(text: String, seconds: Int) = Link(text, seconds, null)

    private fun video(bvid: String) = Link(bvid, null, bvid)

    private fun assertLinks(text: String, vararg expected: Link, maxDurationSec: Int = 0) {
        val segments = parseBiliTextLinks(text, maxDurationSec)
        assertEquals(text, segments.joinToString("") { it.text })
        val links = segments
            .filter { it.timestampSec != null || it.bvid != null }
            .map { Link(it.text, it.timestampSec, it.bvid) }
        assertEquals(text, expected.toList(), links)
    }
}
