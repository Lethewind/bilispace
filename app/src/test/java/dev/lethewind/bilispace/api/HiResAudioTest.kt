package dev.lethewind.bilispace.api

import dev.lethewind.bilispace.api.DashStreamSelector.Source
import dev.lethewind.bilispace.model.DashStream
import dev.lethewind.bilispace.model.PlayStreamInfo
import org.junit.Assert.*
import org.junit.Test

class HiResAudioTest {
    private val aac = DashStream(30280, "aac", listOf("backup", "aac", ""), 320, codecs = "mp4a.40.2")
    private val dolby = DashStream(30250, "dolby", bandwidth = 990, codecs = "EC-3")
    private val flac = DashStream(30251, "lossless", listOf("flac2"), 900, codecs = "fLaC")
    private val info = PlayStreamInfo("BV", 1, 80, emptyList(),
        listOf(DashStream(80, "hevc", listOf("cdn"), codecId = 12), DashStream(80, "avc", codecId = 7)),
        listOf(dolby, flac.copy(baseUrl = "low", bandwidth = 700), flac,
            aac.copy(baseUrl = "low-aac", codecs = "AAC", bandwidth = 128), aac), "mp4")

    @Test fun defaultKeepsBestAacAndLegacyNonAacOrder() {
        val selected = DashStreamSelector.select(info)
        assertEquals(selected, DashStreamSelector.select(info, preferHiResAudio = false))
        assertEquals(aac, selected.audio)
        assertEquals(listOf("aac", "backup"), selected.sources.mapNotNull { it.audio }.distinct())
        assertEquals(dolby, DashStreamSelector.select(info.copy(audioStreams = listOf(flac, dolby))).audio)
    }

    @Test fun bestFlacBeforeDolbyWithAllAacPairsAtEndOfDashRetries() {
        val selected = DashStreamSelector.select(info, preferHevc = false, preferHiResAudio = true)
        assertEquals(flac, selected.audio)
        assertEquals(Source("avc", "lossless"), selected.sources.first())
        val expected = listOf("avc", "hevc", "cdn").flatMap { video ->
            listOf("aac", "backup").map { Source(video, it, usePlatformVideoParser = video != "avc") }
        }
        assertEquals(expected.toSet(), selected.sources.drop(6).dropLast(1).toSet())
        assertEquals(setOf("lossless", "flac2"), selected.sources.take(6).map { it.audio }.toSet())
        assertEquals(Source("mp4"), selected.sources.last())
        assertEquals(selected.sources.distinct(), selected.sources)
    }

    @Test fun eitherDolbyCodecUsesHighestRateAndBackupOnlyAac() {
        val backup = aac.copy(baseUrl = " ", codecs = "AAC")
        for (codec in listOf("ac-3", "EC-3")) {
            val best = dolby.copy(codecs = codec)
            val streams = listOf(flac.copy(baseUrl = "", backupUrls = emptyList()),
                dolby.copy(bandwidth = 100), best, backup)
            val selected = DashStreamSelector.select(info.copy(audioStreams = streams), preferHiResAudio = true)
            assertEquals(best, selected.audio)
            assertEquals(listOf("dolby", "backup", "aac"), selected.sources.mapNotNull { it.audio }.distinct())
        }
    }

    @Test fun absentTracksDoNotAddSilentOrDuplicateSources() {
        for (only in listOf(aac, dolby, flac)) {
            val single = info.copy(audioStreams = listOf(only))
            assertEquals(DashStreamSelector.select(single), DashStreamSelector.select(single, preferHiResAudio = true))
        }
        val silent = info.copy(audioStreams = emptyList())
        assertTrue(DashStreamSelector.select(silent, preferHiResAudio = true).sources.all { it.audio == null })
    }
}
