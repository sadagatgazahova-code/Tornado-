package com.magflow.android.ui.screens

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.util.Rational
import android.util.TypedValue
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.magflow.android.model.CinemaPlaybackRequest
import com.magflow.android.model.CinemaPlaylistItem
import com.magflow.android.model.CinemaQualityVariant
import com.magflow.android.model.Formatters
import com.magflow.android.model.StreamSpeedTier
import com.magflow.android.model.TorrentSummary
import com.magflow.android.model.TrackerSearchResult
import com.magflow.android.ui.theme.CinemaPalette
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private val YouTubeRed = Color(0xFFFF0033)

private data class SelectableTrack(
    val group: Tracks.Group,
    val trackIndex: Int,
    val label: String,
    val isSelected: Boolean
)

private enum class SettingsPage {
    MAIN,
    QUALITY,
    SPEED,
    AUDIO,
    SUBTITLES,
    SLEEP_TIMER
}

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CinemaPlayerScreen(
    request: CinemaPlaybackRequest,
    liveTorrent: TorrentSummary? = null,
    isSwitchingQuality: Boolean = false,
    onLoadSavedPosition: (String) -> Long,
    onSavePosition: (String, Long) -> Unit,
    onSwitchQuality: (CinemaQualityVariant, Long) -> Unit = { _, _ -> },
    onPlayRelatedResult: (TrackerSearchResult) -> Unit = {},
    onReannounce: (String) -> Unit = {},
    onPrewarmFile: (String, Int) -> Unit = { _, _ -> },
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity

    var currentIndex by remember(request) {
        mutableIntStateOf(request.startIndex.coerceIn(0, (request.playlist.size - 1).coerceAtLeast(0)))
    }
    val currentItem: CinemaPlaylistItem = request.playlist.getOrElse(currentIndex) {
        CinemaPlaylistItem("empty", "Видео", "", "")
    }

    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(true) }
    var bufferingSeconds by remember { mutableIntStateOf(0) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var bufferedMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableLongStateOf(0L) }

    var controlsVisible by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    // True YouTube UX: opens in Portrait Watch Page (16:9 top player + quality/actions/Up-Next below),
    // with 1-tap Fullscreen Landscape expansion!
    var isLandscape by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var isHold2xActive by remember { mutableStateOf(false) }
    var isLoopEnabled by remember { mutableStateOf(false) }
    var resizeModeIndex by remember { mutableIntStateOf(0) } // 0=FIT, 1=ZOOM, 2=FILL, 3=FIXED_WIDTH, 4=FIXED_HEIGHT
    var showRemainingTime by remember { mutableStateOf(false) }
    var showStatsForNerds by remember { mutableStateOf(false) }
    var audioBoostPercent by remember { mutableIntStateOf(0) } // 0..100
    var subtitleFontScale by remember { mutableFloatStateOf(1.0f) } // 0.85, 1.0, 1.3
    var decoderMaxHeight by remember { mutableIntStateOf(0) } // 0=Auto, 2160, 1440, 1080, 720, 480, 360

    // Sleep timer: -1 = end of video, 0 = off, >0 = remaining seconds
    var sleepTimerMode by remember { mutableIntStateOf(0) } // 0=off, -1=end, >0=seconds remaining

    // Settings sheet state (unified YouTube gear menu)
    var settingsPage by remember { mutableStateOf<SettingsPage?>(null) }
    var showEpisodesSheet by remember { mutableStateOf(false) }

    // Double-tap cumulative YouTube seek feedback
    var seekHudAccumSeconds by remember { mutableIntStateOf(0) }
    var seekHudIsForward by remember { mutableStateOf(true) }
    var seekHudNonce by remember { mutableIntStateOf(0) }

    // Brightness / Volume swipe HUD
    var gestureHudLabel by remember { mutableStateOf<String?>(null) }
    var gestureHudFraction by remember { mutableFloatStateOf(0f) }
    var gestureHudIsBrightness by remember { mutableStateOf(true) }

    // Live track & video telemetry
    var audioTracks by remember { mutableStateOf<List<SelectableTrack>>(emptyList()) }
    var subtitleTracks by remember { mutableStateOf<List<SelectableTrack>>(emptyList()) }
    var subtitlesDisabled by remember { mutableStateOf(false) }
    var videoWidth by remember { mutableIntStateOf(0) }
    var videoHeight by remember { mutableIntStateOf(0) }
    var videoFps by remember { mutableFloatStateOf(0f) }
    var videoCodecLabel by remember { mutableStateOf("—") }
    var audioCodecLabel by remember { mutableStateOf("—") }

    val trackSelector = remember {
        DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setPreferredAudioLanguages("ru", "rus", "en")
                    .setPreferredTextLanguages("ru", "rus", "en")
                    .setExceedVideoConstraintsIfNecessary(true)
                    .setExceedRendererCapabilitiesIfNecessary(true)
            )
        }
    }

    // Fast-start Media3 ExoPlayer tuned for BitTorrent HTTP/206 Range streaming + Jellyfin FFmpeg AC3/DTS/EAC3 audio
    val player = remember {
        val okHttp = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
        val httpFactory = OkHttpDataSource.Factory(okHttp)
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)

        // Enable constant-bitrate seeking so AVI / TS / M2TS / FLV / MPG seek smoothly without scanning whole file
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)

        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(6))

        // Prefer extension/software fallbacks when hardware decoder rejects high-profile MKV/HEVC/AC3/EAC3
        val renderersFactory = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)

        // Fast-start load control: start playback after 600ms of frames instead of stalling for 15-60s!
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 6_000,
                /* maxBufferMs = */ 30_000,
                /* bufferForPlaybackMs = */ 600,
                /* bufferForPlaybackAfterRebufferMs = */ 1_500
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .build()
    }

    // Android LoudnessEnhancer for YouTube/Cinema Audio Boost (+0..+100%)
    var loudnessEnhancer by remember { mutableStateOf<LoudnessEnhancer?>(null) }
    LaunchedEffect(audioBoostPercent, isPlaying) {
        val sessionId = player.audioSessionId
        if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) {
            runCatching {
                if (loudnessEnhancer == null && audioBoostPercent > 0) {
                    loudnessEnhancer = LoudnessEnhancer(sessionId)
                }
                loudnessEnhancer?.apply {
                    setTargetGain(audioBoostPercent * 10) // 0..1000 mB (+10 dB)
                    enabled = audioBoostPercent > 0
                }
            }
        }
    }

    // Keep screen awake while watching & clean up cleanly on exit
    DisposableEffect(activity) {
        val window = activity?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        onDispose {
            onSavePosition(currentItem.id, player.currentPosition)
            runCatching { loudnessEnhancer?.release() }
            player.release()
            if (window != null) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                insetsController.show(WindowInsetsCompat.Type.systemBars())
                val lp = window.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
            }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Dynamically switch between YouTube Portrait Watch Mode (visible system bars) and Fullscreen Landscape
    LaunchedEffect(isLandscape) {
        val window = activity?.window
        if (window != null) {
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            if (isLandscape) {
                insetsController.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        activity?.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    LaunchedEffect(isLoopEnabled) {
        player.repeatMode = if (isLoopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    // Load media item whenever currentItem changes
    LaunchedEffect(currentItem.streamUrl) {
        errorMessage = null
        isBuffering = true
        bufferingSeconds = 0
        val seekTarget = if (request.initialSeekMs > 3_000L) {
            request.initialSeekMs
        } else {
            onLoadSavedPosition(currentItem.id)
        }
        player.stop()
        player.setMediaItem(MediaItem.fromUri(Uri.parse(currentItem.streamUrl)))
        player.prepare()
        if (seekTarget > 3_000L) {
            player.seekTo(seekTarget)
        }
        player.playbackParameters = PlaybackParameters(if (isHold2xActive) 2.0f else playbackSpeed)
        player.playWhenReady = true
    }

    // Attach ExoPlayer listener
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width
                    videoHeight = videoSize.height
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (!isBuffering) bufferingSeconds = 0
                if (playbackState == Player.STATE_READY) {
                    errorMessage = null
                    durationMs = player.duration.coerceAtLeast(0L)
                    player.videoFormat?.let { vf ->
                        if (vf.width > 0) videoWidth = vf.width
                        if (vf.height > 0) videoHeight = vf.height
                        if (vf.frameRate > 0f) videoFps = vf.frameRate
                        videoCodecLabel = (vf.sampleMimeType ?: vf.codecs ?: "video").substringAfter('/').uppercase()
                    }
                    player.audioFormat?.let { af ->
                        val ch = if (af.channelCount > 0) " ${af.channelCount}ch" else ""
                        audioCodecLabel = (af.sampleMimeType ?: af.codecs ?: "audio").substringAfter('/').uppercase() + ch
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    onSavePosition(currentItem.id, 0L)
                    if (sleepTimerMode == -1) {
                        sleepTimerMode = 0
                        player.pause()
                    } else if (currentIndex + 1 < request.playlist.size) {
                        currentIndex++
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                val audios = mutableListOf<SelectableTrack>()
                val subs = mutableListOf<SelectableTrack>()
                for (group in tracks.groups) {
                    if (group.type == C.TRACK_TYPE_AUDIO) {
                        for (i in 0 until group.length) {
                            if (!group.isTrackSupported(i)) continue
                            val fmt = group.getTrackFormat(i)
                            val lang = fmt.language?.let { Locale(it).displayLanguage }?.takeIf { it.isNotBlank() }
                            val label = buildString {
                                append(fmt.label ?: lang ?: "Дорожка ${audios.size + 1}")
                                if (fmt.channelCount > 0) append(" • ${fmt.channelCount}ch")
                                val mime = fmt.sampleMimeType?.substringAfter('/')?.uppercase()
                                if (!mime.isNullOrBlank()) append(" ($mime)")
                            }
                            audios.add(SelectableTrack(group, i, label, group.isTrackSelected(i)))
                        }
                    } else if (group.type == C.TRACK_TYPE_TEXT) {
                        for (i in 0 until group.length) {
                            if (!group.isTrackSupported(i)) continue
                            val fmt = group.getTrackFormat(i)
                            val lang = fmt.language?.let { Locale(it).displayLanguage }?.takeIf { it.isNotBlank() }
                            val label = fmt.label ?: lang ?: "Субтитры ${subs.size + 1}"
                            subs.add(SelectableTrack(group, i, label, group.isTrackSelected(i)))
                        }
                    }
                }
                audioTracks = audios
                subtitleTracks = subs
                subtitlesDisabled = subs.none { it.isSelected }
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                errorMessage = "Не удалось декодировать поток (${error.errorCodeName}). Попробуйте другое качество (1080p/720p) или VLC / MX."
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    // Periodic progress, buffering timer, auto-reannounce, next-episode prewarm & resume loop
    LaunchedEffect(player, currentItem.id) {
        var tick = 0
        var prewarmedNext = false
        var autoReannouncedThisStall = false
        while (true) {
            if (!isScrubbing) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
            }
            bufferedMs = player.bufferedPosition.coerceAtLeast(0L)
            val d = player.duration
            if (d > 0) durationMs = d

            tick++
            if (tick % 2 == 0) {
                if (isBuffering) {
                    bufferingSeconds++
                    // Auto-nudge swarm silently if stalled >= 4s with low peer count
                    if (bufferingSeconds == 4 && !autoReannouncedThisStall) {
                        val tid = currentItem.torrentId
                        val peers = liveTorrent?.activePeers ?: 0
                        if (tid != null && peers < 3) {
                            autoReannouncedThisStall = true
                            onReannounce(tid)
                        }
                    }
                } else {
                    bufferingSeconds = 0
                    autoReannouncedThisStall = false
                }
                if (sleepTimerMode > 0 && isPlaying) {
                    sleepTimerMode--
                    if (sleepTimerMode == 0) {
                        player.pause()
                    }
                }
                // Pre-warm next episode in RAM when >85% through current episode for zero-wait binge watching
                if (!prewarmedNext && durationMs > 30_000L && positionMs > (durationMs * 85L) / 100L) {
                    val nextItem = request.playlist.getOrNull(currentIndex + 1)
                    if (nextItem?.torrentId != null && nextItem.fileIndex != null) {
                        prewarmedNext = true
                        onPrewarmFile(nextItem.torrentId, nextItem.fileIndex)
                    }
                }
            }
            if (tick % 10 == 0 && positionMs > 3_000L) {
                onSavePosition(currentItem.id, positionMs)
            }
            delay(500)
        }
    }

    // Auto-hide HUD after 3.5s while playing
    LaunchedEffect(controlsVisible, isPlaying, isScrubbing, settingsPage, showEpisodesSheet) {
        if (controlsVisible && isPlaying && !isScrubbing && settingsPage == null && !showEpisodesSheet) {
            delay(3500)
            controlsVisible = false
        }
    }

    // Auto-clear cumulative double-tap seek overlay
    LaunchedEffect(seekHudNonce) {
        if (seekHudAccumSeconds != 0) {
            delay(900)
            seekHudAccumSeconds = 0
        }
    }

    BackHandler {
        when {
            settingsPage != null -> settingsPage = null
            showEpisodesSheet -> showEpisodesSheet = false
            isLocked -> controlsVisible = true
            isLandscape -> isLandscape = false
            else -> onClose()
        }
    }

    val resizeMode = when (resizeModeIndex) {
        1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        3 -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
        4 -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT
        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    }
    val resizeLabel = when (resizeModeIndex) {
        1 -> "Зум"
        2 -> "Растянуть"
        3 -> "По ширине"
        4 -> "По высоте"
        else -> "Вписать"
    }

    val activeVariant = request.qualityVariants.firstOrNull { it.id == request.activeQualityId }
    val activeQualityBadge = remember(activeVariant, videoHeight, decoderMaxHeight) {
        when {
            decoderMaxHeight > 0 -> "${decoderMaxHeight}p"
            videoHeight >= 2100 -> "4K"
            videoHeight >= 1400 -> "1440p"
            videoHeight >= 1000 -> "1080p"
            videoHeight >= 700 -> "720p"
            videoHeight >= 450 -> "480p"
            activeVariant != null -> activeVariant.qualityLabel.substringBefore(' ')
            else -> "Авто"
        }
    }

    // Suggest a lighter/faster variant if current stream buffers > 5 seconds
    val fasterVariant = remember(request.qualityVariants, request.activeQualityId) {
        val currentSize = activeVariant?.sizeBytes ?: currentItem.sizeBytes
        request.qualityVariants
            .filter { it.id != request.activeQualityId }
            .filter { it.sizeBytes > 0L && (currentSize == 0L || it.sizeBytes < currentSize * 3 / 4) }
            .maxByOrNull { it.seeders }
            ?: request.qualityVariants.firstOrNull { it.id != request.activeQualityId && it.resolutionHeight in 480..1080 }
    }

    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }

    fun applyDecoderResolutionCap(maxHeight: Int) {
        decoderMaxHeight = maxHeight
        val params = trackSelector.buildUponParameters()
        if (maxHeight <= 0) {
            params.clearVideoSizeConstraints()
        } else {
            params.setMaxVideoSize(Int.MAX_VALUE, maxHeight)
        }
        trackSelector.setParameters(params)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (isLandscape) Color.Black else CinemaPalette.Background)
    ) {
        // Video Player Container: Fullscreen in Landscape, sticky 16:9 YouTube Player in Portrait
        Box(
            modifier = if (isLandscape) {
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            } else {
                Modifier
                    .fillMaxWidth()
                    .background(Color.Black)
                    .statusBarsPadding()
                    .aspectRatio(16f / 9f)
            }
        ) {
        // Video Surface (Media3 PlayerView)
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                    keepScreenOn = true
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
            },
            update = { view ->
                view.resizeMode = resizeMode
                view.subtitleView?.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, 17f * subtitleFontScale)
            },
            modifier = Modifier.fillMaxSize()
        )

        // Interactive YouTube Gesture Layer:
        // - Single tap: toggle HUD
        // - Double tap left/right: cumulative ±10s seek (+10 -> +20 -> +30s!)
        // - Long-press & hold anywhere: instant 2x playback speed until released!
        // - Vertical drag left/right: brightness & volume
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(isLocked, playbackSpeed) {
                    detectTapGestures(
                        onTap = {
                            controlsVisible = !controlsVisible
                        },
                        onDoubleTap = { offset ->
                            if (!isLocked) {
                                val isRight = offset.x > size.width / 2f
                                val delta = if (isRight) 10_000L else -10_000L
                                val target = (player.currentPosition + delta)
                                    .coerceIn(0L, durationMs.coerceAtLeast(player.currentPosition + 10_000L))
                                player.seekTo(target)
                                positionMs = target
                                if (seekHudAccumSeconds != 0 && seekHudIsForward == isRight) {
                                    seekHudAccumSeconds += 10
                                } else {
                                    seekHudIsForward = isRight
                                    seekHudAccumSeconds = 10
                                }
                                seekHudNonce++
                            }
                        },
                        onPress = {
                            if (!isLocked) {
                                var held2x = false
                                coroutineScope {
                                    // Only activate hold-for-2x if finger stays down > 360ms
                                    val timer = launch {
                                        delay(360)
                                        held2x = true
                                        isHold2xActive = true
                                        player.playbackParameters = PlaybackParameters(2.0f)
                                    }
                                    tryAwaitRelease()
                                    timer.cancel()
                                }
                                if (held2x) {
                                    isHold2xActive = false
                                    player.playbackParameters = PlaybackParameters(playbackSpeed)
                                }
                            }
                        }
                    )
                }
                .pointerInput(isLocked) {
                    var startBrightness = 0.5f
                    var startVolume = 0.5f
                    var dragAccum = 0f
                    var isLeftHalf = true
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            if (!isLocked) {
                                isLeftHalf = offset.x < size.width / 2f
                                dragAccum = 0f
                                val winBright = activity?.window?.attributes?.screenBrightness ?: -1f
                                startBrightness = if (winBright in 0f..1f) winBright else 0.5f
                                startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume.toFloat()
                            }
                        },
                        onVerticalDrag = { _, dragAmount ->
                            if (!isLocked && !isHold2xActive) {
                                dragAccum -= dragAmount / (size.height.toFloat().coerceAtLeast(300f) * 0.65f)
                                if (isLeftHalf) {
                                    val next = (startBrightness + dragAccum).coerceIn(0.05f, 1.0f)
                                    activity?.window?.let { w ->
                                        val lp = w.attributes
                                        lp.screenBrightness = next
                                        w.attributes = lp
                                    }
                                    gestureHudIsBrightness = true
                                    gestureHudFraction = next
                                    gestureHudLabel = "${(next * 100).toInt()}%"
                                } else {
                                    val next = (startVolume + dragAccum).coerceIn(0f, 1f)
                                    val targetVol = (next * maxVolume).toInt()
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                                    gestureHudIsBrightness = false
                                    gestureHudFraction = next
                                    gestureHudLabel = "${(next * 100).toInt()}%"
                                }
                            }
                        },
                        onDragEnd = { gestureHudLabel = null },
                        onDragCancel = { gestureHudLabel = null }
                    )
                }
        )

        // YouTube Signature "2x »" Hold Pill
        androidx.compose.animation.AnimatedVisibility(
            visible = isHold2xActive,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 18.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color.Black.copy(alpha = 0.78f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text("2x", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Icon(Icons.Rounded.FastForward, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
        }

        // YouTube-style Side-Aligned Cumulative Double-Tap Seek Overlay
        androidx.compose.animation.AnimatedVisibility(
            visible = seekHudAccumSeconds > 0,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(if (seekHudIsForward) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 36.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = Color.Black.copy(alpha = 0.72f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        if (seekHudIsForward) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = if (seekHudIsForward) "+${seekHudAccumSeconds} сек" else "-${seekHudAccumSeconds} сек",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Brightness / Volume Swipe Pill
        androidx.compose.animation.AnimatedVisibility(
            visible = gestureHudLabel != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 64.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color.Black.copy(alpha = 0.78f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        if (gestureHudIsBrightness) Icons.Rounded.Brightness6 else Icons.Rounded.VolumeUp,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                    Box(
                        modifier = Modifier
                            .width(100.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White.copy(alpha = 0.25f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(gestureHudFraction)
                                .background(YouTubeRed)
                        )
                    }
                    Text(
                        gestureHudLabel.orEmpty(),
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        // Stats for Nerds (YouTube classic diagnostic overlay)
        if (showStatsForNerds) {
            val bufferAheadSec = ((bufferedMs - positionMs).coerceAtLeast(0L) / 1000.0)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color.Black.copy(alpha = 0.76f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 16.dp, top = 66.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text("Stats for Nerds", color = YouTubeRed, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Видео: ${if (videoWidth > 0) "${videoWidth}x${videoHeight}" else "—"} ${if (videoFps > 0f) "@ %.1ffps".format(videoFps) else ""} • $videoCodecLabel",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        "Аудио: $audioCodecLabel${if (audioBoostPercent > 0) " • Boost +${audioBoostPercent}%" else ""}",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        "Буфер вперёд: %.1f сек • Скорость: ${playbackSpeed}x".format(bufferAheadSec),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (liveTorrent != null) {
                        Text(
                            "Релей: ${Formatters.speed(liveTorrent.downloadBps)} • Пиры: ${liveTorrent.activePeers}/${liveTorrent.knownPeers} • RAM: ${Formatters.bytes(liveTorrent.ramCacheUsedBytes)}",
                            color = Color(0xFF4ADE80),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }

        // Smart Live Buffering Overlay (shows swarm speed, peers & instant fast-switch if slow!)
        if ((isBuffering || isSwitchingQuality) && errorMessage == null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.65f),
                    modifier = Modifier.size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            color = YouTubeRed,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }

                // Live swarm telemetry pill
                val telemetryText = when {
                    isSwitchingQuality -> "Переключаем качество..."
                    liveTorrent != null -> {
                        val spd = Formatters.speed(liveTorrent.downloadBps)
                        val bufSec = ((bufferedMs - positionMs).coerceAtLeast(0L) / 1000.0)
                        "Пиры: ${liveTorrent.activePeers}/${liveTorrent.knownPeers} • $spd • Буфер %.1fс".format(bufSec)
                    }
                    else -> "Буферизация потока..."
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Black.copy(alpha = 0.72f)
                ) {
                    Text(
                        text = telemetryText,
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                // If buffering takes > 5 seconds, offer instant 1-tap swarm boost or lighter quality!
                if (bufferingSeconds >= 5 && !isSwitchingQuality) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (currentItem.torrentId != null) {
                            Surface(
                                onClick = {
                                    onReannounce(currentItem.torrentId)
                                    bufferingSeconds = 0
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = Color.White.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(Icons.Rounded.Refresh, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                    Text("Обновить пиры", color = Color.White, fontSize = 12.sp, maxLines = 1, softWrap = false)
                                }
                            }
                        }

                        if (fasterVariant != null) {
                            Surface(
                                onClick = { onSwitchQuality(fasterVariant, positionMs) },
                                shape = RoundedCornerShape(10.dp),
                                color = CinemaPalette.AccentBlue
                            ) {
                                Text(
                                    text = "Быстрее: ${fasterVariant.qualityLabel} (${fasterVariant.sizeFormatted})",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Error Card with Quality Switch & VLC/MX fallback
        if (errorMessage != null) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xEE141820),
                border = BorderStroke(1.dp, CinemaPalette.Border),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        errorMessage.orEmpty(),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            errorMessage = null
                            isBuffering = true
                            player.prepare()
                            player.playWhenReady = true
                        }) {
                            Text("Повторить", color = CinemaPalette.AccentBlue, maxLines = 1, softWrap = false)
                        }
                        if (fasterVariant != null) {
                            TextButton(onClick = {
                                errorMessage = null
                                onSwitchQuality(fasterVariant, positionMs)
                            }) {
                                Text("Включить ${fasterVariant.qualityLabel}", color = CinemaPalette.AccentAmber, maxLines = 1, softWrap = false)
                            }
                        }
                        TextButton(onClick = { openInExternalPlayer(context, currentItem.streamUrl) }) {
                            Text("VLC / MX", color = CinemaPalette.AccentEmerald, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        // Main YouTube-Style HUD Overlay
        androidx.compose.animation.AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            if (isLocked) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .padding(20.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = Color.Black.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .clickable { isLocked = false }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.Lock, contentDescription = "Разблокировать", tint = Color.White, modifier = Modifier.size(18.dp))
                            Text("Экран заблокирован • Нажми", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Top Gradient & YouTube Header Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.84f), Color.Transparent)
                                )
                            )
                            .then(if (isLandscape) Modifier.statusBarsPadding() else Modifier)
                            .padding(horizontal = if (isLandscape) 10.dp else 4.dp, vertical = if (isLandscape) 8.dp else 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { if (isLandscape) isLandscape = false else onClose() }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Назад", tint = Color.White)
                        }

                        Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                            Text(
                                text = currentItem.title,
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val sub = buildString {
                                if (currentItem.subtitle.isNotBlank()) append(currentItem.subtitle)
                                if (liveTorrent != null && liveTorrent.downloadBps > 0) {
                                    if (isNotEmpty()) append(" • ")
                                    append(Formatters.speed(liveTorrent.downloadBps))
                                } else if (currentItem.sizeBytes > 0L) {
                                    if (isNotEmpty()) append(" • ")
                                    append(Formatters.bytes(currentItem.sizeBytes))
                                }
                                if (request.playlist.size > 1) {
                                    if (isNotEmpty()) append(" • ")
                                    append("${currentIndex + 1}/${request.playlist.size}")
                                }
                            }
                            if (sub.isNotBlank()) {
                                Text(
                                    text = sub,
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // Sleep timer active badge
                        if (sleepTimerMode != 0) {
                            Surface(
                                onClick = { settingsPage = SettingsPage.SLEEP_TIMER },
                                shape = RoundedCornerShape(8.dp),
                                color = CinemaPalette.AccentAmber.copy(alpha = 0.25f),
                                modifier = Modifier.padding(end = 4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Icon(Icons.Rounded.Bedtime, null, tint = CinemaPalette.AccentAmber, modifier = Modifier.size(13.dp))
                                    Text(
                                        text = if (sleepTimerMode == -1) "Конец" else "${(sleepTimerMode + 59) / 60}м",
                                        color = CinemaPalette.AccentAmber,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }

                        // Quality quick pill (opens YouTube Quality picker directly)
                        Surface(
                            onClick = { settingsPage = SettingsPage.QUALITY },
                            shape = RoundedCornerShape(8.dp),
                            color = Color.White.copy(alpha = 0.16f),
                            modifier = Modifier.padding(end = 2.dp)
                        ) {
                            Text(
                                text = activeQualityBadge,
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }

                        // CC Subtitles Quick Toggle
                        IconButton(onClick = { settingsPage = SettingsPage.SUBTITLES }) {
                            Icon(
                                Icons.Rounded.ClosedCaption,
                                contentDescription = "Субтитры",
                                tint = if (!subtitlesDisabled && subtitleTracks.isNotEmpty()) YouTubeRed else Color.White
                            )
                        }

                        if (request.playlist.size > 1) {
                            IconButton(onClick = { showEpisodesSheet = true }) {
                                Icon(Icons.Rounded.List, contentDescription = "Серии", tint = Color.White)
                            }
                        }

                        // Picture-in-Picture (PiP)
                        IconButton(onClick = {
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                runCatching {
                                    val params = PictureInPictureParams.Builder()
                                        .setAspectRatio(Rational(16, 9))
                                        .build()
                                    activity?.enterPictureInPictureMode(params)
                                }
                            }
                        }) {
                            Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = "Картинка в картинке", tint = Color.White)
                        }

                        // YouTube Gear Settings Button
                        IconButton(onClick = { settingsPage = SettingsPage.MAIN }) {
                            Icon(Icons.Rounded.Settings, contentDescription = "Настройки плеера", tint = Color.White)
                        }
                    }

                    // Center YouTube Transport Controls
                    if (!isBuffering && !isSwitchingQuality && errorMessage == null) {
                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalArrangement = Arrangement.spacedBy(26.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (request.playlist.size > 1) {
                                Surface(
                                    shape = CircleShape,
                                    color = Color.Black.copy(alpha = 0.45f),
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    IconButton(
                                        onClick = { if (currentIndex > 0) currentIndex-- },
                                        enabled = currentIndex > 0
                                    ) {
                                        Icon(
                                            Icons.Rounded.SkipPrevious,
                                            contentDescription = "Предыдущая",
                                            tint = if (currentIndex > 0) Color.White else Color.White.copy(alpha = 0.3f),
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                }
                            }

                            Surface(
                                shape = CircleShape,
                                color = Color.Black.copy(alpha = 0.52f),
                                modifier = Modifier.size(54.dp)
                            ) {
                                IconButton(onClick = {
                                    val target = (player.currentPosition - 10_000L).coerceAtLeast(0L)
                                    player.seekTo(target)
                                    positionMs = target
                                }) {
                                    Icon(Icons.Rounded.Replay10, contentDescription = "-10с", tint = Color.White, modifier = Modifier.size(30.dp))
                                }
                            }

                            Surface(
                                shape = CircleShape,
                                color = Color.Black.copy(alpha = 0.65f),
                                border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.25f)),
                                modifier = Modifier.size(68.dp)
                            ) {
                                IconButton(onClick = {
                                    if (player.isPlaying) player.pause() else player.play()
                                }) {
                                    Icon(
                                        if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (isPlaying) "Пауза" else "Воспроизвести",
                                        tint = Color.White,
                                        modifier = Modifier.size(40.dp)
                                    )
                                }
                            }

                            Surface(
                                shape = CircleShape,
                                color = Color.Black.copy(alpha = 0.52f),
                                modifier = Modifier.size(54.dp)
                            ) {
                                IconButton(onClick = {
                                    val target = (player.currentPosition + 10_000L).coerceAtMost(durationMs.coerceAtLeast(1L))
                                    player.seekTo(target)
                                    positionMs = target
                                }) {
                                    Icon(Icons.Rounded.Forward10, contentDescription = "+10с", tint = Color.White, modifier = Modifier.size(30.dp))
                                }
                            }

                            if (request.playlist.size > 1) {
                                Surface(
                                    shape = CircleShape,
                                    color = Color.Black.copy(alpha = 0.45f),
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    IconButton(
                                        onClick = { if (currentIndex + 1 < request.playlist.size) currentIndex++ },
                                        enabled = currentIndex + 1 < request.playlist.size
                                    ) {
                                        Icon(
                                            Icons.Rounded.SkipNext,
                                            contentDescription = "Следующая",
                                            tint = if (currentIndex + 1 < request.playlist.size) Color.White else Color.White.copy(alpha = 0.3f),
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Bottom Gradient, YouTube Red Scrubber & Controls Bar
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.90f))
                                )
                            )
                            .then(if (isLandscape) Modifier.navigationBarsPadding() else Modifier)
                            .padding(horizontal = if (isLandscape) 16.dp else 10.dp, vertical = if (isLandscape) 8.dp else 2.dp)
                    ) {
                        val effectiveDuration = durationMs.coerceAtLeast(1L)
                        val displayPos = if (isScrubbing) scrubPositionMs else positionMs

                        // Floating scrub preview bubble (YouTube style)
                        if (isScrubbing) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color.Black.copy(alpha = 0.85f),
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))
                                ) {
                                    Text(
                                        text = "${formatClock(scrubPositionMs)} / ${formatClock(durationMs)}",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }

                        // Time row + YouTube Red Scrubber
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = formatClock(displayPos),
                                color = Color.White,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            )

                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                val bufFrac = (bufferedMs.toFloat() / effectiveDuration.toFloat()).coerceIn(0f, 1f)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp)
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(Color.White.copy(alpha = 0.24f))
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .fillMaxWidth(bufFrac)
                                            .background(Color.White.copy(alpha = 0.52f))
                                    )
                                }

                                Slider(
                                    value = (displayPos.toFloat() / effectiveDuration.toFloat()).coerceIn(0f, 1f),
                                    onValueChange = { frac ->
                                        isScrubbing = true
                                        scrubPositionMs = (frac * effectiveDuration).toLong()
                                    },
                                    onValueChangeFinished = {
                                        player.seekTo(scrubPositionMs)
                                        positionMs = scrubPositionMs
                                        isScrubbing = false
                                    },
                                    colors = SliderDefaults.colors(
                                        thumbColor = YouTubeRed,
                                        activeTrackColor = YouTubeRed,
                                        inactiveTrackColor = Color.Transparent
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Text(
                                text = if (showRemainingTime && durationMs > 0) {
                                    "-${formatClock((durationMs - displayPos).coerceAtLeast(0L))}"
                                } else {
                                    formatClock(durationMs)
                                },
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable { showRemainingTime = !showRemainingTime }
                            )

                            if (!isLandscape) {
                                IconButton(
                                    onClick = { isLandscape = true },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Fullscreen,
                                        contentDescription = "Во весь экран",
                                        tint = Color.White,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }

                        // Full utility row in Landscape Fullscreen
                        if (isLandscape) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    IconButton(onClick = { isLocked = true }) {
                                        Icon(Icons.Rounded.LockOpen, contentDescription = "Блокировка", tint = Color.White.copy(alpha = 0.88f))
                                    }
                                    IconButton(onClick = { isLoopEnabled = !isLoopEnabled }) {
                                        Icon(
                                            Icons.Rounded.Repeat,
                                            contentDescription = "Повтор",
                                            tint = if (isLoopEnabled) YouTubeRed else Color.White.copy(alpha = 0.85f)
                                        )
                                    }
                                    Surface(
                                        onClick = { settingsPage = SettingsPage.SPEED },
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color.White.copy(alpha = 0.14f)
                                    ) {
                                        Text(
                                            text = "${playbackSpeed}x",
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                        )
                                    }
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Surface(
                                        onClick = { resizeModeIndex = (resizeModeIndex + 1) % 5 },
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color.White.copy(alpha = 0.14f)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(Icons.Rounded.AspectRatio, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                            Text(resizeLabel, color = Color.White, fontSize = 11.sp, maxLines = 1, softWrap = false)
                                        }
                                    }

                                    IconButton(onClick = { openInExternalPlayer(context, currentItem.streamUrl) }) {
                                        Icon(Icons.Rounded.OpenInNew, contentDescription = "VLC / MX", tint = Color.White)
                                    }

                                    IconButton(onClick = { isLandscape = false }) {
                                        Icon(Icons.Rounded.FullscreenExit, contentDescription = "Свернуть", tint = Color.White)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }

        // TRUE YOUTUBE WATCH PAGE BELOW THE 16:9 PLAYER (Portrait Mode)
        if (!isLandscape) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(CinemaPalette.Background)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Movie Title + Live Swarm Telemetry Row
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            text = currentItem.subtitle.ifBlank { currentItem.title },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = CinemaPalette.TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        val metaLine = buildString {
                            append(activeQualityBadge)
                            if (currentItem.sizeBytes > 0L) {
                                append(" • ")
                                append(Formatters.bytes(currentItem.sizeBytes))
                            }
                            if (liveTorrent != null) {
                                append(" • ")
                                append(Formatters.speed(liveTorrent.downloadBps))
                                append(" • ")
                                append("${liveTorrent.activePeers} пир.")
                            }
                            val bufSec = ((bufferedMs - positionMs).coerceAtLeast(0L) / 1000L)
                            if (bufSec > 0) {
                                append(" • буфер ${bufSec}с")
                            }
                        }
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.labelMedium,
                            color = CinemaPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // 2. Smart Fast-Switch Banner if stream is heavy or slow
                if (fasterVariant != null && (bufferingSeconds >= 4 || currentItem.sizeBytes > 8_000_000_000L)) {
                    item {
                        Surface(
                            onClick = { onSwitchQuality(fasterVariant, positionMs) },
                            shape = RoundedCornerShape(12.dp),
                            color = CinemaPalette.AccentEmerald.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, CinemaPalette.AccentEmerald.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Bolt,
                                    contentDescription = null,
                                    tint = CinemaPalette.AccentEmerald,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Переключить на быстрый поток",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = CinemaPalette.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${fasterVariant.qualityLabel} • ${fasterVariant.sizeFormatted} • ↑${fasterVariant.seeders} сид.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CinemaPalette.AccentEmerald,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "Включить",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = CinemaPalette.AccentEmerald,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                // 3. Horizontal YouTube Action Chips Row
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        YouTubeActionChip(
                            icon = Icons.Rounded.HighQuality,
                            label = activeQualityBadge,
                            highlight = true,
                            onClick = { settingsPage = SettingsPage.QUALITY }
                        )
                        YouTubeActionChip(
                            icon = Icons.Rounded.Fullscreen,
                            label = "Весь экран",
                            onClick = { isLandscape = true }
                        )
                        YouTubeActionChip(
                            icon = Icons.Rounded.Speed,
                            label = if (playbackSpeed == 1.0f) "1.0x" else "${playbackSpeed}x",
                            onClick = { settingsPage = SettingsPage.SPEED }
                        )
                        YouTubeActionChip(
                            icon = Icons.Rounded.Audiotrack,
                            label = "Аудио",
                            onClick = { settingsPage = SettingsPage.AUDIO }
                        )
                        YouTubeActionChip(
                            icon = Icons.Rounded.Subtitles,
                            label = "Субтитры",
                            onClick = { settingsPage = SettingsPage.SUBTITLES }
                        )
                        if (currentItem.torrentId != null) {
                            YouTubeActionChip(
                                icon = Icons.Rounded.Refresh,
                                label = "Пиры",
                                onClick = { onReannounce(currentItem.torrentId) }
                            )
                        }
                        YouTubeActionChip(
                            icon = Icons.Rounded.OpenInNew,
                            label = "VLC / MX",
                            onClick = { openInExternalPlayer(context, currentItem.streamUrl) }
                        )
                    }
                }

                // 4. Instant 1-Tap Quality Selector Strip (YouTube style)
                if (request.qualityVariants.size > 1) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Качество потока (1 нажатие)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = CinemaPalette.TextSecondary
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                request.qualityVariants.forEach { variant ->
                                    val isCurrent = variant.id == request.activeQualityId
                                    Surface(
                                        onClick = { if (!isCurrent) onSwitchQuality(variant, positionMs) },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isCurrent) YouTubeRed.copy(alpha = 0.16f) else CinemaPalette.Surface,
                                        border = BorderStroke(
                                            1.dp,
                                            if (isCurrent) YouTubeRed else CinemaPalette.Border
                                        )
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = variant.qualityLabel,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isCurrent) Color.White else CinemaPalette.TextPrimary,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                            Text(
                                                text = "${variant.sizeFormatted} • ↑${variant.seeders}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isCurrent) YouTubeRed else CinemaPalette.AccentEmerald,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. Episodes Strip (if multi-episode series)
                if (request.playlist.size > 1) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Серии и файлы (${request.playlist.size})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = CinemaPalette.TextSecondary
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                request.playlist.forEachIndexed { idx, ep ->
                                    val active = idx == currentIndex
                                    Surface(
                                        onClick = { currentIndex = idx },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (active) CinemaPalette.AccentBlue.copy(alpha = 0.2f) else CinemaPalette.Surface,
                                        border = BorderStroke(
                                            1.dp,
                                            if (active) CinemaPalette.AccentBlue else CinemaPalette.Border
                                        )
                                    ) {
                                        Text(
                                            text = "${idx + 1}. ${ep.title.take(26)}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                            color = if (active) Color.White else CinemaPalette.TextPrimary,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 6. YouTube "Up Next / Related Releases" Feed
                if (request.relatedResults.isNotEmpty()) {
                    item {
                        HorizontalDivider(color = CinemaPalette.Border.copy(alpha = 0.6f))
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Далее и другие раздачи",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = CinemaPalette.TextPrimary
                        )
                    }

                    items(request.relatedResults, key = { it.id }) { related ->
                        YouTubeRelatedItemRow(
                            item = related,
                            onClick = { onPlayRelatedResult(related) }
                        )
                    }
                }
            }
        }
    }

    // Unified YouTube-Style Settings Modal Sheet
    if (settingsPage != null) {
        ModalBottomSheet(
            onDismissRequest = { settingsPage = null },
            containerColor = CinemaPalette.Surface,
            contentColor = CinemaPalette.TextPrimary
        ) {
            when (settingsPage) {
                SettingsPage.MAIN -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            "Настройки видео",
                            style = MaterialTheme.typography.titleMedium,
                            color = CinemaPalette.TextPrimary,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )

                        SettingsMenuRow(
                            icon = Icons.Rounded.HighQuality,
                            title = "Качество",
                            value = if (request.qualityVariants.size > 1) "$activeQualityBadge (${request.qualityVariants.size} вар.)" else activeQualityBadge,
                            onClick = { settingsPage = SettingsPage.QUALITY }
                        )
                        SettingsMenuRow(
                            icon = Icons.Rounded.Speed,
                            title = "Скорость воспроизведения",
                            value = if (playbackSpeed == 1.0f) "Обычная" else "${playbackSpeed}x",
                            onClick = { settingsPage = SettingsPage.SPEED }
                        )
                        SettingsMenuRow(
                            icon = Icons.Rounded.Audiotrack,
                            title = "Аудиодорожка и усиление",
                            value = buildString {
                                append(audioTracks.firstOrNull { it.isSelected }?.label ?: "Стандарт")
                                if (audioBoostPercent > 0) append(" (+${audioBoostPercent}%)")
                            },
                            onClick = { settingsPage = SettingsPage.AUDIO }
                        )
                        SettingsMenuRow(
                            icon = Icons.Rounded.Subtitles,
                            title = "Субтитры",
                            value = if (subtitlesDisabled) "Выкл" else (subtitleTracks.firstOrNull { it.isSelected }?.label ?: "Выкл"),
                            onClick = { settingsPage = SettingsPage.SUBTITLES }
                        )
                        SettingsMenuRow(
                            icon = Icons.Rounded.Bedtime,
                            title = "Таймер сна",
                            value = when {
                                sleepTimerMode == -1 -> "Конец видео"
                                sleepTimerMode > 0 -> "${(sleepTimerMode + 59) / 60} мин"
                                else -> "Выкл"
                            },
                            onClick = { settingsPage = SettingsPage.SLEEP_TIMER }
                        )

                        HorizontalDivider(color = CinemaPalette.Border, modifier = Modifier.padding(vertical = 6.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Rounded.Repeat, null, tint = CinemaPalette.TextSecondary, modifier = Modifier.size(20.dp))
                                Text("Повтор видео", style = MaterialTheme.typography.bodyMedium, color = CinemaPalette.TextPrimary)
                            }
                            Switch(checked = isLoopEnabled, onCheckedChange = { isLoopEnabled = it })
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Rounded.Info, null, tint = CinemaPalette.TextSecondary, modifier = Modifier.size(20.dp))
                                Text("Статистика для сисадминов", style = MaterialTheme.typography.bodyMedium, color = CinemaPalette.TextPrimary)
                            }
                            Switch(checked = showStatsForNerds, onCheckedChange = { showStatsForNerds = it })
                        }

                        Spacer(Modifier.height(18.dp))
                    }
                }

                SettingsPage.QUALITY -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        item {
                            SheetBackHeader("Качество видео") { settingsPage = SettingsPage.MAIN }
                        }

                        if (request.qualityVariants.isNotEmpty()) {
                            item {
                                Text(
                                    "Варианты раздач (мгновенное переключение)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = CinemaPalette.TextSecondary,
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                            }
                            itemsIndexed(request.qualityVariants) { _, variant ->
                                val isCurrent = variant.id == request.activeQualityId
                                Surface(
                                    onClick = {
                                        settingsPage = null
                                        if (!isCurrent) {
                                            onSwitchQuality(variant, positionMs)
                                        }
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isCurrent) CinemaPalette.AccentBlue.copy(alpha = 0.16f) else CinemaPalette.SurfaceElevated,
                                    border = BorderStroke(
                                        1.dp,
                                        if (isCurrent) CinemaPalette.AccentBlue else CinemaPalette.Border
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    variant.qualityLabel,
                                                    color = CinemaPalette.TextPrimary,
                                                    fontWeight = FontWeight.Bold,
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                                Text(
                                                    "${variant.sizeFormatted} • ↑${variant.seeders}",
                                                    color = CinemaPalette.AccentEmerald,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                            Text(
                                                "${variant.trackerName} • ${variant.title}",
                                                color = CinemaPalette.TextSecondary,
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (isCurrent) {
                                            Icon(Icons.Rounded.Check, null, tint = CinemaPalette.AccentBlue)
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            Text(
                                "Лимит разрешения плеера (для HLS / DASH / авто)",
                                style = MaterialTheme.typography.labelMedium,
                                color = CinemaPalette.TextSecondary,
                                modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
                            )
                        }

                        val capOptions = listOf(
                            0 to "Авто (без ограничений)",
                            2160 to "2160p (4K UHD)",
                            1440 to "1440p (2K QHD)",
                            1080 to "1080p (Full HD)",
                            720 to "720p (HD)",
                            480 to "480p (SD)",
                            360 to "360p (Эконом)"
                        )
                        itemsIndexed(capOptions) { _, (h, label) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        applyDecoderResolutionCap(h)
                                        settingsPage = null
                                    }
                                    .padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    label,
                                    color = CinemaPalette.TextPrimary,
                                    fontWeight = if (decoderMaxHeight == h) FontWeight.Bold else FontWeight.Normal
                                )
                                if (decoderMaxHeight == h) {
                                    Icon(Icons.Rounded.Check, null, tint = CinemaPalette.AccentBlue)
                                }
                            }
                        }
                    }
                }

                SettingsPage.SPEED -> {
                    val speeds = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        item { SheetBackHeader("Скорость воспроизведения") { settingsPage = SettingsPage.MAIN } }
                        itemsIndexed(speeds) { _, spd ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        playbackSpeed = spd
                                        player.playbackParameters = PlaybackParameters(spd)
                                        settingsPage = null
                                    }
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (spd == 1.0f) "Обычная (1.0x)" else "${spd}x",
                                    color = CinemaPalette.TextPrimary,
                                    fontWeight = if (spd == playbackSpeed) FontWeight.Bold else FontWeight.Normal
                                )
                                if (spd == playbackSpeed) {
                                    Icon(Icons.Rounded.Check, null, tint = CinemaPalette.AccentBlue)
                                }
                            }
                        }
                    }
                }

                SettingsPage.AUDIO -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SheetBackHeader("Аудиодорожка и громкость") { settingsPage = SettingsPage.MAIN }

                        if (audioTracks.isEmpty()) {
                            Text(
                                "Стандартная аудиодорожка",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CinemaPalette.TextSecondary,
                                modifier = Modifier.padding(vertical = 6.dp)
                            )
                        } else {
                            audioTracks.forEach { track ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            trackSelector.setParameters(
                                                trackSelector.buildUponParameters()
                                                    .setOverrideForType(
                                                        TrackSelectionOverride(track.group.mediaTrackGroup, track.trackIndex)
                                                    )
                                            )
                                            settingsPage = null
                                        }
                                        .padding(vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(track.label, color = CinemaPalette.TextPrimary, style = MaterialTheme.typography.bodyMedium)
                                    if (track.isSelected) Icon(Icons.Rounded.Check, null, tint = CinemaPalette.AccentBlue)
                                }
                            }
                        }

                        HorizontalDivider(color = CinemaPalette.Border)

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.GraphicEq, null, tint = CinemaPalette.AccentBlue, modifier = Modifier.size(18.dp))
                            Text("Усиление звука (+${audioBoostPercent}%)", style = MaterialTheme.typography.titleSmall, color = CinemaPalette.TextPrimary)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(0, 25, 50, 75, 100).forEach { pct ->
                                val selected = audioBoostPercent == pct
                                Surface(
                                    onClick = { audioBoostPercent = pct },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) CinemaPalette.AccentBlue else CinemaPalette.SurfaceElevated,
                                    border = BorderStroke(1.dp, if (selected) CinemaPalette.AccentBlue else CinemaPalette.Border),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = if (pct == 0) "Выкл" else "+${pct}%",
                                        color = if (selected) Color.White else CinemaPalette.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                    }
                }

                SettingsPage.SUBTITLES -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SheetBackHeader("Субтитры") { settingsPage = SettingsPage.MAIN }

                        if (subtitleTracks.isEmpty()) {
                            Text(
                                "В этом файле субтитры не обнаружены",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CinemaPalette.TextSecondary,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        trackSelector.setParameters(
                                            trackSelector.buildUponParameters()
                                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                        )
                                        subtitlesDisabled = true
                                        settingsPage = null
                                    }
                                    .padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Выключены", color = CinemaPalette.TextPrimary)
                                if (subtitlesDisabled) Icon(Icons.Rounded.Check, null, tint = CinemaPalette.AccentBlue)
                            }
                            subtitleTracks.forEach { track ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            trackSelector.setParameters(
                                                trackSelector.buildUponParameters()
                                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                                    .setOverrideForType(
                                                        TrackSelectionOverride(track.group.mediaTrackGroup, track.trackIndex)
                                                    )
                                            )
                                            subtitlesDisabled = false
                                            settingsPage = null
                                        }
                                        .padding(vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(track.label, color = CinemaPalette.TextPrimary)
                                    if (!subtitlesDisabled && track.isSelected) {
                                        Icon(Icons.Rounded.Check, null, tint = CinemaPalette.AccentBlue)
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = CinemaPalette.Border)
                        Text("Размер шрифта субтитров", style = MaterialTheme.typography.labelMedium, color = CinemaPalette.TextSecondary)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0.85f to "Малый", 1.0f to "Обычный", 1.3f to "Крупный").forEach { (scale, label) ->
                                val selected = subtitleFontScale == scale
                                Surface(
                                    onClick = { subtitleFontScale = scale },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) CinemaPalette.AccentBlue else CinemaPalette.SurfaceElevated,
                                    border = BorderStroke(1.dp, if (selected) CinemaPalette.AccentBlue else CinemaPalette.Border),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = label,
                                        color = if (selected) Color.White else CinemaPalette.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 8.dp)
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                    }
                }

                SettingsPage.SLEEP_TIMER -> {
                    val options = listOf(
                        0 to "Выключен",
                        15 * 60 to "15 минут",
                        30 * 60 to "30 минут",
                        45 * 60 to "45 минут",
                        60 * 60 to "60 минут",
                        -1 to "Конец видео"
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 4.dp)
                    ) {
                        SheetBackHeader("Таймер сна") { settingsPage = SettingsPage.MAIN }
                        options.forEach { (sec, label) ->
                            val isSelected = when {
                                sec == 0 -> sleepTimerMode == 0
                                sec == -1 -> sleepTimerMode == -1
                                else -> sleepTimerMode in (sec - 60)..sec
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        sleepTimerMode = sec
                                        settingsPage = null
                                    }
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(label, color = CinemaPalette.TextPrimary, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal)
                                if (isSelected) Icon(Icons.Rounded.Check, null, tint = CinemaPalette.AccentBlue)
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                    }
                }

                null -> Unit
            }
        }
    }

    // Episodes / Multi-File Playlist Sheet
    if (showEpisodesSheet) {
        ModalBottomSheet(
            onDismissRequest = { showEpisodesSheet = false },
            containerColor = CinemaPalette.Surface,
            contentColor = CinemaPalette.TextPrimary
        ) {
            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
                Text(
                    "Серии и файлы (${request.playlist.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = CinemaPalette.TextPrimary,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.height(360.dp)
                ) {
                    itemsIndexed(request.playlist) { idx, item ->
                        val active = idx == currentIndex
                        Surface(
                            onClick = {
                                onSavePosition(currentItem.id, player.currentPosition)
                                currentIndex = idx
                                showEpisodesSheet = false
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) CinemaPalette.AccentBlue.copy(alpha = 0.16f) else CinemaPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, if (active) CinemaPalette.AccentBlue else CinemaPalette.Border)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    "${idx + 1}",
                                    color = if (active) CinemaPalette.AccentBlue else CinemaPalette.TextSecondary,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        item.title,
                                        color = CinemaPalette.TextPrimary,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (item.sizeBytes > 0L) {
                                        Text(
                                            Formatters.bytes(item.sizeBytes),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = CinemaPalette.TextSecondary
                                        )
                                    }
                                }
                                if (active) {
                                    Icon(Icons.Rounded.PlayArrow, null, tint = CinemaPalette.AccentBlue)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsMenuRow(
    icon: ImageVector,
    title: String,
    value: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = CinemaPalette.TextSecondary, modifier = Modifier.size(20.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = CinemaPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = CinemaPalette.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = CinemaPalette.TextSecondary, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun SheetBackHeader(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Назад", tint = CinemaPalette.TextPrimary)
        }
        Text(title, style = MaterialTheme.typography.titleMedium, color = CinemaPalette.TextPrimary)
    }
}

private fun openInExternalPlayer(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(Uri.parse(url), "video/*")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Открыть в видеоплеере").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun YouTubeActionChip(
    icon: ImageVector,
    label: String,
    highlight: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = if (highlight) YouTubeRed.copy(alpha = 0.16f) else CinemaPalette.SurfaceElevated,
        border = BorderStroke(1.dp, if (highlight) YouTubeRed.copy(alpha = 0.55f) else CinemaPalette.Border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (highlight) YouTubeRed else CinemaPalette.TextPrimary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = CinemaPalette.TextPrimary,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun YouTubeRelatedItemRow(
    item: TrackerSearchResult,
    onClick: () -> Unit
) {
    val speedTier = item.streamSpeedTier
    val tierColor = when (speedTier) {
        StreamSpeedTier.INSTANT -> CinemaPalette.AccentEmerald
        StreamSpeedTier.OPTIMAL -> CinemaPalette.AccentBlue
        StreamSpeedTier.HEAVY -> CinemaPalette.AccentAmber
        StreamSpeedTier.LOW_SEEDS -> CinemaPalette.TextSecondary
    }
    val primaryRes = item.badges.firstOrNull { it in setOf("8K", "4K", "1440p", "1080p", "720p", "480p", "360p") } ?: "HD"
    val paletteIdx = abs(item.title.hashCode()) % 4
    val grad = when (paletteIdx) {
        0 -> listOf(Color(0xFF1E2236), Color(0xFF2B1422))
        1 -> listOf(Color(0xFF132638), Color(0xFF141C2B))
        2 -> listOf(Color(0xFF152922), Color(0xFF131B26))
        else -> listOf(Color(0xFF281D16), Color(0xFF181624))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CinemaPalette.Surface)
            .clickable(onClick = onClick)
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Mini 16:9 YouTube Up-Next thumbnail
        Box(
            modifier = Modifier
                .width(126.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(9.dp))
                .background(Brush.linearGradient(grad))
        ) {
            Icon(
                Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.85f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(26.dp)
            )
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = Color.Black.copy(alpha = 0.78f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp)
            ) {
                Text(
                    text = primaryRes,
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = Color.Black.copy(alpha = 0.82f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
            ) {
                Text(
                    text = item.formattedSize,
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = CinemaPalette.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = speedTier.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = tierColor,
                maxLines = 1,
                softWrap = false
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = item.trackerName,
                    style = MaterialTheme.typography.labelSmall,
                    color = CinemaPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    Icons.Rounded.ArrowUpward,
                    contentDescription = null,
                    tint = CinemaPalette.AccentEmerald,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = "${item.seeders}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = CinemaPalette.AccentEmerald,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

private fun formatClock(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
