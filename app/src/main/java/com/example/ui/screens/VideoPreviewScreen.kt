package com.example.ui.screens

import android.net.Uri
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.ai.StudioCodecFactory
import com.example.R
import com.example.data.BackgroundMusicMood
import com.example.data.CaptionPosition
import com.example.data.CaptionStyle
import com.example.data.ExportQuality
import com.example.data.GeneratedVideo
import com.example.data.MediaDownloadHelper
import com.example.data.TextFontStyle
import com.example.diagnostics.BideoDiagnostics
import com.example.ui.BideoUiState
import com.example.ui.components.LocalAnimateVisualPreviews
import com.example.ui.components.QuickReeditSheet
import com.example.ui.components.BideoBackdrop
import com.example.ui.components.BideoCard
import com.example.ui.components.bideoEnter
import com.example.ui.components.EmberButton
import com.example.ui.components.bideoFieldColors
import com.example.ui.components.bideoPress
import com.example.ui.components.BideoShimmer
import com.example.ui.components.rememberBideoTick
import com.example.ui.theme.BideoGradients
import com.example.ui.theme.BideoRadii
import com.example.ui.theme.BideoSpace
import com.example.ui.theme.EmberAmber
import com.example.ui.theme.EmberFlame
import com.example.ui.theme.EmberTint
import com.example.ui.theme.EyebrowStyle
import com.example.ui.theme.Hairline
import com.example.ui.theme.InkCanvas
import kotlinx.coroutines.delay

private val FEEDBACK_TAGS = listOf(
    "Voice quality",
    "Caption sync",
    "Visual match",
    "Music & SFX",
    "Speed",
)

private val REPORT_REASONS = listOf(
    "Inappropriate or unsafe visuals",
    "Offensive or harmful narration",
    "Misleading or inaccurate content",
    "Other issue",
)

private val PLAYBACK_SPEEDS = listOf(1.0f, 1.25f, 1.5f)

@OptIn(UnstableApi::class)
@Composable
fun VideoPreviewScreen(
    video: GeneratedVideo,
    isSaving: Boolean,
    onBack: () -> Unit,
    onCreateNew: () -> Unit,
    onSaveToGallery: () -> Unit,
    onEditScenes: (() -> Unit)? = null,
    uiState: BideoUiState? = null,
    onBackgroundMusicSelect: (BackgroundMusicMood) -> Unit = {},
    onMusicVolumeChange: (Float) -> Unit = {},
    onSfxEnabledChange: (Boolean) -> Unit = {},
    onSfxVolumeChange: (Float) -> Unit = {},
    onCaptionStyleSelect: (CaptionStyle) -> Unit = {},
    onCaptionPositionSelect: (CaptionPosition) -> Unit = {},
    onTextFontStyleSelect: (TextFontStyle) -> Unit = {},
    onExportQualitySelect: (ExportQuality) -> Unit = {},
    onHookTitleEnabledChange: (Boolean) -> Unit = {},
    onProgressBarEnabledChange: (Boolean) -> Unit = {},
    onWatermarkTextChange: (String) -> Unit = {},
    onInstantReedit: () -> Unit = {},
    onSubmitFeedback: (rating: Int, tags: List<String>, note: String) -> Unit = { _, _, _ -> },
    onReportContent: (reason: String) -> Unit = {},
    onShareError: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val animatePreviews = LocalAnimateVisualPreviews.current
    val isPortrait = video.aspectRatio == "9:16"

    var isPlaying by remember(video.videoUrl) { mutableStateOf(false) }
    var isMuted by remember(video.videoUrl) { mutableStateOf(false) }
    var isLooping by remember(video.videoUrl) { mutableStateOf(true) }
    var speedIndex by remember(video.videoUrl) { mutableIntStateOf(0) }
    var isLoading by remember(video.videoUrl) { mutableStateOf(animatePreviews) }
    var playbackError by remember(video.videoUrl) { mutableStateOf<String?>(null) }
    var durationMs by remember(video.videoUrl) { mutableLongStateOf(0L) }
    var positionMs by remember(video.videoUrl) { mutableLongStateOf(0L) }
    var isScrubbing by remember(video.videoUrl) { mutableStateOf(false) }
    var scrubFraction by remember(video.videoUrl) { mutableFloatStateOf(0f) }
    var resumePositionMs by remember(video.videoUrl) { mutableLongStateOf(0L) }
    var shouldResumePlayback by remember(video.videoUrl) { mutableStateOf(true) }
    var retryAttempts by remember(video.videoUrl) { mutableIntStateOf(0) }
    var showTapOverlay by remember(video.videoUrl) { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var showQuickReeditSheet by remember { mutableStateOf(false) }

    var playerGeneration by remember(video.videoUrl) { mutableIntStateOf(0) }
    var pendingRecreate by remember(video.videoUrl) { mutableStateOf(false) }

    val softwareFirstSelector = remember {
        MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val all = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder,
            )
            val software = all.filter { StudioCodecFactory.isSoftwareCodec(it.name) }
            val hardware = all.filterNot { StudioCodecFactory.isSoftwareCodec(it.name) }
            software + hardware
        }
    }

    LaunchedEffect(pendingRecreate) {
        if (pendingRecreate) {
            delay(400L)
            pendingRecreate = false
            playerGeneration++
        }
    }

    val exoPlayer = remember(video.videoUrl, animatePreviews, playerGeneration) {
        if (!animatePreviews) {
            null
        } else {
            runCatching {
                val renderersFactory = DefaultRenderersFactory(context)
                    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
                    .setEnableDecoderFallback(true)
                    .setMediaCodecSelector(softwareFirstSelector)
                ExoPlayer.Builder(context, renderersFactory)
                    .build()
                    .apply {
                        repeatMode = if (isLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                        volume = if (isMuted) 0f else 1f
                        setPlaybackSpeed(PLAYBACK_SPEEDS[speedIndex])
                        playWhenReady = shouldResumePlayback
                        setMediaItem(MediaItem.fromUri(Uri.parse(video.videoUrl)))
                        if (resumePositionMs > 0L) {
                            seekTo(resumePositionMs)
                        }
                        prepare()
                    }
            }.getOrNull()
        }
    }

    DisposableEffect(exoPlayer) {
        if (exoPlayer == null) {
            return@DisposableEffect onDispose { }
        }
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> isLoading = true
                    Player.STATE_READY -> {
                        isLoading = false
                        playbackError = null
                        retryAttempts = 0
                        durationMs = exoPlayer.duration.coerceAtLeast(0L)
                        isPlaying = exoPlayer.isPlaying
                    }
                    Player.STATE_ENDED -> {
                        isPlaying = false
                        if (!isLooping) {
                            positionMs = durationMs
                        }
                    }
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(error: PlaybackException) {
                BideoDiagnostics.recordError("Player", error, "code=${error.errorCodeName}")
                isPlaying = false
                if (retryAttempts < 2) {
                    retryAttempts++
                    isLoading = true
                    playbackError = null
                    resumePositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                    shouldResumePlayback = true
                    // Stop and clear media items to release the reclaimed codec slot immediately
                    // before recreating ExoPlayer instead of overlapping old and new decoder instances.
                    runCatching { exoPlayer.stop() }
                    runCatching { exoPlayer.clearMediaItems() }
                    pendingRecreate = true
                } else {
                    isLoading = false
                    playbackError = "Playback paused by system. Tap to retry"
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            runCatching { exoPlayer.stop() }
            runCatching { exoPlayer.release() }
        }
    }

    LaunchedEffect(exoPlayer, isPlaying, isScrubbing) {
        val player = exoPlayer ?: return@LaunchedEffect
        while (true) {
            if (!isScrubbing) {
                val dur = player.duration
                if (dur > 0L) {
                    durationMs = dur
                    positionMs = player.currentPosition.coerceIn(0L, dur)
                }
            }
            if (!isPlaying && !isLoading) break
            delay(100L)
        }
    }

    LaunchedEffect(showTapOverlay) {
        if (showTapOverlay) {
            delay(950L)
            showTapOverlay = false
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            val player = exoPlayer ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    val wasPlaying = player.isPlaying
                    shouldResumePlayback = wasPlaying
                    if (wasPlaying) {
                        resumePositionMs = player.currentPosition.coerceAtLeast(0L)
                        runCatching { player.pause() }
                    }
                }

                Lifecycle.Event.ON_STOP -> {
                    resumePositionMs = player.currentPosition.coerceAtLeast(0L)
                    // Clearing media items alongside stop() forces Media3/ExoPlayer to release
                    // allocated MediaCodec slots while backgrounded so resource manager won't evict them.
                    runCatching { player.stop() }
                    runCatching { player.clearMediaItems() }
                    isPlaying = false
                }

                Lifecycle.Event.ON_START -> {
                    if (player.mediaItemCount == 0) {
                        player.setMediaItem(MediaItem.fromUri(Uri.parse(video.videoUrl)))
                    }
                    if (player.playbackState == Player.STATE_IDLE) {
                        player.prepare()
                        if (resumePositionMs > 0L) player.seekTo(resumePositionMs)
                    }
                    if (shouldResumePlayback) {
                        player.play()
                    }
                }

                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val currentProgressFraction = if (isScrubbing) {
        scrubFraction
    } else if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val displayPosMs = if (isScrubbing && durationMs > 0L) {
        (scrubFraction * durationMs).toLong()
    } else {
        positionMs
    }
    val activeSpeed = PLAYBACK_SPEEDS.getOrElse(speedIndex) { 1.0f }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("video_preview_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        BideoBackdrop(modifier = Modifier.matchParentSize(), emberAlpha = 0.12f, auroraAlpha = 0.09f)
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
                .bideoEnter(offsetY = 24.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top bar: Back arrow + "Preview" on left, Quick Edit / Edit Scenes / Share / "+" on right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PreviewChromeButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to studio",
                    onClick = onBack,
                    tag = "preview_back_button",
                )

                Spacer(modifier = Modifier.width(6.dp))

                Text(
                    text = stringResource(R.string.preview_screen_title),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 21.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("preview_header_title"),
                )

                if (uiState?.canInstantReedit == true) {
                    PreviewChromeButton(
                        icon = Icons.Filled.AutoFixHigh,
                        contentDescription = stringResource(R.string.quick_reedit_cta),
                        onClick = { showQuickReeditSheet = true },
                        tag = "quick_reedit_button",
                    )
                }

                if (onEditScenes != null && video.scenes.isNotEmpty()) {
                    PreviewChromeButton(
                        icon = Icons.Filled.EditNote,
                        contentDescription = "Edit scenes",
                        onClick = onEditScenes,
                        tag = "edit_video_scenes_button",
                    )
                }

                PreviewChromeButton(
                    icon = Icons.Filled.Share,
                    contentDescription = stringResource(R.string.share_video_cta),
                    onClick = {
                        runCatching {
                            MediaDownloadHelper.shareVideoUrl(context, video.prompt, video.videoUrl)
                        }.onFailure {
                            onShareError("Unable to share video right now.")
                        }
                    },
                    tag = "share_video_button",
                )

                PreviewChromeButton(
                    icon = Icons.Filled.Add,
                    contentDescription = "Create new video",
                    onClick = onCreateNew,
                    tag = "create_another_button",
                    accent = true,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Hero rounded ExoPlayer video frame
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .shadow(
                        elevation = 26.dp,
                        shape = RoundedCornerShape(24.dp),
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.65f),
                        spotColor = EmberFlame.copy(alpha = 0.28f),
                    )
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xFF0A0C11))
                    .border(1.dp, BideoGradients.Hairline, RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable {
                            val player = exoPlayer ?: return@clickable
                            if (player.isPlaying) {
                                player.pause()
                                shouldResumePlayback = false
                            } else {
                                if (player.playbackState == Player.STATE_ENDED) {
                                    player.seekTo(0L)
                                }
                                player.play()
                                shouldResumePlayback = true
                            }
                            showTapOverlay = true
                        }
                        .testTag("video_play_pause_button"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (exoPlayer != null) {
                        Box(
                            modifier = if (isPortrait) {
                                Modifier.fillMaxSize()
                            } else {
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 9f)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            AndroidView(
                                factory = { ctx ->
                                    PlayerView(ctx).apply {
                                        useController = false
                                        resizeMode = if (isPortrait) {
                                            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                        } else {
                                            AspectRatioFrameLayout.RESIZE_MODE_FIT
                                        }
                                        layoutParams = FrameLayout.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                        )
                                        player = exoPlayer
                                    }
                                },
                                update = { view ->
                                    if (view.player !== exoPlayer) {
                                        view.player = exoPlayer
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }

                if (isLoading && animatePreviews) {
                    BideoShimmer(
                        modifier = Modifier.fillMaxSize(),
                        shape = RoundedCornerShape(24.dp),
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(BideoSpace.sm),
                    ) {
                        CircularProgressIndicator(
                            color = EmberAmber,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(30.dp),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(BideoRadii.pill))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .border(1.dp, BideoGradients.Hairline, RoundedCornerShape(BideoRadii.pill))
                                .padding(horizontal = BideoSpace.sm, vertical = 3.dp),
                        ) {
                            Text(
                                text = "Loading preview",
                                style = EyebrowStyle.copy(fontSize = 9.5.sp),
                                color = Color.White.copy(alpha = 0.86f),
                            )
                        }
                    }
                }

                if (playbackError != null) {
                    Text(
                        text = playbackError!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(BideoRadii.control))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .border(1.dp, BideoGradients.Hairline, RoundedCornerShape(BideoRadii.control))
                            .clickable {
                                retryAttempts = 0
                                isLoading = true
                                playbackError = null
                                shouldResumePlayback = true
                                pendingRecreate = true
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }

                // Top-right Mute pill
                PreviewChromeButton(
                    icon = if (isMuted) {
                        Icons.AutoMirrored.Filled.VolumeOff
                    } else {
                        Icons.AutoMirrored.Filled.VolumeUp
                    },
                    contentDescription = if (isMuted) "Unmute" else "Mute",
                    onClick = {
                        val nextMuted = !isMuted
                        isMuted = nextMuted
                        exoPlayer?.volume = if (nextMuted) 0f else 1f
                    },
                    tag = "video_mute_button",
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )

                // Brief center play/pause overlay
                androidx.compose.animation.AnimatedVisibility(
                    visible = showTapOverlay || (!isPlaying && !isLoading && playbackError == null && animatePreviews),
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Box(
                        modifier = Modifier
                            .size(62.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.46f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }

                // Compact Loop & Speed floating pills at bottom-left/right inside player frame
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 12.dp, bottom = 50.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlayerOverlayPill(
                        label = stringResource(R.string.loop_label),
                        icon = if (isLooping) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                        active = isLooping,
                        onClick = {
                            val next = !isLooping
                            isLooping = next
                            exoPlayer?.repeatMode = if (next) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                        },
                        modifier = Modifier.testTag("preview_loop_toggle"),
                    )
                    PlayerOverlayPill(
                        label = formatSpeedLabel(activeSpeed),
                        icon = Icons.Filled.Speed,
                        active = activeSpeed != 1.0f,
                        onClick = {
                            val nextIdx = (speedIndex + 1) % PLAYBACK_SPEEDS.size
                            speedIndex = nextIdx
                            exoPlayer?.setPlaybackSpeed(PLAYBACK_SPEEDS[nextIdx])
                        },
                        modifier = Modifier.testTag("preview_speed_toggle"),
                    )
                }

                // Draggable seek bar + timestamps at bottom edge
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0f to Color.Transparent,
                                    0.42f to Color.Black.copy(alpha = 0.42f),
                                    1f to Color.Black.copy(alpha = 0.72f),
                                ),
                            ),
                        )
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = formatDurationMs(displayPosMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.9f),
                        )
                        Slider(
                            value = currentProgressFraction,
                            onValueChange = { frac ->
                                isScrubbing = true
                                scrubFraction = frac.coerceIn(0f, 1f)
                            },
                            onValueChangeFinished = {
                                val target = (scrubFraction * durationMs).toLong().coerceIn(0L, durationMs)
                                positionMs = target
                                isScrubbing = false
                                exoPlayer?.seekTo(target)
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = EmberAmber,
                                activeTrackColor = EmberFlame,
                                inactiveTrackColor = Color.White.copy(alpha = 0.22f),
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(32.dp)
                                .testTag("preview_progress_bar"),
                        )
                        Text(
                            text = formatDurationMs(durationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.9f),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Primary action row: Save + Quick Edit (when cached) or Feedback
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EmberButton(
                    onClick = onSaveToGallery,
                    label = if (isSaving) "Saving…" else stringResource(R.string.save_short_cta),
                    icon = Icons.Filled.Download,
                    loading = isSaving,
                    height = 52.dp,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("save_video_button"),
                )

                if (uiState?.canInstantReedit == true) {
                    OutlinedButton(
                        onClick = { showQuickReeditSheet = true },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .testTag("preview_quick_edit_cta"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoFixHigh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.quick_reedit_cta),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                            ),
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = { showFeedbackDialog = true },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .testTag("feedback_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ChatBubbleOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.feedback_cta),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                            ),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (uiState?.canInstantReedit == true) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showFeedbackDialog = true }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag("feedback_button"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ChatBubbleOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = stringResource(R.string.feedback_cta),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                textDecoration = TextDecoration.Underline,
                                fontSize = 13.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showReportDialog = true }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .testTag("report_content_button"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Flag,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = stringResource(R.string.report_offensive_ai_content),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            textDecoration = TextDecoration.Underline,
                            fontSize = 13.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Text(
                text = stringResource(R.string.media_credits_label),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .testTag("media_credits_text"),
            )
        }
    }

    if (showQuickReeditSheet && uiState != null) {
        QuickReeditSheet(
            uiState = uiState,
            onDismiss = { showQuickReeditSheet = false },
            onBackgroundMusicSelect = onBackgroundMusicSelect,
            onMusicVolumeChange = onMusicVolumeChange,
            onSfxEnabledChange = onSfxEnabledChange,
            onSfxVolumeChange = onSfxVolumeChange,
            onCaptionStyleSelect = onCaptionStyleSelect,
            onCaptionPositionSelect = onCaptionPositionSelect,
            onTextFontStyleSelect = onTextFontStyleSelect,
            onExportQualitySelect = onExportQualitySelect,
            onHookTitleEnabledChange = onHookTitleEnabledChange,
            onProgressBarEnabledChange = onProgressBarEnabledChange,
            onWatermarkTextChange = onWatermarkTextChange,
            onApplyReedit = {
                showQuickReeditSheet = false
                onInstantReedit()
            },
        )
    }

    if (showFeedbackDialog) {
        VideoFeedbackDialog(
            onDismiss = { showFeedbackDialog = false },
            onSubmit = { rating, tags, note ->
                showFeedbackDialog = false
                onSubmitFeedback(rating, tags, note)
            },
        )
    }

    if (showReportDialog) {
        ReportContentDialog(
            onDismiss = { showReportDialog = false },
            onSubmit = { reason ->
                showReportDialog = false
                onReportContent(reason)
            },
        )
    }
}

@Composable
private fun PlayerOverlayPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(999.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val tick = rememberBideoTick()
    Surface(
        modifier = modifier
            .height(34.dp)
            .bideoPress(interactionSource)
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = {
                    tick()
                    onClick()
                },
            ),
        shape = shape,
        color = if (active) EmberAmber else Color.Black.copy(alpha = 0.55f),
        contentColor = if (active) InkCanvas else Color.White,
        border = if (active) null else BorderStroke(1.dp, BideoGradients.Hairline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) InkCanvas else Color.White,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (active) InkCanvas else Color.White,
            )
        }
    }
}

private fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "$mins:${secs.toString().padStart(2, '0')}"
}

private fun formatSpeedLabel(speed: Float): String = when (speed) {
    1.25f -> "1.25x"
    1.5f -> "1.5x"
    else -> "1x"
}

@Composable
private fun VideoFeedbackDialog(
    onDismiss: () -> Unit,
    onSubmit: (rating: Int, tags: List<String>, note: String) -> Unit,
) {
    BackHandler { onDismiss() }
    var rating by remember { mutableIntStateOf(5) }
    val selectedTags = remember { mutableStateListOf<String>() }
    var note by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB305070A))
            .clickable(onClick = onDismiss)
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        BideoCard(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .clickable(enabled = false) {},
            contentPadding = 20.dp,
        ) {
            Text(
                text = "How did your video turn out?",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(BideoSpace.xs))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                for (star in 1..5) {
                    IconButton(
                        onClick = { rating = star },
                        modifier = Modifier.testTag("feedback_star_$star"),
                    ) {
                        Icon(
                            imageVector = if (star <= rating) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            contentDescription = "$star stars",
                            tint = if (star <= rating) EmberAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(BideoSpace.xs)) {
                FEEDBACK_TAGS.chunked(2).forEach { rowTags ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(BideoSpace.sm),
                    ) {
                        rowTags.forEach { tag ->
                            val selected = tag in selectedTags
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    if (selected) selectedTags.remove(tag) else selectedTags.add(tag)
                                },
                                label = { Text(tag, style = MaterialTheme.typography.labelMedium) },
                                shape = RoundedCornerShape(BideoRadii.pill),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = EmberTint,
                                    selectedLabelColor = EmberAmber,
                                ),
                                border = if (selected) {
                                    BorderStroke(1.dp, EmberFlame.copy(alpha = 0.6f))
                                } else {
                                    BorderStroke(1.dp, Hairline)
                                },
                            )
                        }
                    }
                }
            }
            OutlinedTextField(
                value = note,
                onValueChange = { note = it.take(240) },
                placeholder = { Text("Any quick suggestions? (optional)") },
                maxLines = 3,
                shape = RoundedCornerShape(BideoRadii.control),
                colors = bideoFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
                Spacer(modifier = Modifier.width(BideoSpace.sm))
                EmberButton(
                    onClick = { onSubmit(rating, selectedTags.toList(), note.trim()) },
                    label = "Submit",
                    height = 44.dp,
                    modifier = Modifier.testTag("feedback_submit_button"),
                )
            }
        }
    }
}

@Composable
private fun ReportContentDialog(
    onDismiss: () -> Unit,
    onSubmit: (reason: String) -> Unit,
) {
    BackHandler { onDismiss() }
    var selectedReason by remember { mutableStateOf(REPORT_REASONS.first()) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB305070A))
            .clickable(onClick = onDismiss)
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        BideoCard(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .clickable(enabled = false) {},
            contentPadding = 20.dp,
        ) {
            Text(
                text = stringResource(R.string.report_offensive_ai_content),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(BideoSpace.xs))
            Column(verticalArrangement = Arrangement.spacedBy(BideoSpace.hair)) {
                REPORT_REASONS.forEach { reason ->
                    val active = selectedReason == reason
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(BideoRadii.control))
                            .background(if (active) EmberTint else Color.Transparent)
                            .clickable { selectedReason = reason }
                            .padding(horizontal = BideoSpace.sm, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = active,
                            onClick = { selectedReason = reason },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = EmberAmber,
                                unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                        Spacer(modifier = Modifier.width(BideoSpace.xs))
                        Text(
                            text = reason,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
                Spacer(modifier = Modifier.width(BideoSpace.sm))
                EmberButton(
                    onClick = { onSubmit(selectedReason) },
                    label = "Submit Report",
                    height = 44.dp,
                    modifier = Modifier.testTag("report_submit_button"),
                )
            }
        }
    }
}

/** Circular header control used across the preview top bar. */
@Composable
private fun PreviewChromeButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    tag: String,
    accent: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val shape = CircleShape
    val interactionSource = remember { MutableInteractionSource() }
    val tick = rememberBideoTick()
    Box(
        modifier = modifier
            .size(44.dp)
            .bideoPress(interactionSource)
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = {
                    tick()
                    onClick()
                },
            )
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(shape)
                .background(
                    if (accent) {
                        Brush.linearGradient(listOf(EmberAmber, EmberFlame))
                    } else {
                        Brush.linearGradient(listOf(Color(0xFF1A1F2B), Color(0xFF141924)))
                    },
                    shape,
                )
                .border(1.dp, BideoGradients.Hairline, shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (accent) InkCanvas else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}
