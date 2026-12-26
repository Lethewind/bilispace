package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import dev.lethewind.bilispace.BiliSpaceApp
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.withSubtitleSafeDanmaku
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** The real Application, without declaring PICO windows and stages that the JVM cannot host. */
@Implements(className = "com.pico.spatial.ui.foundation.dsl.SpatialAppScopeKt", isInAndroidSdk = false)
@Suppress("UNUSED_PARAMETER")
class NoSpatialScenes {
    companion object {
        @JvmStatic @Implementation
        fun launch(application: Application, content: Function1<*, *>) = Unit
    }
}

/** v1.0.1: what the player shows and saves must be what the viewer chose and typed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V101PlayerAndCinemaBugfixTest : VisualWindowTest() {
    private val saved = mutableListOf<DanmakuSettings>()
    private val posted = mutableListOf<Pair<String, Long?>>()
    private var persisted = AppSettings()
    private val actions: BiliSpaceActions = object : BiliSpaceActions by data {
        override fun updateDanmakuSettings(transform: (DanmakuSettings) -> DanmakuSettings) {
            persisted = persisted.copy(danmakuSettings = transform(persisted.danmakuSettings))
            saved += persisted.danmakuSettings
        }
        override fun postComment(message: String, rootRpid: Long?) { posted += message to rootRpid }
    }

    private fun type(value: String) {
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(value)))
        settle()
    }

    private fun typed() = field().config[SemanticsProperties.EditableText].text

    private fun selected(node: SemanticsNode) = generateSequence(node) { it.parent }
        .firstNotNullOf { it.config.getOrNull(SemanticsProperties.Selected) }

    // ---- The spatial hosts hand the player a wrapper around the controller

    @Test
    @Config(
        application = BiliSpaceApp::class, shadows = [NoSpatialScenes::class],
        instrumentedPackages = ["com.pico.spatial.ui.foundation.dsl"],
    )
    fun spatialHostsShowTheSavedPlayerSettings() {
        lateinit var app: BiliSpaceApp
        window({
            app = LocalContext.current.applicationContext as BiliSpaceApp
            PlayerCinemaWindow(
                data.player.copy(isPlaying = false, highEnergyCurve = listOf(.1f, .8f, .3f, .9f, .2f)),
                app.controller.windowActions, videoSurface = {}, v2 = data.cinema,
            )
        }) {
            assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.StateDescription) == "高能波形" })
            app.controller.updateSettings {
                it.copy(skipIntroSec = 60, skipOutroSec = 30, highEnergyBarEnabled = false)
            }
            settle()
            assertTrue(
                "The switched off energy wave stays off",
                nodes.none { it.config.getOrNull(SemanticsProperties.StateDescription) == "高能波形" },
            )
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            text("片头 60秒")
            text("片尾 30秒")
            tap("片头 60秒")
            assertEquals(90, app.controller.state.value.settings.skipIntroSec)
            text("片头 90秒")
        }
    }

    // ---- Subtitle-safe danmaku overrides are for drawing only

    @Test fun aSubtitledVideoDoesNotFlipTheSavedBottomDanmakuChoice() {
        data.player = data.player.copy(isPlaying = false, subtitleAvailable = true, subtitlesEnabled = true)
        val shown = data.player.withSubtitleSafeDanmaku()
        assertEquals(false, shown.danmakuSettings.showBottom)
        window({
            PlayerCinemaWindow(shown, actions, videoSurface = {}, v2 = data.cinema, appSettings = persisted)
        }) {
            tap(icon("更多功能").boundsInRoot.center)
            tap("弹幕设置")
            assertTrue("The saved choice is on", selected(text("底部")))
            tap("底部")
            assertEquals("Switching off what looked on", false, saved.last().showBottom)
        }
    }

    // ---- Comments around a reply thread

    private val comments = List(30) {
        CommentItem(it + 1L, "观众$it", "", 3, "第 $it 条热评", 5, 1_700_000_000, subReplyCount = 2)
    }

    private fun companion(verify: () -> Unit) {
        data.player = data.player.copy(companionOpen = true, companionTab = CompanionTab.COMMENTS, comments = comments)
        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                Box(Modifier.fillMaxSize()) { CompanionPanel(data.player, actions, UiV2Callbacks()) }
            }
        }, verify)
    }

    private fun openThread(root: CommentItem) {
        data.player = data.player.copy(activeCommentThread = CommentThreadState(root))
        settle()
    }

    private fun closeThread() {
        data.player = data.player.copy(activeCommentThread = null)
        settle()
    }

    private fun scrollTo(index: Int) {
        val list = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
        assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(index))
        settle()
    }

    @Test fun theStandaloneCompanionReturnsToTheSamePlaceInTheHotComments() = companion {
        scrollTo(20)
        text("第 20 条热评")
        openThread(comments[20])
        text("返回热评 · 2 条回复")
        closeThread()
        text("第 20 条热评")
        assertTrue(texts("第 0 条热评").isEmpty())
    }

    @Test fun aHalfTypedHotCommentSurvivesAVisitToAReplyThread() = companion {
        type("写到一半")
        openThread(comments[0])
        assertEquals("A reply starts empty", "", typed())
        type("回复草稿")
        closeThread()
        assertEquals("写到一半", typed())
        openThread(comments[0])
        assertEquals("", typed())
        closeThread()
        data.player = data.player.copy(detail = data.player.detail!!.copy(bvid = "other"))
        settle()
        assertEquals("Never carried to another video", "", typed())
    }

    private fun send(text: String) {
        type(text)
        tap("发送")
    }

    @Test fun aReplyNeverErasesARejectedHotComment() = companion {
        send("被拒绝的热评")
        data.player = data.player.copy(commentSending = true)
        settle()
        data.player = data.player.copy(commentSending = false)
        settle()
        openThread(comments[0])
        send("一条回复")
        data.player = data.player.copy(commentsSent = 1)
        settle()
        assertEquals("", typed())
        closeThread()
        assertEquals("被拒绝的热评", typed())
        assertEquals(listOf("被拒绝的热评" to null, "一条回复" to 1L), posted)
    }

    @Test fun aHotCommentAcceptedDuringAThreadVisitIsCleared() = companion {
        send("发出去的热评")
        openThread(comments[0])
        data.player = data.player.copy(commentsSent = 1)
        settle()
        send("一条回复")
        closeThread()
        assertEquals("", typed())
    }
}
