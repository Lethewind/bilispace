package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.DashStreamSelector
import dev.lethewind.bilispace.api.DashStreamSelector.Source
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.supportsPlatformVideoParser
import org.junit.Assert.*
import org.junit.Test

class DashStreamSelectorTest {
    private val avc = DashStream(80, "avc", codecs = "avc1.640032", bandwidth = 500)
    private val hevc = DashStream(80, "hevc", listOf("v2", "hevc"), codecId = 12)
    private val av1 = DashStream(80, "av1", codecs = "av01.0", bandwidth = 800)
    private val audio = DashStream(30280, "aac", listOf("a2"), codecs = "mp4a.40.2", bandwidth = 192)
    private val info = PlayStreamInfo(
        "BV", 1, 80, emptyList(), listOf(av1, avc, hevc, avc.copy(id = 64)),
        listOf(audio.copy(bandwidth = 320, codecs = "ec-3"), audio.copy(bandwidth = 128), audio), "mp4",
    )

    @Test fun ordinaryInitialPlayAndResumePreferAvcWithoutDroppingQuality() {
        val initial = DashStreamSelector.select(info, 80)
        assertEquals(avc, initial.video)
        assertEquals(Source("avc", "aac"), initial.sources.first())
        assertTrue(Source("hevc", "aac", usePlatformVideoParser = true) in initial.sources)
        val resume = DashStreamSelector.select(info, 120, resuming = true)
        assertEquals(avc, resume.video)
        assertEquals(Source("avc", "aac"), resume.sources.first())
        assertTrue(Source("hevc", "aac", usePlatformVideoParser = true) in resume.sources)
        val lowerAvc = info.copy(videoStreams = listOf(avc.copy(id = 64), hevc, av1))
        assertEquals(hevc, DashStreamSelector.select(lowerAvc, resuming = true).video)
        val byId = avc.copy(id = 116, codecs = "", codecId = 7)
        val fullHd = info.copy(videoStreams = listOf(hevc.copy(id = 116), byId))
        assertEquals(byId, DashStreamSelector.select(fullHd, 116, resuming = true).video)
    }

    @Test fun hevcUsesThePlatformFromApi30ForAllMirrorsAndAudioPairsOnly() {
        val flac = audio.copy(baseUrl = "flac", backupUrls = emptyList(), codecs = "flac")
        for (codec in listOf("hev1.1.6", "hvc1.1", "dvhe.05", "dvh1.05", "")) {
            val high = hevc.copy(id = 120, width = 3840, height = 2160, codecs = codec,
                codecId = if (codec.isEmpty()) 12 else 0)
            val streams = info.copy(currentQn = 120, audioStreams = listOf(flac, audio),
                videoStreams = listOf(avc.copy(id = 120), av1.copy(id = 120), high))
            for (sdk in listOf(29, 30, 32, 35)) {
                val selected = DashStreamSelector.select(streams, preferHiResAudio = true,
                    platformParserAvailable = supportsPlatformVideoParser(sdk))
                assertEquals(high, selected.video)
                assertEquals(Source("hevc", "flac", usePlatformVideoParser = sdk >= 30), selected.sources.first())
                for (source in selected.sources) {
                    val isHevc = source.video == "hevc" || source.video == "v2"
                    assertEquals("sdk=$sdk codec=$codec $source", isHevc && sdk >= 30, source.usePlatformVideoParser)
                }
            }
        }
    }

    @Test fun x86SdHigh51UsesPlatformParsedHevcOnFirstPlayAndResume() {
        val flac = audio.copy(baseUrl = "flac", backupUrls = emptyList(), codecs = "flac")
        for (qn in listOf(16, 32)) {
            val high = avc.copy(id = qn, codecs = "avc1.640033", width = if (qn == 32) 852 else 640)
            val alternate = hevc.copy(id = qn, codecs = "hvc1.1.6.L120.90")
            val video = info.copy(videoStreams = listOf(high, alternate), audioStreams = listOf(flac, audio))
            for (resume in listOf(false, true)) {
                val selected = DashStreamSelector.select(video, x86Emulator = true, resuming = resume,
                    preferHiResAudio = true)
                assertEquals(alternate, selected.video)
                assertEquals(Source("hevc", "flac", usePlatformVideoParser = true), selected.sources.first())
                assertEquals(flac, selected.audio)
                assertEquals(audio, selected.fallbackAudio)
                assertTrue(Source("v2", "aac", usePlatformVideoParser = true) in selected.sources)
                assertFalse(selected.sources.any { it.video == "avc" })
                assertEquals(Source("mp4"), selected.sources.last())
                assertEquals(high, DashStreamSelector.select(video, resuming = resume).video)
            }
            assertEquals(alternate, DashStreamSelector.select(video, x86Emulator = true, preferHevc = false).video)
            assertEquals(alternate, DashStreamSelector.select(video, x86Emulator = true, avcFallback = { it == qn }).video)
        }
    }

    @Test fun x86KeepsOrdinaryAvcAndNeverDropsQualityForTheWorkaround() {
        val high = avc.copy(id = 32, codecs = "avc1.640033", bandwidth = 900)
        val normal = avc.copy(id = 32, baseUrl = "normal", width = 852)
        fun select(vararg tracks: DashStream) =
            DashStreamSelector.select(info.copy(videoStreams = tracks.toList()), x86Emulator = true)
        assertEquals(normal, select(high, normal, hevc.copy(id = 32)).video)
        assertEquals(Source("normal", "aac"), select(normal, hevc.copy(id = 32)).sources.first())
        assertEquals(listOf(Source("mp4")), select(high, hevc.copy(id = 16)).sources)
        val onlyHigh = info.copy(videoStreams = listOf(high), fallbackMp4Url = null)
        assertEquals(high, DashStreamSelector.select(onlyHigh, x86Emulator = true).video)
        assertEquals(high.copy(id = 80), select(high.copy(id = 80), hevc).video)
        val premium = hevc.copy(id = 126, codecs = "dvh1.05")
        assertEquals(Source("hevc", "aac", usePlatformVideoParser = true),
            select(high.copy(id = 126), premium).sources.first())
    }

    @Test fun highQualityResumesKeepHevcAndLosslessAudioUnlessThatQualityFailed() {
        val flac = audio.copy(baseUrl = "flac", codecs = "flac")
        for (qn in listOf(120, 125, 126, 127)) {
            val premium = hevc.copy(id = qn, codecId = 0, codecs = if (qn == 126) "dvh1.05" else "hvc1.1")
            val video = info.copy(currentQn = qn, videoStreams = listOf(avc.copy(id = qn), premium),
                audioStreams = listOf(flac, audio))
            val resume = DashStreamSelector.select(video, preferHiResAudio = true, resuming = true)
            assertEquals(premium, resume.video)
            assertEquals(flac, resume.audio)
            assertEquals(audio, resume.fallbackAudio)
            assertEquals(avc.copy(id = qn), DashStreamSelector.select(video, avcFallback = { it == qn }).video)
        }
    }

    @Test fun disablingHevcPreferenceUsesAvcFirstAndRetainsFallback() {
        val selected = DashStreamSelector.select(info, preferHevc = false)
        assertEquals(avc, selected.video)
        assertTrue(selected.sources.any { it.video == "hevc" })
    }

    @Test fun selectsCompatibleCodecAndBestAac() {
        val premium = info.copy(
            currentQn = 120,
            videoStreams = listOf(av1.copy(id = 120), avc.copy(id = 120), hevc.copy(id = 120)),
        )
        val selected = DashStreamSelector.select(premium, 120)
        assertEquals(hevc.copy(id = 120), selected.video)
        assertEquals(audio, selected.audio)
        assertEquals(Source("hevc", "aac", usePlatformVideoParser = true), selected.sources.first())
        assertEquals(Source("v2", "a2", usePlatformVideoParser = true), selected.sources[1])
        assertTrue(Source("v2", "aac", usePlatformVideoParser = true) in selected.sources)
        assertEquals(Source("mp4"), selected.sources.last())
        assertEquals(selected.sources.distinct(), selected.sources)
    }

    @Test fun usableAacBeatsHigherBitrateFallbacksEvenWithOnlyABackupUrl() {
        val aac = audio.copy(baseUrl = " ", codecs = "AAC", bandwidth = 256)
        val selected = DashStreamSelector.select(info.copy(audioStreams = listOf(
            audio, audio.copy(codecs = "", bandwidth = 1024),
            audio.copy(codecs = "fLaC", bandwidth = 900), aac,
        )))
        assertEquals(aac, selected.audio)
        assertEquals(Source("avc", "a2"), selected.sources.first())
    }

    @Test fun unavailableAacFallsBackToDolbyOrFlacByBandwidth() {
        val unavailable = audio.copy(baseUrl = "", backupUrls = listOf(" "), bandwidth = 1500)
        val dolby = DashStream(30250, "dolby", codecs = "EC-3", bandwidth = 640)
        val flac = DashStream(30251, "lossless", codecs = "fLaC", bandwidth = 900)
        val dolbyOnly = info.copy(audioStreams = listOf(unavailable, dolby))
        assertEquals(Source("avc", "dolby"), DashStreamSelector.select(dolbyOnly).sources.first())
        val both = dolbyOnly.copy(audioStreams = dolbyOnly.audioStreams + flac)
        assertEquals(flac, DashStreamSelector.select(both).audio)
    }

    @Test fun ac3CanBeSelectedWithoutDisplacingAac() {
        val dolby = DashStream(30250, "dolby", codecs = "AC-3", bandwidth = 640)
        assertEquals(dolby, DashStreamSelector.select(info.copy(audioStreams = listOf(dolby))).audio)
        assertEquals(audio, DashStreamSelector.select(info.copy(audioStreams = listOf(dolby, audio))).audio)
    }

    @Test fun missingCodecRemainsALastResortAndUnsupportedCodecsAreSkipped() {
        val unspecified = audio.copy(codecs = "")
        val unsupported = audio.copy(codecs = "unsupported", bandwidth = 2048)
        val fallback = info.copy(audioStreams = listOf(unsupported, unspecified))
        assertEquals(unspecified, DashStreamSelector.select(fallback).audio)
        assertNull(DashStreamSelector.select(info.copy(audioStreams = listOf(unsupported))).audio)
    }

    @Test fun staysBelowTargetWhenPossible() {
        assertEquals(64, DashStreamSelector.select(info, 70).video!!.id)
        assertEquals(64, DashStreamSelector.select(info, 16).video!!.id)
        assertEquals(80, DashStreamSelector.select(info, 120).video!!.id)
    }

    @Test fun avcBeforeAv1AndAv1OnlyWorks() {
        assertEquals(avc, DashStreamSelector.select(info.copy(videoStreams = listOf(av1, avc))).video)
        assertEquals(av1, DashStreamSelector.select(info.copy(videoStreams = listOf(av1))).video)
    }

    @Test fun handlesSilentAndMp4OnlySources() {
        val silent = info.copy(audioStreams = emptyList(), videoStreams = listOf(avc))
        assertEquals(Source("avc"), DashStreamSelector.select(silent).sources.first())
        val mp4 = info.copy(videoStreams = emptyList())
        assertEquals(listOf(Source("mp4")), DashStreamSelector.select(mp4).sources)
        assertTrue(DashStreamSelector.select(mp4.copy(fallbackMp4Url = null)).sources.isEmpty())
    }
}
