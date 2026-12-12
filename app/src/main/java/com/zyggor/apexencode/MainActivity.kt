package com.zyggor.apexencode

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.lifecycleScope

class MainActivity : ComponentActivity() {

    private lateinit var engine: ApexEncoderEngine
    private var selectedUri: Uri? = null
    private var onVideoSelectedCallback: ((Uri, String, Long) -> Unit)? = null

    private val pickVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
        }
        selectedUri = uri
        val durationMs = extractDurationMs(uri)
        val displayName = extractDisplayName(uri)
        onVideoSelectedCallback?.invoke(uri, displayName, durationMs)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = ApexEncoderEngine(this, lifecycleScope)

        val apexDarkScheme = darkColorScheme(
            primary = Color(0xFF9D4EDD),
            secondary = Color(0xFFC77DFF),
            background = Color(0xFF0B0614),
            surface = Color(0xFF160E24)
        )

        setContent {
            MaterialTheme(colorScheme = apexDarkScheme) {
                val state by engine.state.collectAsState()
                var profile by remember { mutableStateOf(ApexArchivalProfile()) }
                var durationMs by remember { mutableLongStateOf(120_000L) }
                var pickedUri by remember { mutableStateOf<Uri?>(null) }
                var selectedName by remember { mutableStateOf<String?>(null) }

                onVideoSelectedCallback = { uri, name, dur ->
                    pickedUri = uri
                    selectedName = name
                    durationMs = dur
                }

                Surface {
                    ApexEncoderScreen(
                        state = state,
                        profile = profile,
                        selectedFileName = selectedName,
                        onSelectCodec = { codec -> profile = profile.copy(codec = codec) },
                        onSelectAudio = { audio -> profile = profile.copy(audioMode = audio) },
                        onPickVideo = { pickVideoLauncher.launch(arrayOf("video/*")) },
                        onStartOrResume = {
                            val target = pickedUri ?: selectedUri
                            if (target == null) {
                                Toast.makeText(
                                    this,
                                    "Pick a video file first",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                engine.startOrResumeEncode(target, durationMs, profile)
                            }
                        },
                        onTogglePause = { engine.togglePause() },
                        onStop = { engine.stopJob() }
                    )
                }
            }
        }
    }

    private fun extractDurationMs(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val raw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            raw?.toLongOrNull()?.coerceAtLeast(10_000L) ?: 120_000L
        } catch (_: Exception) {
            120_000L
        } finally {
            retriever.release()
        }
    }

    private fun extractDisplayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIndex >= 0) {
                    cursor.getString(nameIndex)
                } else null
            } ?: uri.lastPathSegment ?: "Selected Video"
        } catch (_: Exception) {
            uri.lastPathSegment ?: "Selected Video"
        }
    }
}
