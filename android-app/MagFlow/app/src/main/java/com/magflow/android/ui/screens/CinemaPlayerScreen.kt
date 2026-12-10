package com.magflow.android.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.magflow.android.model.CinemaPlaybackRequest
import com.magflow.android.model.CinemaPlaylistItem
import com.magflow.android.model.Formatters
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

private data class SelectableTrack(
    val group: Tracks.Group,
    val trackIndex: Int,
    val label: String,
    val isSelected: Boolean
)

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CinemaPlayerScreen(
    request: CinemaPlaybackRequest,
    onLoadSavedPosition: (String) -> Long,
    onSavePosition: (String, Long) -> Unit,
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
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var bufferedMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableLongStateOf(0L) }

    var controlsVisible by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    var isLandscape by remember { mutableStateOf(true) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var resizeModeIndex by remember { mutableIntStateOf(0) } // 0=FIT, 1=ZOOM, 2=FILL
    var showRemainingTime by remember { mutableStateOf(false) }

    var showSpeedSheet by remember { mutableStateOf(false) }
    var showTracksSheet by remember { mutableStateOf(false) }
    var showEpisodesSheet by remember { mutableStateOf(false) }

    var seekHudText by remember { mutableStateOf<String?>(null) }
    var gestureHudLabel by remember { mutableStateOf<String?>(null) }
    var gestureHudFraction by remember { mutableFloatStateOf(0f) }
    var gestureHudIsBrightness by remember { mutableStateOf(true) }

    var audioTracks by remember { mutableStateOf<List<SelectableTrack>>(emptyList()) }
    var subtitleTracks by remember { mutableStateOf<List<SelectableTrack>>(emptyList()) }
    var subtitlesDisabled by remember { mutableStateOf(false) }

    val trackSelector = remember { DefaultTrackSelector(context) }

    // Long-timeout OkHttp client tailored for Zero-Disk BitTorrent live streaming
    val player = remember {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(95, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
        val httpFactory = OkHttpDataSource.Factory(okHttp)
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 60_000,
                /* bufferForPlaybackMs = */ 1_800,
                /* bufferForPlaybackAfterRebufferMs = */ 3_500
            )
            .build()

        ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setLoadControl(loadControl)
            .build()
    }

    // Enter immersive cinema mode & keep screen awake
    DisposableEffect(activity) {
        val window = activity?.window
        if (window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        onDispose {
            onSavePosition(currentItem.id, player.currentPosition)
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

    // Switch orientation when user taps rotate button
    LaunchedEffect(isLandscape) {
        activity?.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    // Load media item whenever currentIndex changes
    LaunchedEffect(currentItem.streamUrl) {
        errorMessage = null
        isBuffering = true
        val savedPos = onLoadSavedPosition(currentItem.id)
        player.stop()
        player.setMediaItem(MediaItem.fromUri(Uri.parse(currentItem.streamUrl)))
        player.prepare()
        if (savedPos > 5_000L) {
            player.seekTo(savedPos)
        }
        player.playbackParameters = PlaybackParameters(playbackSpeed)
        player.playWhenReady = true
    }

    // Attach ExoPlayer listener
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    errorMessage = null
                    durationMs = player.duration.coerceAtLeast(0L)
                } else if (playbackState == Player.STATE_ENDED) {
                    onSavePosition(currentItem.id, 0L)
                    if (currentIndex + 1 < request.playlist.size) {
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
                errorMessage = "Не удалось воспроизвести поток (${error.errorCodeName}). Попробуйте внешний плеер (VLC/MX)."
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    // Periodic progress & position persistence loop
    LaunchedEffect(player, currentItem.id) {
        var tick = 0
        while (true) {
            if (!isScrubbing) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
            }
            bufferedMs = player.bufferedPosition.coerceAtLeast(0L)
            val d = player.duration
            if (d > 0) durationMs = d
            tick++
            if (tick % 10 == 0 && positionMs > 3_000L) {
                onSavePosition(currentItem.id, positionMs)
            }
            delay(500)
        }
    }

    // Auto-hide HUD after 3.5 seconds while playing
    LaunchedEffect(controlsVisible, isPlaying, isScrubbing, showSpeedSheet, showTracksSheet, showEpisodesSheet) {
        if (controlsVisible && isPlaying && !isScrubbing && !showSpeedSheet && !showTracksSheet && !showEpisodesSheet) {
            delay(3500)
            controlsVisible = false
        }
    }

    // Auto-clear transient double-tap seek pill
    LaunchedEffect(seekHudText) {
        if (seekHudText != null) {
            delay(750)
            seekHudText = null
        }
    }

    BackHandler {
        if (isLocked) {
            controlsVisible = true
        } else {
            onClose()
        }
    }

    val resizeMode = when (resizeModeIndex) {
        1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    }
    val resizeLabel = when (resizeModeIndex) {
        1 -> "Зум"
        2 -> "Растянуть"
        else -> "Экран"
    }

    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Video Surface (ExoPlayer PlayerView)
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
            },
            modifier = Modifier.fillMaxSize()
        )

        // Interactive Gesture Layer (Tap / Double-Tap ±10s / Brightness & Volume vertical drag)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(isLocked) {
                    detectTapGestures(
                        onTap = {
                            controlsVisible = !controlsVisible
                        },
                        onDoubleTap = { offset ->
                            if (isLocked) return@detectTapGestures
                            val isRight = offset.x > size.width / 2f
                            val delta = if (isRight) 10_000L else -10_000L
                            val target = (player.currentPosition + delta).coerceIn(0L, durationMs.coerceAtLeast(1L))
                            player.seekTo(target)
                            positionMs = target
                            seekHudText = if (isRight) "+10 сек" else "-10 сек"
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
                            if (isLocked) return@detectVerticalDragGestures
                            isLeftHalf = offset.x < size.width / 2f
                            dragAccum = 0f
                            val winBright = activity?.window?.attributes?.screenBrightness ?: -1f
                            startBrightness = if (winBright in 0f..1f) winBright else 0.5f
                            startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume.toFloat()
                        },
                        onVerticalDrag = { _, dragAmount ->
                            if (isLocked) return@detectVerticalDragGestures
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
                        },
                        onDragEnd = { gestureHudLabel = null },
                        onDragCancel = { gestureHudLabel = null }
                    )
                }
        )

        // Buffering Indicator
        if (isBuffering && errorMessage == null) {
            Box(modifier = Modifier.align(Alignment.Center)) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.55f),
                    modifier = Modifier.size(72.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            color = Color(0xFF60A5FA),
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }
            }
        }

        // Transient Double-Tap Seek Badge
        AnimatedVisibility(
            visible = seekHudText != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color.Black.copy(alpha = 0.72f)
            ) {
                Text(
                    text = seekHudText.orEmpty(),
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp)
                )
            }
        }

        // Brightness / Volume Gesture Pill
        AnimatedVisibility(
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
                color = Color.Black.copy(alpha = 0.75f)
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
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color.White.copy(alpha = 0.25f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(gestureHudFraction)
                                .background(Color(0xFF60A5FA))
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

        // Error Card with External Player fallback
        if (errorMessage != null) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xEE18181B),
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
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = {
                            errorMessage = null
                            isBuffering = true
                            player.prepare()
                            player.playWhenReady = true
                        }) {
                            Text("Повторить", color = Color(0xFF60A5FA))
                        }
                        TextButton(onClick = {
                            openInExternalPlayer(context, currentItem.streamUrl)
                        }) {
                            Text("Открыть в VLC / MX", color = Color(0xFF4ADE80))
                        }
                    }
                }
            }
        }

        // Main Cinema HUD Overlay
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            if (isLocked) {
                // Locked Mode: Only unlock button shown
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .padding(20.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.65f),
                        modifier = Modifier.align(Alignment.CenterStart)
                    ) {
                        IconButton(onClick = { isLocked = false }) {
                            Icon(Icons.Rounded.Lock, contentDescription = "Разблокировать", tint = Color(0xFF60A5FA))
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Top Gradient & Header Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.82f), Color.Transparent)
                                )
                            )
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Назад", tint = Color.White)
                        }

                        Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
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
                                if (currentItem.sizeBytes > 0L) {
                                    if (isNotEmpty()) append(" • ")
                                    append(Formatters.bytes(currentItem.sizeBytes))
                                }
                                if (request.playlist.size > 1) {
                                    if (isNotEmpty()) append(" • ")
                                    append("Серия ${currentIndex + 1}/${request.playlist.size}")
                                }
                            }
                            if (sub.isNotBlank()) {
                                Text(
                                    text = sub,
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (request.playlist.size > 1) {
                            IconButton(onClick = { showEpisodesSheet = true }) {
                                Icon(Icons.Rounded.List, contentDescription = "Серии", tint = Color.White)
                            }
                        }

                        IconButton(onClick = { showTracksSheet = true }) {
                            Icon(Icons.Rounded.Subtitles, contentDescription = "Аудио и субтитры", tint = Color.White)
                        }

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color.White.copy(alpha = 0.14f),
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .clickable { showSpeedSheet = true }
                        ) {
                            Text(
                                text = "${playbackSpeed}x",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }

                        IconButton(onClick = { openInExternalPlayer(context, currentItem.streamUrl) }) {
                            Icon(Icons.Rounded.OpenInNew, contentDescription = "Внешний плеер", tint = Color.White)
                        }
                    }

                    // Center Cinema Transport Controls
                    if (!isBuffering && errorMessage == null) {
                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalArrangement = Arrangement.spacedBy(28.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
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
                                color = Color(0xDD2563EB),
                                modifier = Modifier.size(68.dp)
                            ) {
                                IconButton(onClick = {
                                    if (player.isPlaying) player.pause() else player.play()
                                }) {
                                    Icon(
                                        if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (isPlaying) "Пауза" else "Воспроизвести",
                                        tint = Color.White,
                                        modifier = Modifier.size(38.dp)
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
                        }
                    }

                    // Bottom Gradient, Timeline Scrubber & Cinema Utility Bar
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f))
                                )
                            )
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        val effectiveDuration = durationMs.coerceAtLeast(1L)
                        val displayPos = if (isScrubbing) scrubPositionMs else positionMs

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = formatClock(displayPos),
                                color = Color.White,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium
                            )

                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                // Buffered indicator behind slider
                                val bufFrac = (bufferedMs.toFloat() / effectiveDuration.toFloat()).coerceIn(0f, 1f)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp)
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(Color.White.copy(alpha = 0.22f))
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .fillMaxWidth(bufFrac)
                                            .background(Color.White.copy(alpha = 0.45f))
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
                                        thumbColor = Color(0xFF60A5FA),
                                        activeTrackColor = Color(0xFF3B82F6),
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
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable { showRemainingTime = !showRemainingTime }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { isLocked = true }) {
                                    Icon(Icons.Rounded.LockOpen, contentDescription = "Блокировка экрана", tint = Color.White.copy(alpha = 0.88f))
                                }

                                if (request.playlist.size > 1) {
                                    IconButton(
                                        onClick = { if (currentIndex > 0) currentIndex-- },
                                        enabled = currentIndex > 0
                                    ) {
                                        Icon(
                                            Icons.Rounded.SkipPrevious,
                                            contentDescription = "Предыдущая серия",
                                            tint = if (currentIndex > 0) Color.White else Color.White.copy(alpha = 0.3f)
                                        )
                                    }
                                    IconButton(
                                        onClick = { if (currentIndex + 1 < request.playlist.size) currentIndex++ },
                                        enabled = currentIndex + 1 < request.playlist.size
                                    ) {
                                        Icon(
                                            Icons.Rounded.SkipNext,
                                            contentDescription = "Следующая серия",
                                            tint = if (currentIndex + 1 < request.playlist.size) Color.White else Color.White.copy(alpha = 0.3f)
                                        )
                                    }
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color.White.copy(alpha = 0.14f),
                                    modifier = Modifier.clickable { resizeModeIndex = (resizeModeIndex + 1) % 3 }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(Icons.Rounded.AspectRatio, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                        Text(resizeLabel, color = Color.White, fontSize = 12.sp)
                                    }
                                }

                                IconButton(onClick = { isLandscape = !isLandscape }) {
                                    Icon(Icons.Rounded.ScreenRotation, contentDescription = "Повернуть экран", tint = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Speed Selection Sheet
    if (showSpeedSheet) {
        val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        ModalBottomSheet(onDismissRequest = { showSpeedSheet = false }) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Speed, null)
                    Text("Скорость воспроизведения", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(10.dp))
                speeds.forEach { spd ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                playbackSpeed = spd
                                player.playbackParameters = PlaybackParameters(spd)
                                showSpeedSheet = false
                            }
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (spd == 1.0f) "Обычная (1.0x)" else "${spd}x",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (spd == playbackSpeed) FontWeight.Bold else FontWeight.Normal
                        )
                        if (spd == playbackSpeed) {
                            Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    // Audio & Subtitles Track Selector Sheet
    if (showTracksSheet) {
        ModalBottomSheet(onDismissRequest = { showTracksSheet = false }) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Audiotrack, null)
                    Text("Аудиодорожки", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))
                if (audioTracks.isEmpty()) {
                    Text(
                        "Стандартная аудиодорожка",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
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
                                    showTracksSheet = false
                                }
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(track.label, style = MaterialTheme.typography.bodyMedium)
                            if (track.isSelected) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.ClosedCaption, null)
                    Text("Субтитры", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            trackSelector.setParameters(
                                trackSelector.buildUponParameters()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            )
                            subtitlesDisabled = true
                            showTracksSheet = false
                        }
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Выключены", style = MaterialTheme.typography.bodyMedium)
                    if (subtitlesDisabled) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                }

                subtitleTracks.forEach { sub ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                trackSelector.setParameters(
                                    trackSelector.buildUponParameters()
                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                        .setOverrideForType(
                                            TrackSelectionOverride(sub.group.mediaTrackGroup, sub.trackIndex)
                                        )
                                )
                                subtitlesDisabled = false
                                showTracksSheet = false
                            }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(sub.label, style = MaterialTheme.typography.bodyMedium)
                        if (sub.isSelected && !subtitlesDisabled) {
                            Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // Episodes Playlist Sheet
    if (showEpisodesSheet) {
        ModalBottomSheet(onDismissRequest = { showEpisodesSheet = false }) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(
                    "Серии и видео (${request.playlist.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(request.playlist) { idx, item ->
                        val active = idx == currentIndex
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSavePosition(currentItem.id, player.currentPosition)
                                    currentIndex = idx
                                    showEpisodesSheet = false
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${idx + 1}. ${item.title}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (item.sizeBytes > 0L) {
                                        Text(
                                            Formatters.bytes(item.sizeBytes),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                if (active) {
                                    Icon(Icons.Rounded.PlayArrow, null, tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun openInExternalPlayer(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(Uri.parse(url), "video/*")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Открыть в плеере").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
