package com.example.ui.components

import android.media.MediaPlayer
import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.ui.viewinterop.AndroidView
import com.example.ui.theme.BideoGradients
import com.example.ui.theme.EmberAmber
import com.example.ui.theme.EmberFlame
import com.example.ui.theme.InkCanvas
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.BideoSpace
import com.example.data.GeneratedVideo
import com.example.data.MediaDownloadHelper
import kotlinx.coroutines.delay

@Composable
fun VideoPlayerCard(
    video: GeneratedVideo,
    isSaving: Boolean,
    onSaveToGallery: () -> Unit,
    onCreateAnother: () -> Unit,
    onEditScenes: (() -> Unit)? = null,
    onShareError: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isPortrait = video.aspectRatio == "9:16"
    val frameAspectRatio = if (isPortrait) 9f / 16f else 16f / 9f
    val formatLabel = if (isPortrait) "9:16 Vertical" else "16:9 Landscape"

    var videoViewRef by remember(video.videoUrl) { mutableStateOf<VideoView?>(null) }
    var mediaPlayerRef by remember(video.videoUrl) { mutableStateOf<MediaPlayer?>(null) }
    var isPlaying by remember(video.videoUrl) { mutableStateOf(false) }
    var isMuted by remember(video.videoUrl) { mutableStateOf(false) }
    var isLoading by remember(video.videoUrl) { mutableStateOf(true) }
    var playbackError by remember(video.videoUrl) { mutableStateOf<String?>(null) }
    var durationMs by remember(video.videoUrl) { mutableIntStateOf(0) }
    var positionMs by remember(video.videoUrl) { mutableIntStateOf(0) }
    var resumePositionMs by remember(video.videoUrl) { mutableIntStateOf(0) }
    var shouldResumePlayback by remember(video.videoUrl) { mutableStateOf(true) }
    var isSuspendedByLifecycle by remember(video.videoUrl) { mutableStateOf(false) }
    var retryAttempts by remember(video.videoUrl) { mutableIntStateOf(0) }
    var isScrubbing by remember(video.videoUrl) { mutableStateOf(false) }

    LaunchedEffect(video.videoUrl, isPlaying, isScrubbing) {
        while (isPlaying && !isScrubbing) {
            runCatching {
                val vv = videoViewRef
                if (vv != null && vv.duration > 0) {
                    durationMs = vv.duration
                    positionMs = vv.currentPosition.coerceIn(0, vv.duration)
                }
            }
            delay(250L)
        }
    }

    DisposableEffect(lifecycleOwner, video.videoUrl) {
        val observer = LifecycleEventObserver { _, event ->
            val vv = videoViewRef ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    resumePositionMs = runCatching { vv.currentPosition }.getOrDefault(positionMs).coerceAtLeast(0)
                    shouldResumePlayback = runCatching { vv.isPlaying }.getOrDefault(isPlaying)
                    isPlaying = false
                    isSuspendedByLifecycle = true
                    mediaPlayerRef = null
                    runCatching { vv.suspend() }
                }

                Lifecycle.Event.ON_START -> {
                    if (isSuspendedByLifecycle) {
                        isSuspendedByLifecycle = false
                        isLoading = true
                        playbackError = null
                        runCatching { vv.resume() }
                    }
                }

                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mediaPlayerRef = null
            runCatching { videoViewRef?.stopPlayback() }
            videoViewRef = null
        }
    }

    BideoCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = BideoSpace.md,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(BideoSpace.md),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = video.prompt,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${video.language} · $formatLabel · ${video.styleLabel}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                TextButton(
                    onClick = onCreateAnother,
                    modifier = Modifier.testTag("create_another_button"),
                ) {
                    Text(
                        text = "New",
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth(if (isPortrait) 0.72f else 1f)
                    .align(Alignment.CenterHorizontally)
                    .aspectRatio(frameAspectRatio)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                key(video.videoUrl) {
                    AndroidView(
                        factory = { ctx ->
                            VideoView(ctx).apply {
                                videoViewRef = this
                                setVideoURI(Uri.parse(video.videoUrl))
                                setOnPreparedListener { mp ->
                                    mediaPlayerRef = mp
                                    mp.isLooping = true
                                    val vol = if (isMuted) 0f else 1f
                                    runCatching { mp.setVolume(vol, vol) }
                                    durationMs = mp.duration.coerceAtLeast(0)
                                    val seekTarget = resumePositionMs.coerceIn(0, durationMs.coerceAtLeast(0))
                                    positionMs = seekTarget
                                    if (seekTarget > 0) {
                                        runCatching { seekTo(seekTarget) }
                                    }
                                    isLoading = false
                                    playbackError = null
                                    retryAttempts = 0
                                    if (shouldResumePlayback) {
                                        start()
                                        isPlaying = true
                                    } else {
                                        isPlaying = false
                                    }
                                }
                                setOnErrorListener { _, _, _ ->
                                    mediaPlayerRef = null
                                    isPlaying = false
                                    if (retryAttempts < 2) {
                                        retryAttempts++
                                        isLoading = true
                                        playbackError = null
                                        resumePositionMs = positionMs
                                        shouldResumePlayback = true
                                        postDelayed({
                                            runCatching {
                                                stopPlayback()
                                                setVideoURI(Uri.parse(video.videoUrl))
                                            }
                                        }, 280L)
                                    } else {
                                        isLoading = false
                                        playbackError = "Playback paused by system. Tap to retry"
                                    }
                                    true
                                }
                            }
                        },
                        update = { view -> videoViewRef = view },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                if (isLoading && LocalAnimateVisualPreviews.current) {
                    BideoShimmer(
                        modifier = Modifier.fillMaxSize(),
                        shape = RoundedCornerShape(16.dp),
                    )
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                    )
                }

                if (playbackError != null) {
                    Text(
                        text = playbackError!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .clickable {
                                val vv = videoViewRef ?: return@clickable
                                retryAttempts = 0
                                isLoading = true
                                playbackError = null
                                shouldResumePlayback = true
                                runCatching {
                                    vv.stopPlayback()
                                    vv.setVideoURI(Uri.parse(video.videoUrl))
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f), Color.Black.copy(alpha = 0.86f)),
                            ),
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    if (durationMs > 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = formatClock(positionMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                            )
                            Slider(
                                value = positionMs.toFloat().coerceIn(0f, durationMs.toFloat()),
                                onValueChange = { value ->
                                    isScrubbing = true
                                    positionMs = value.toInt()
                                },
                                onValueChangeFinished = {
                                    runCatching { videoViewRef?.seekTo(positionMs) }
                                    isScrubbing = false
                                },
                                valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
                                colors = SliderDefaults.colors(
                                    thumbColor = EmberAmber,
                                    activeTrackColor = EmberFlame,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.26f),
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 6.dp)
                                    .testTag("video_timeline_slider"),
                            )
                            Text(
                                text = formatClock(durationMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerRingButton(
                            icon = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            description = if (isPlaying) "Pause" else "Play",
                            tag = "video_play_pause_button",
                            accent = true,
                            onClick = {
                                val vv = videoViewRef ?: return@PlayerRingButton
                                if (vv.isPlaying) {
                                    vv.pause()
                                    isPlaying = false
                                } else {
                                    vv.start()
                                    isPlaying = true
                                }
                            },
                        )

                        PlayerRingButton(
                            icon = Icons.Filled.Replay,
                            description = "Replay",
                            tag = "video_replay_button",
                            onClick = {
                                val vv = videoViewRef ?: return@PlayerRingButton
                                vv.seekTo(0)
                                positionMs = 0
                                vv.start()
                                isPlaying = true
                            },
                        )

                        PlayerRingButton(
                            icon = if (isMuted) {
                                Icons.AutoMirrored.Filled.VolumeOff
                            } else {
                                Icons.AutoMirrored.Filled.VolumeUp
                            },
                            description = if (isMuted) "Unmute" else "Mute",
                            tag = "video_mute_button",
                            onClick = {
                                val mp = mediaPlayerRef ?: return@PlayerRingButton
                                val nextMuted = !isMuted
                                val vol = if (nextMuted) 0f else 1f
                                mp.setVolume(vol, vol)
                                isMuted = nextMuted
                            },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EmberButton(
                    onClick = onSaveToGallery,
                    label = if (isSaving) "Saving…" else "Save Video",
                    icon = Icons.Filled.Download,
                    loading = isSaving,
                    height = 50.dp,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("save_video_button"),
                )

                EmberGhostButton(
                    onClick = {
                        runCatching {
                            MediaDownloadHelper.shareVideoUrl(context, video.prompt, video.videoUrl)
                        }.onFailure {
                            onShareError("Unable to share video right now.")
                        }
                    },
                    label = "Share",
                    icon = Icons.Filled.Share,
                    height = 50.dp,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("share_video_button"),
                )
            }

            if (onEditScenes != null && video.scenes.isNotEmpty()) {
                EmberGhostButton(
                    onClick = onEditScenes,
                    label = "Edit Scenes & Re-create",
                    icon = Icons.Filled.EditNote,
                    height = 50.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_video_scenes_button"),
                )
            }
        }
    }
}

private fun formatClock(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val mins = totalSec / 60
    val secs = totalSec % 60
    return "$mins:${secs.toString().padStart(2, '0')}"
}

/** Transport control over video: 48dp touch target, hairline ring, ember fill for play/pause. */
@Composable
private fun PlayerRingButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    tag: String,
    onClick: () -> Unit,
    accent: Boolean = false,
) {
    val tick = rememberBideoTick()
    IconButton(
        onClick = {
            tick()
            onClick()
        },
        modifier = Modifier.testTag(tag),
    ) {
        Box(
            modifier = Modifier
                .size(if (accent) 38.dp else 34.dp)
                .clip(CircleShape)
                .background(
                    if (accent) {
                        Brush.linearGradient(listOf(EmberAmber, EmberFlame))
                    } else {
                        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.06f)))
                    },
                )
                .border(
                    width = 1.dp,
                    brush = if (accent) BideoGradients.Hairline else SolidColor(Color.White.copy(alpha = 0.16f)),
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = description,
                tint = if (accent) InkCanvas else Color.White,
                modifier = Modifier.size(if (accent) 20.dp else 17.dp),
            )
        }
    }
}
