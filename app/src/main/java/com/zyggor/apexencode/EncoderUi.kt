package com.zyggor.apexencode

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File

@Composable
fun ApexEncoderScreen(
    state: EncodeJobState,
    profile: ApexArchivalProfile,
    selectedFileName: String?,
    onSelectCodec: (TargetCodec) -> Unit,
    onSelectAudio: (AudioMode) -> Unit,
    onPickVideo: () -> Unit,
    onStartOrResume: () -> Unit,
    onTogglePause: () -> Unit,
    onStop: () -> Unit
) {
    var showLivePlayer by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.apex_encode_logo),
                contentDescription = "ApexEncode Logo",
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(14.dp))
            )
            Column {
                Text(
                    text = "APEXENCODE",
                    style = MaterialTheme.typography.headlineMedium
                )
                Text(
                    text = "${profile.profileName} • ${profile.workerThreadCount} Threads • Guard ${profile.maxSafeTempCelsius}°C",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Text(
            text = "Video Format",
            style = MaterialTheme.typography.labelLarge
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TargetCodec.entries.forEach { codec ->
                FilterChip(
                    selected = profile.codec == codec,
                    onClick = { if (!state.isRunning) onSelectCodec(codec) },
                    label = { Text(codec.shortLabel) }
                )
            }
        }

        Text(
            text = "Audio Preservation",
            style = MaterialTheme.typography.labelLarge
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AudioMode.entries.forEach { audio ->
                FilterChip(
                    selected = profile.audioMode == audio,
                    onClick = { if (!state.isRunning) onSelectAudio(audio) },
                    label = { Text(audio.shortLabel) }
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    text = selectedFileName ?: "No source video selected",
                    style = MaterialTheme.typography.labelMedium
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Progress: ${"%.1f".format(state.progressPercent)}% (${state.completedChunks}/${state.totalChunks} chunks)",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(text = state.statusMessage, style = MaterialTheme.typography.bodySmall)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onPickVideo,
                modifier = Modifier.weight(1f)
            ) {
                Text("Select Video")
            }
            Button(
                onClick = onStartOrResume,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (state.completedChunks > 0 && !state.isRunning) "Resume" else "Start Encode")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onTogglePause,
                enabled = state.isRunning,
                modifier = Modifier.weight(1f)
            ) {
                Text(if (state.isPaused) "Unpause" else "Pause")
            }
            OutlinedButton(
                onClick = onStop,
                enabled = state.isRunning || state.isPaused,
                modifier = Modifier.weight(1f)
            ) {
                Text("Stop")
            }
        }

        Button(
            onClick = { showLivePlayer = !showLivePlayer },
            enabled = state.livePreviewReady && state.livePreviewFile != null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                when {
                    !state.livePreviewReady -> "Live Preview Unlocks at ~1% Encoded"
                    showLivePlayer -> "Hide Live Preview (${"%.1f".format(state.progressPercent)}% Ready)"
                    else -> "Watch Live Encoded Video (${"%.1f".format(state.progressPercent)}% Ready)"
                }
            )
        }

        val previewFile = state.livePreviewFile
        if (showLivePlayer && state.livePreviewReady && previewFile != null && previewFile.exists()) {
            LivePartialVideoPlayer(
                previewFile = previewFile,
                previewVersion = state.previewVersion
            )
        }
    }
}

@Composable
private fun LivePartialVideoPlayer(
    previewFile: File,
    previewVersion: Int
) {
    val context = LocalContext.current
    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context).build()
    }

    DisposableEffect(Unit) {
        onDispose { exoPlayer.release() }
    }

    LaunchedEffect(previewFile.absolutePath, previewVersion) {
        val currentPos = exoPlayer.currentPosition
        exoPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(previewFile)))
        exoPlayer.prepare()
        if (currentPos > 0L) {
            exoPlayer.seekTo(currentPos)
        }
        exoPlayer.playWhenReady = true
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = "Live Partial Encoded Stream",
                style = MaterialTheme.typography.titleSmall
            )
            Spacer(modifier = Modifier.height(8.dp))
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = true
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .clip(RoundedCornerShape(12.dp))
            )
        }
    }
}
