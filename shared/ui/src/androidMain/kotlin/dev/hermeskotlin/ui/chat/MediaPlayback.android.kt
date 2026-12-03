package dev.hermeskotlin.ui.chat

import android.annotation.SuppressLint
import android.content.Context
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.Modifier
import dev.hermeskotlin.ui.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import dev.hermeskotlin.core.gateway.appGatewayOkHttp
import dev.hermeskotlin.core.media.MediaType
import dev.hermeskotlin.core.media.PlaySource
import dev.hermeskotlin.core.media.isNotPublicAddress
import dev.hermeskotlin.core.media.publicOnly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Decoder display geometry, not the encoded Format rotation (which may already have been applied). */
internal fun decodedVideoAspect(size: VideoSize): Float? {
    if (size.width <= 0 || size.height <= 0) return null
    val ratio = size.width * size.pixelWidthHeightRatio / size.height
    return ratio.takeIf { it.isFinite() && it > 0f }
}

@Composable
internal actual fun rememberChatMediaPlayer(): ChatMediaPlayer {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidChatMediaPlayer.get(context) }
}

@Composable
internal actual fun videoPlayIcon(playing: Boolean): ImageVector = ImageVector.vectorResource(
    if (playing) androidx.media3.ui.R.drawable.exo_styled_controls_pause else androidx.media3.ui.R.drawable.exo_styled_controls_play,
)

@Composable
internal actual fun rememberVideoTouchExploration(): Boolean {
    val manager = LocalContext.current.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    var enabled by remember(manager) { mutableStateOf(manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager.addTouchExplorationStateChangeListener(listener)
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

/**
 * A rebuilt screen (a turn of the phone, a fold) gets a new view on the same player, so the video plays on. Full
 * screen is Media3's own view with its controls; the window over the chat is a bare [TextureView], as a
 * SurfaceView ignores the window's rounded corners. The player draws into one of them at a time (see [SurfaceOwners]).
 */
@OptIn(UnstableApi::class)
@Composable
internal actual fun VideoSurface(player: ChatMediaPlayer, modifier: Modifier, controls: Boolean) {
    val android = player as? AndroidChatMediaPlayer
    if (controls) {
        val zoomLabel = stringResource(Res.string.chat_media_zoom_in)
        val resetLabel = stringResource(Res.string.chat_media_reset_zoom)
        AndroidView(
            factory = { context ->
                PlayerView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    // Back and the bar over the video do the rest; the player's own controls seek.
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    controllerAutoShow = true
                    // Coming from the window, the last frame stays up until the next one, not a black flash.
                    setKeepContentOnPlayerReset(true)
                    FullscreenVideoZoom(this, zoomLabel, resetLabel)
                }
            },
            update = { view -> android?.showOn(view, VideoMode.Full) },
            onRelease = { view -> android?.leave(view) },
            modifier = modifier,
        )
    } else {
        AndroidView(
            factory = { context -> TextureView(context) },
            // Inline and floating share this output, including while fullscreen covers it.
            update = { view -> android?.showOn(view, VideoMode.Inline) },
            onRelease = { view -> android?.leave(view) },
            modifier = modifier,
        )
    }
}

/**
 * The app's one [ExoPlayer] for chat audio and video, made on first use and released when nothing plays it.
 * Everything here runs on the main thread, the player's own.
 *
 * Its audio is media: it takes audio focus, so a phone call or another app's sound pauses it, and it pauses
 * when headphones come out. It plays only while Kyllene is in sight (the chat screen pauses it when it goes),
 * with no notification or media session.
 */
@OptIn(UnstableApi::class)
internal class AndroidChatMediaPlayer private constructor(
    private val context: Context,
    /** The app's gateway OkHttp client, with its client certificates; null where there's none (previews). */
    private val gatewayHttp: () -> OkHttpClient?,
) : ChatMediaPlayer {

    override val available = true
    override val inlineVideo = true

    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val _video = MutableStateFlow<ShownVideo?>(null)
    override val video: StateFlow<ShownVideo?> = _video.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val slot = PlayerSlot()
    private var loading: Job? = null
    private var ticking: Job? = null
    private var chat: Any? = null

    /** The clip held and how to fetch it, so [resume] can load it again after a failure or a pause mid-load. */
    private var held: Pair<PlayableMedia, (suspend () -> PlaySource)?>? = null
    private var loadedKey: String? = null

    /** The video views on screen (Media3's full-screen view, the window's texture); the newest draws the picture. */
    private val surfaces = SurfaceOwners<View>()

    /** The player while one is built; the video view follows it, as a clip that failed may get a new one. */
    private var exoPlayer: ExoPlayer? = null
        set(value) {
            field = value
            drawingOn = null
            // A released player's views let go of it; a new one is drawn into the newest view at once.
            if (value == null) surfaces.all().forEach { (it as? PlayerView)?.player = null } else attachSurface()
        }

    /**
     * The gateway's requests carry the sign-in: they go to the gateway alone, never on to a redirect. They start
     * from the app's gateway client ([appGatewayOkHttp]), so a gateway that asks for a client certificate gets the
     * same one the probe before them presented.
     */
    private val gatewayClient: OkHttpClient
        get() = gatewayClientMade ?: run {
            val base = gatewayHttp()
            val made = (base ?: OkHttpClient()).newBuilder().timeouts().followRedirects(false).followSslRedirects(false).build()
            // Kept only once made from the app's client, so one asked before Koin started isn't kept for good.
            made.also { if (base != null) gatewayClientMade = it }
        }

    private var gatewayClientMade: OkHttpClient? = null

    /**
     * Web addresses: no sign-in and no certificate go along, and only the open internet: a reply's link never
     * reaches into the user's own networks (as for link previews and the screens' players).
     */
    private val http by lazy { OkHttpClient.Builder().timeouts().publicOnly().build() }

    /** Whether the clip held comes from the web, not the gateway, for what its errors say. */
    private var fromWeb = false

    private fun OkHttpClient.Builder.timeouts() = connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = publish()

        // Still meant to play (loading the next clip, buffering), it keeps its claim; [pause] and [stop] give it up.
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) claimSpeaker() else if (loading?.isActive != true && exoPlayer?.playWhenReady != true) NowPlaying.app.stopped(this@AndroidChatMediaPlayer)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (loadedKey == null || loadedKey != slot.key) return
            _state.update { it.copy(phase = PlaybackPhase.Failed, failure = describe(error)) }
            stopTicking()
        }
    }

    /** A screen's player that's playing pauses for this one, from the tap on, not once the clip has loaded. */
    private fun claimSpeaker() = NowPlaying.app.started(this, NowPlaying.Group.Chat, ::pause)

    private fun savePosition() {
        val state = _state.value
        if (state.media?.type != MediaType.Video) return
        slot.rememberPosition(if (loading?.isActive == true || loadedKey != state.key) state else state.copy(positionMs = exoPlayer?.currentPosition ?: state.positionMs))
    }

    override fun play(media: PlayableMedia, resolve: (suspend () -> PlaySource)?) {
        savePosition()
        held = media to resolve
        claimSpeaker()
        // One clip at a time: another one, audio or video, takes the video's place.
        _video.update { it.afterPlay(media.key) }
        if (slot.claim(media.key) == PlayerSlot.Claim.Resume) {
            // Still being worked out: it starts once it's ready.
            if (loading?.isActive == true) return
            val exo = exoPlayer
            if (exo != null && _state.value.phase != PlaybackPhase.Failed) {
                if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0)
                exo.play()
                return
            }
            // Failed before: a tap retries from the video's saved position.
        }
        loading?.cancel()
        stopTicking()
        loadedKey = null
        exoPlayer?.stop()
        val startPosition = slot.savedPosition(media.key)
        _state.value = PlaybackState(key = media.key, media = media, phase = PlaybackPhase.Loading, positionMs = startPosition, speed = _state.value.speed.takeIf { media.type == MediaType.Audio } ?: 1f)
        loading = scope.launch {
            val source = when {
                media.bytes != null -> PlaySource.Bytes(media.bytes)
                resolve != null -> try {
                    resolve()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    PlaySource.Failed(dev.hermeskotlin.core.network.ApiResult.Unavailable(e.message.orEmpty()))
                }
                else -> null
            }
            // Another clip, or none, was asked for while this one was worked out.
            if (!slot.holds(media.key)) return@launch
            val mediaSource = when (source) {
                is PlaySource.Gateway -> progressive(OkHttpDataSource.Factory(gatewayClient).setDefaultRequestProperties(source.headers), source.url)
                is PlaySource.Web -> progressive(OkHttpDataSource.Factory(http), source.url)
                is PlaySource.Bytes -> progressive({ ByteArrayDataSource(source.bytes) }, "data:clip")
                is PlaySource.Failed -> {
                    _state.update { it.copy(phase = PlaybackPhase.Failed, failure = PlaybackFailure.File(playbackProblem(source.result))) }
                    return@launch
                }
                null -> {
                    _state.update { it.copy(phase = PlaybackPhase.Failed, failure = PlaybackFailure.CantPlay) }
                    return@launch
                }
            }
            fromWeb = source is PlaySource.Web
            val player = exoPlayer ?: build().also { exoPlayer = it }
            loadedKey = media.key
            player.setMediaSource(mediaSource, startPosition)
            player.setPlaybackSpeed(_state.value.speed)
            player.prepare()
            player.play()
        }
    }

    override fun pause() {
        NowPlaying.app.stopped(this)
        loading?.takeIf { it.isActive }?.let {
            // Still being worked out: it shouldn't start once it's ready. It stays the clip shown (paused, so the bar
            // and the window keep it), and playing it again loads it afresh.
            it.cancel()
            slot.clear()
            _state.update { it.copy(phase = PlaybackPhase.Paused) }
        }
        exoPlayer?.pause()
    }

    override fun resume() {
        val (media, resolve) = held ?: return
        play(media, resolve)
    }

    override fun seekTo(key: String, positionMs: Long) {
        if (!slot.holds(key) || loadedKey != key) return
        exoPlayer?.seekTo(positionMs)
        _state.update { it.copy(positionMs = positionMs) }
    }

    override fun setSpeed(key: String, speed: Float) {
        if (!slot.holds(key)) return
        exoPlayer?.setPlaybackSpeed(speed)
        _state.update { it.copy(speed = speed) }
    }

    override fun openVideo(media: PlayableMedia, resolve: (suspend () -> PlaySource)?, mode: VideoMode) {
        play(media, resolve)
        _video.value = ShownVideo(media, mode)
        attachSurface()
    }

    override fun showVideo(mode: VideoMode) {
        _video.update { it.movedTo(mode) }
        attachSurface()
    }

    override fun closeVideo() {
        if (_video.value == null) return
        stop()
    }

    override fun stop() {
        savePosition()
        NowPlaying.app.stopped(this)
        loading?.cancel()
        loading = null
        stopTicking()
        slot.clear()
        held = null
        loadedKey = null
        _video.value = null
        // The views let go of it before it goes.
        val released = exoPlayer
        exoPlayer = null
        released?.let {
            it.removeListener(listener)
            it.release()
        }
        _state.value = PlaybackState(speed = _state.value.speed)
    }

    override fun bindChat(token: Any) {
        if (chat == token) return
        chat = token
        stop()
        slot.clearSavedPositions()
    }

    /** [view] is on screen, for the video shown in [mode]. */
    fun showOn(view: View, mode: VideoMode) {
        surfaces.add(view, mode)
        attachSurface()
    }

    /** [view] left the screen; another one, if any, takes the picture back. */
    fun leave(view: View) {
        surfaces.remove(view)
        attachSurface()
    }

    /** The view the player draws into now, so a second call to attach it changes nothing. */
    private var drawingOn: View? = null

    /** Attach the replacement first, so Media3 never has to drop to a null output between two available views. */
    private fun attachSurface() {
        val exo = exoPlayer ?: return
        val mode = _video.value?.mode
        val owner = mode?.let { surfaces.owner(if (it == VideoMode.Full) VideoMode.Full else VideoMode.Inline) }
        val previous = drawingOn
        if (owner === previous) return
        when (owner) {
            is PlayerView -> owner.player = exo
            is TextureView -> exo.setVideoTextureView(owner)
        }
        drawingOn = owner
        // Media3's view-specific clears do not clear the new output.
        when (previous) {
            is PlayerView -> previous.player = null
            is TextureView -> exo.clearVideoTextureView(previous)
        }
    }

    private fun build(): ExoPlayer = ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_UNKNOWN).build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()
        .also { it.addListener(listener) }

    private fun progressive(factory: DataSource.Factory, uri: String) =
        ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(uri.toUri()))

    /** What the player is doing, for the clip held. */
    private fun publish() {
        val exo = exoPlayer ?: return
        val key = slot.key ?: return
        if (loadedKey != key) return
        if (_state.value.phase == PlaybackPhase.Failed && exo.playerError != null) return
        val phase = when {
            exo.isPlaying -> PlaybackPhase.Playing
            exo.playbackState == Player.STATE_ENDED -> PlaybackPhase.Ended
            exo.playbackState == Player.STATE_BUFFERING && exo.playWhenReady -> PlaybackPhase.Loading
            exo.playbackState == Player.STATE_IDLE -> _state.value.phase
            else -> PlaybackPhase.Paused
        }
        _state.update {
            it.copy(
                key = key,
                phase = phase,
                positionMs = if (phase == PlaybackPhase.Ended) exo.duration.coerceAtLeast(0) else exo.currentPosition,
                durationMs = exo.duration.takeIf { d -> d != C.TIME_UNSET && d > 0 },
                failure = null,
                videoAspect = decodedVideoAspect(exo.videoSize),
            )
        }
        if (exo.isPlaying) startTicking() else stopTicking()
    }

    /** The position moves on its own while playing; the row's time follows it a few times a second. */
    private fun startTicking() {
        if (ticking?.isActive == true) return
        ticking = scope.launch {
            while (isActive) {
                val exo = exoPlayer ?: break
                _state.update { it.copy(positionMs = exo.currentPosition) }
                delay(TICK_MS)
            }
        }
    }

    private fun stopTicking() {
        ticking?.cancel()
        ticking = null
    }

    private fun describe(error: PlaybackException): PlaybackFailure {
        val status = ((error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode)
        return when {
            fromWeb && isNotPublicAddress(error) -> PlaybackFailure.OwnNetwork
            status == 401 && !fromWeb -> PlaybackFailure.SignIn
            status != null -> PlaybackFailure.Stopped(fromWeb, status)
            error.errorCode in PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED..PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                PlaybackFailure.Unreachable(fromWeb)
            error.errorCode in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED -> PlaybackFailure.CantDecode
            else -> PlaybackFailure.CantPlay
        }
    }

    companion object {
        private const val TICK_MS = 250L

        // Holds the application's context only, which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: AndroidChatMediaPlayer? = null

        fun get(context: Context): AndroidChatMediaPlayer =
            instance ?: synchronized(this) {
                instance ?: AndroidChatMediaPlayer(context.applicationContext, ::appGatewayOkHttp).also { instance = it }
            }
    }
}
