package com.roadwatch.app.ui.components

import android.net.Uri
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

/**
 * Hardware-accelerated in-app MP4 video player using Android's native [VideoView]
 * with Play/Pause, timeline scrubber, -10s / +10s seek, and live position callback
 * for synchronized GPS/speed telemetry and manual incident timestamp flagging.
 */
@Composable
fun RoadWatchVideoPlayer(
    videoFile: File,
    modifier: Modifier = Modifier,
    autoPlay: Boolean = true,
    onPositionChanged: (Long) -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    var videoViewRef by remember(videoFile.absolutePath) { mutableStateOf<VideoView?>(null) }
    var isPrepared by remember(videoFile.absolutePath) { mutableStateOf(false) }
    var isPlaying by remember(videoFile.absolutePath) { mutableStateOf(false) }
    var isScrubbing by remember(videoFile.absolutePath) { mutableStateOf(false) }
    var durationMs by remember(videoFile.absolutePath) { mutableLongStateOf(0L) }
    var positionMs by remember(videoFile.absolutePath) { mutableLongStateOf(0L) }
    var playbackError by remember(videoFile.absolutePath) { mutableStateOf<String?>(null) }

    LaunchedEffect(videoFile.absolutePath, isPrepared, isPlaying, isScrubbing) {
        while (isPrepared && isPlaying && !isScrubbing) {
            val pos = runCatching { videoViewRef?.currentPosition?.toLong() }.getOrNull() ?: positionMs
            positionMs = pos.coerceIn(0L, durationMs.coerceAtLeast(1L))
            onPositionChanged(positionMs)
            delay(250L)
        }
    }

    DisposableEffect(videoFile.absolutePath) {
        onDispose {
            runCatching { videoViewRef?.stopPlayback() }
            videoViewRef = null
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (!videoFile.exists() || videoFile.length() < 1024L) {
                Text(
                    text = "Video clip not available on device",
                    color = Color.LightGray,
                    fontSize = 13.sp
                )
            } else if (playbackError != null) {
                Text(
                    text = playbackError!!,
                    color = Color(0xFFFF8A80),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(16.dp)
                )
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        FrameLayout(ctx).apply {
                            val vv = VideoView(ctx).apply {
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    android.view.Gravity.CENTER
                                )
                                setVideoURI(Uri.fromFile(videoFile))
                                setOnPreparedListener { mp ->
                                    mp.isLooping = false
                                    durationMs = mp.duration.toLong().coerceAtLeast(1_000L)
                                    isPrepared = true
                                    if (autoPlay) {
                                        start()
                                        isPlaying = true
                                    } else {
                                        seekTo(1)
                                        isPlaying = false
                                    }
                                }
                                setOnCompletionListener {
                                    isPlaying = false
                                    positionMs = durationMs
                                    onPositionChanged(positionMs)
                                }
                                setOnErrorListener { _, _, _ ->
                                    playbackError = "Unable to play this video segment (still finalizing or unsupported)."
                                    isPlaying = false
                                    true
                                }
                            }
                            videoViewRef = vv
                            addView(vv)
                        }
                    }
                )
            }
        }

        // Scrubber + Transport Controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0E131B))
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Slider(
                value = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                onValueChange = { frac ->
                    isScrubbing = true
                    val target = (frac * durationMs).toLong().coerceIn(0L, durationMs)
                    positionMs = target
                    onPositionChanged(target)
                },
                onValueChangeFinished = {
                    val target = positionMs.toInt()
                    runCatching { videoViewRef?.seekTo(target) }
                    isScrubbing = false
                },
                enabled = isPrepared && durationMs > 0L,
                colors = SliderDefaults.colors(
                    thumbColor = colors.primary,
                    activeTrackColor = colors.primary,
                    inactiveTrackColor = Color.White.copy(alpha = 0.24f)
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${formatMediaTime(positionMs)} / ${formatMediaTime(durationMs)}",
                    color = Color.White.copy(alpha = 0.88f),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = {
                            val target = (positionMs - 10_000L).coerceAtLeast(0L)
                            positionMs = target
                            runCatching { videoViewRef?.seekTo(target.toInt()) }
                            onPositionChanged(target)
                        },
                        enabled = isPrepared
                    ) {
                        Icon(
                            imageVector = Icons.Default.Replay10,
                            contentDescription = "Back 10 seconds",
                            tint = Color.White
                        )
                    }

                    IconButton(
                        onClick = {
                            val vv = videoViewRef ?: return@IconButton
                            if (isPlaying) {
                                runCatching { vv.pause() }
                                isPlaying = false
                            } else {
                                if (positionMs >= durationMs - 300L) {
                                    runCatching { vv.seekTo(0) }
                                    positionMs = 0L
                                }
                                runCatching { vv.start() }
                                isPlaying = true
                            }
                        },
                        enabled = isPrepared,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(colors.primary)
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = colors.onPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            val target = (positionMs + 10_000L).coerceAtMost(durationMs)
                            positionMs = target
                            runCatching { videoViewRef?.seekTo(target.toInt()) }
                            onPositionChanged(target)
                        },
                        enabled = isPrepared
                    ) {
                        Icon(
                            imageVector = Icons.Default.Forward10,
                            contentDescription = "Forward 10 seconds",
                            tint = Color.White
                        )
                    }
                }

                Spacer(modifier = Modifier.width(4.dp))
            }
        }
    }
}

fun formatMediaTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
