package dev.lethewind.bilispace.diagnostics

import androidx.media3.common.PlaybackException
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.QrLoginState
import dev.lethewind.bilispace.model.UserProfile
import dev.lethewind.bilispace.testIpv4
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DiagnosticsRecorderTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, CrashStore.FILE_NAME) }
    private fun recorder() = DiagnosticsRecorder(CrashStore(file), window = { WindowSummary("Main", 2640, 1600, 2f) })
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.long

    @Test fun oldestEventsAndErrorsAreEvicted() {
        val recorder = recorder()
        repeat(250) { recorder.onEvent("event $it", null) }
        repeat(15) { recorder.onEvent("failure $it", IOException("n$it")) }
        val events = recorder.events()
        assertEquals(200, events.size)
        assertEquals("event 65", events.first().text("event"))
        assertEquals("failure 14", events.last().text("event"))
        val summary = recorder.summary()
        assertEquals(265L, summary.number("event_total"))
        val errors = summary.getValue("errors").jsonArray
        assertEquals((5..14).map { "failure $it" }, errors.map { it.jsonObject.text("event") })
    }

    @Test fun concurrentWritersLoseNothing() {
        val recorder = recorder()
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val jobs = (0 until 8).map { worker ->
            pool.submit {
                start.await()
                repeat(500) {
                    recorder.onEvent("first frame", if (it % 50 == 0) IOException("w$worker") else null)
                    if (it % 25 == 0) recorder.summary()
                }
            }
        }
        start.countDown()
        jobs.forEach { it.get(30, TimeUnit.SECONDS) } // Rethrows a worker's failure.
        pool.shutdown()
        val summary = recorder.summary()
        assertEquals(4_000L, summary.number("event_total"))
        assertEquals(4_000L, summary.getValue("player_counters").jsonObject.number("first_frame"))
        assertEquals(10, summary.getValue("errors").jsonArray.size)
        assertEquals((3_801L..4_000L).toList(), recorder.events().map { it.number("seq") })
    }

    @Test fun playerFailuresAndRecoveriesAreCounted() {
        val recorder = recorder()
        val error = PlaybackException("decoder", IOException("x"), PlaybackException.ERROR_CODE_DECODING_FAILED)
        recorder.onEvent("DASH qn=80 codecId=12", null)
        recorder.onEvent("playback", error)
        recorder.onEvent("codec flush retry", null)
        recorder.onEvent("codec flush retry failed", IllegalStateException())
        recorder.onEvent("playback stall positionMs=1 rebuild=true", null)
        recorder.onEvent("playback stall exhausted", null)
        val summary = recorder.summary()
        assertEquals(
            mapOf("decoder_rebuild" to 1L, "decoder_rebuild_failed" to 1L, "playback_error" to 1L,
                "stall_exhausted" to 1L, "stall_recovery" to 1L, "stream_loaded" to 1L),
            summary.getValue("player_counters").jsonObject.mapValues { it.value.jsonPrimitive.long },
        )
        assertEquals(1L, summary.getValue("player_error_codes").jsonObject.number("ERROR_CODE_DECODING_FAILED"))
        assertEquals("DASH qn=80 codecId=12", summary.text("last_stream"))
    }

    @Test fun crashSurvivesARestartWithoutCredentials() {
        val first = recorder()
        first.onEvent("application start", null)
        val cause = IOException("Cookie: SESSDATA=fakeSession; bili_jct=fakeCsrf")
        val address = testIpv4(192, 168, 1, 8).hostAddress
        first.recordCrash(Thread("worker"), IllegalStateException("access_key=hidden at $address", cause))

        val restarted = recorder() // A new process shares only the file.
        val crash = checkNotNull(restarted.lastCrash())
        assertEquals("worker", crash.text("thread"))
        assertEquals("java.lang.IllegalStateException", crash.getValue("error").jsonObject.text("type"))
        assertTrue(crash.text("stack").contains("crashSurvivesARestartWithoutCredentials"))
        assertTrue(crash.text("stack").contains("Caused by: java.io.IOException"))
        assertEquals("application start", crash.getValue("recent_events").jsonArray.single().jsonObject.text("event"))
        assertEquals(crash.number("time_ms"), restarted.summary().number("last_crash_time_ms"))
        val raw = file.readText()
        assertFalse(raw, listOf("fakeSession", "fakeCsrf", "hidden", "192.168").any(raw::contains))
        assertEquals(listOf(CrashStore.FILE_NAME), folder.root.list()?.toList())
    }

    @Test fun damagedCrashFileReadsAsNoneAndResetClearsEverything() {
        file.writeText("{\"schema\":1,")
        val recorder = recorder()
        assertNull(recorder.lastCrash())
        recorder.recordCrash(Thread.currentThread(), Error("boom"))
        assertNotNull(recorder.lastCrash())
        recorder.reset()
        assertNull(recorder.lastCrash())
        assertTrue(recorder.events().isEmpty())
        assertEquals(0L, recorder.summary().number("event_total"))
        assertFalse(file.exists())
    }

    @Test fun crashHandlerAlwaysHandsOver() {
        val handled = mutableListOf<Throwable>()
        val next = Thread.UncaughtExceptionHandler { _, error -> handled += error }
        val boom = Error("boom")
        DiagnosticsCrashHandler(recorder(), next).uncaughtException(Thread.currentThread(), boom)
        assertNotNull(CrashStore(file).read())
        // The parent path is a file, so writing must fail.
        val broken = DiagnosticsRecorder(CrashStore(File(file, "child.json")))
        DiagnosticsCrashHandler(broken, next).uncaughtException(Thread.currentThread(), boom)
        assertEquals(2, handled.size)
        handled.forEach { assertSame(boom, it) }
    }

    @Test fun crashHandlerRecordsOnlyFirstCrashAcrossConcurrentThreads() {
        val recorder = recorder()
        val forwarded = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val next = Thread.UncaughtExceptionHandler { _, error -> forwarded += error }
        val handler = DiagnosticsCrashHandler(recorder, next)
        val pool = Executors.newFixedThreadPool(8)
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        val errors = (0 until 8).map { IllegalStateException("concurrent-crash-$it") }
        val jobs = errors.mapIndexed { index, error ->
            pool.submit {
                ready.countDown()
                start.await()
                handler.uncaughtException(Thread("worker-$index"), error)
            }
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS))
        start.countDown()
        jobs.forEach { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()

        val uncaughtEvents = recorder.events().filter { it.text("event") == "uncaught" }
        assertEquals(1, uncaughtEvents.size)
        val crash = checkNotNull(recorder.lastCrash())
        assertEquals(
            uncaughtEvents.single().getValue("error").jsonObject.text("message"),
            crash.getValue("error").jsonObject.text("message"),
        )
        assertEquals(8, forwarded.size)
        assertEquals(errors.toSet(), forwarded.toSet())
    }

    @Test fun crashHandlerPreventsReentrancyAndPreservesRootCause() {
        lateinit var handler: DiagnosticsCrashHandler
        val forwarded = mutableListOf<Throwable>()
        val primary = IllegalStateException("primary-root-cause")
        val secondary = RuntimeException("secondary-crash")
        val reentrantFromRecorder = RuntimeException("reentrant-inside-recorder")
        // Create a cyclic cause chain as well to verify safe termination.
        val cycleA = IOException("cycle-a")
        val cycleB = IOException("cycle-b", cycleA)
        cycleA.initCause(cycleB)
        primary.initCause(cycleA)

        var recorderReentered = false
        val recorder = DiagnosticsRecorder(CrashStore(file), window = {
            if (!recorderReentered) {
                recorderReentered = true
                handler.uncaughtException(Thread.currentThread(), reentrantFromRecorder)
            }
            WindowSummary("Main", 2640, 1600, 2f)
        })
        var nextLoopAttempted = false
        val loopingNext = Thread.UncaughtExceptionHandler { thread, error ->
            forwarded += error
            if (!nextLoopAttempted && error === primary) {
                nextLoopAttempted = true
                // Simulate a misconfigured handler chain looping back into DiagnosticsCrashHandler.
                handler.uncaughtException(thread, secondary)
            }
        }
        handler = DiagnosticsCrashHandler(recorder, loopingNext)

        handler.uncaughtException(Thread("main"), primary)
        // A later sequential crash on the same handler must also not overwrite the first root cause.
        handler.uncaughtException(Thread("later"), secondary)

        val crash = checkNotNull(recorder.lastCrash())
        assertEquals("primary-root-cause", crash.getValue("error").jsonObject.text("message"))
        assertEquals(1, recorder.events().count { it.text("event") == "uncaught" })
        assertTrue(forwarded.any { it === primary })
        assertTrue(forwarded.any { it === secondary })
    }

    @Test fun pageSummaryNamesTheTopLayerAndNoPersonalData() {
        val recorder = recorder()
        assertEquals(JsonNull, recorder.summary().getValue("page"))
        val state = MutableStateFlow(MainBrowseUiState(
            activeTab = MainNavTab.SEARCH, searchQuery = "私密搜索词", user = UserProfile(987654L, "某用户", "")))
        recorder.onState(state)
        assertEquals("search", state.value.route())
        assertEquals("settings", state.value.copy(settingsOpen = true).route())
        assertEquals("player", state.value.copy(settingsOpen = true, player = PlayerUiState(isOpen = true)).route())
        assertEquals("login", state.value.copy(qrLogin = QrLoginState(visible = true), player = PlayerUiState(isOpen = true)).route())
        state.value = state.value.copy(player = PlayerUiState(isOpen = true))
        val summary = recorder.summary()
        assertEquals("player", summary.getValue("page").jsonObject.text("route"))
        assertEquals(1320L, summary.getValue("window").jsonObject.number("width_dp"))
        assertFalse(listOf("私密搜索词", "某用户", "987654").any(summary.toString()::contains))
    }
}
