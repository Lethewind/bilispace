@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.state

import android.os.Looper
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.deferredMockDispatcher
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.BiliMediaPlayerController
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

abstract class PlaybackControllerFixture {
    protected class Decoder(withSelectedAudio: Boolean = false) {
        var position = 0L
        var bufferAhead = 0L
        var duration = 90_000L
        var seekable = true
        var play = true
        var state = Player.STATE_READY
        var volume = 1f
        var prepares = 0
        var tracks = if (withSelectedAudio) {
            val aac = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()
            Tracks(listOf(Tracks.Group(TrackGroup(aac), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
        } else Tracks.EMPTY
        var released = false
        val seeks = mutableListOf<Long>()
        lateinit var listener: Player.Listener
        val player = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java)) { _, method, args ->
            check(!released)
            when (method.name) {
                "addListener" -> listener = args.single() as Player.Listener
                "getDuration" -> duration
                "getBufferedPosition" -> position + bufferAhead
                "getCurrentPosition" -> position
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "getVideoFormat", "getAudioFormat", "getPlayerError" -> null
                "getCurrentTracks" -> tracks
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getVideoSize" -> VideoSize.UNKNOWN
                "getPlaybackState" -> state
                "getPlayWhenReady" -> play
                "isPlaying" -> play && state == Player.STATE_READY
                "isCurrentMediaItemSeekable" -> seekable
                "setMediaSource" -> position = args[1] as Long
                "setPlayWhenReady" -> play = args.single() as Boolean
                "setVolume" -> volume = args.single() as Float
                "seekTo" -> {
                    position = args.single() as Long
                    seeks.add(position)
                    state = Player.STATE_READY
                }
                "pause" -> play = false
                "play" -> play = true
                "prepare" -> prepares++
                "release" -> released = true
                "removeListener", "setVideoTextureView", "clearVideoSurface", "stop", "clearMediaItems",
                "setPlaybackSpeed", "setPlaybackParameters" -> Unit
                else -> error("Unexpected decoder call ${method.name}")
            }
        } as ExoPlayer

        fun sample(ms: Long) {
            position = ms
            listener.onEvents(player, Player.Events(FlagSet.Builder().build()))
        }

        fun end() {
            play = false
            state = Player.STATE_ENDED
            listener.onPlaybackStateChanged(state)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    protected val context get() = RuntimeEnvironment.getApplication()
    protected val clock get() = shadowOf(Looper.getMainLooper())
    protected val card = VideoCard("BVclip", title = "clip", coverUrl = "", authorName = "up")
    private val decoders = mutableListOf<Decoder>()
    protected val decoder get() = decoders.last()
    protected lateinit var controller: BiliSpaceController
    protected val ui get() = controller.state.value.player

    protected var episodeBvid = "BVepisode"
    protected var relatedBvid = "BVrelated"
    /** Subtitle file body for the first part; null means the video has no subtitle track. */
    protected var subtitleBody: String? = null
    protected var subtitleHttpCode: Int = 200
    protected var subtitleRequests = 0

    protected var reply: (Request) -> String? = { null }
    internal var testWindows: PlayerWindows? = null

    protected fun createController(warm: Boolean = false, signedIn: Boolean = false) {
        if (signedIn) BiliCookieStore(context).save(listOf("SESSDATA=fixture", "bili_jct=test"))
        val http = OkHttpClient.Builder().dispatcher(deferredMockDispatcher()).addInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            reply(request)?.let { body ->
                return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(body.toResponseBody()).build()
            }
            val subtitles = subtitleBody
            if (url.pathSegments.last() == "cues.json" && subtitles != null) {
                subtitleRequests++
                return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(subtitleHttpCode)
                    .message(if (subtitleHttpCode == 200) "OK" else "Error")
                    .body(subtitles.toResponseBody()).build()
            }
            val data = when (url.pathSegments.last()) {
                "nav" -> """{"isLogin":$signedIn,"mid":7,"wbi_img":{"img_url":"${"1".repeat(32)}","sub_url":"${"2".repeat(32)}"}}"""
                "toview" -> """{"list":[{"bvid":"BVseason","title":"series"},
                    {"bvid":"BVclip","title":"clip"},{"bvid":"BVnext","title":"next","cid":24,"aid":19},
                    {"bvid":"BVlast","title":"last","cid":24}]}"""
                "related" -> """[{"bvid":"$relatedBvid","title":"related"}]"""
                "v2" -> if (url.queryParameter("cid") == "23") """{${if (subtitles == null) "" else
                    """"subtitle":{"subtitles":[{"lan":"zh-CN","subtitle_url":"https://i0.hdslb.com/cues.json"}]},"""}"view_points":[
                    {"from":40,"to":90,"content":"结尾"},{"from":5,"to":20,"content":"开场"},
                    {"from":20,"to":40,"content":"正文"}]}""" else "{}"
                "view" -> """{"bvid":"${url.queryParameter("bvid")}","title":"clip","aid":18,
                    "ugc_season":{"title":"series","sections":[{"episodes":[
                        {"bvid":"BVseason","title":"one"},{"bvid":"$episodeBvid","title":"two"}]}]},
                    "pages":[{"cid":23},{"cid":24}],"owner":{"mid":42,"name":"up"}}"""
                "playurl" -> """{"quality":80,"dash":{
                    "video":[{"id":80,"baseUrl":"https://example.org/video"}],
                    "audio":[{"id":30280,"baseUrl":"https://example.org/aac","codecs":"mp4a.40.2"}],
                    "flac":{"audio":{"id":30251,"baseUrl":"https://example.org/flac",
                        "backupUrl":["https://example.org/backup"]}}}}"""
                else -> "{}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"code":0,"data":$data}""".toResponseBody()).build()
        }.build()
        controller = BiliSpaceController(context, windows = testWindows ?: createPlayerWindows(context), mediaFactory = { _, cookies, ended ->
            BiliMediaPlayerController(cookies, { Decoder(withSelectedAudio = warm).also(decoders::add).player }, warm, ended)
        }) { BiliApiClient(it, http) }
    }

    protected fun start(warm: Boolean = false) {
        createController(warm)
        controller.openVideo(card)
        awaitStream()
    }

    protected fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (!condition()) {
            check(ui.error == null && System.nanoTime() < deadline) { "Playback unavailable: ${ui.error}" }
            clock.idle()
            Thread.sleep(2)
        }
        clock.idle()
    }

    protected fun awaitStream() = await { !ui.loading && ui.streamInfo != null }

    @After fun close() {
        if (::controller.isInitialized) controller.closePlayer()
    }
}
