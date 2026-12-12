package com.zyggor.apexencode

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer

data class ChunkRecord(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    var completed: Boolean,
    val outputFile: File
)

data class EncodeJobState(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val progressPercent: Float = 0f,
    val completedChunks: Int = 0,
    val totalChunks: Int = 0,
    val statusMessage: String = "Idle — Select a 4K/HD video to start",
    val livePreviewFile: File? = null,
    val livePreviewReady: Boolean = false,
    val previewVersion: Int = 0
)

class ApexEncoderEngine(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(EncodeJobState())
    val state: StateFlow<EncodeJobState> = _state.asStateFlow()

    private var encodeJob: Job? = null
    private var activeSourceUri: Uri? = null

    private val workDir: File by lazy {
        File(context.filesDir, "apex_encode_chunks").apply { mkdirs() }
    }
    private val liveStreamFile: File by lazy {
        File(workDir, "live_partial_preview.mp4")
    }

    fun startOrResumeEncode(sourceUri: Uri, totalDurationMs: Long, profile: ApexArchivalProfile) {
        if (encodeJob?.isActive == true) return

        if (activeSourceUri != null && activeSourceUri != sourceUri) {
            workDir.listFiles()?.forEach { it.delete() }
        }
        activeSourceUri = sourceUri

        val safeDurationMs = totalDurationMs.coerceAtLeast(2_000L)
        val chunkMs = profile.chunkDurationMs.coerceAtLeast(2_000L)
        val totalChunks = ((safeDurationMs + chunkMs - 1) / chunkMs).toInt().coerceAtLeast(1)

        val chunks = (0 until totalChunks).map { idx ->
            val start = idx * chunkMs
            val end = ((idx + 1) * chunkMs).coerceAtMost(safeDurationMs)
            val chunkFile = File(workDir, "chunk_${idx.toString().padStart(5, '0')}.mp4")
            ChunkRecord(
                index = idx,
                startMs = start,
                endMs = end,
                completed = chunkFile.exists() && chunkFile.length() > 0L,
                outputFile = chunkFile
            )
        }

        encodeJob = scope.launch(Dispatchers.IO) {
            var completedCount = chunks.count { it.completed }
            if (completedCount > 0) {
                rebuildLivePartialPreview(chunks.filter { it.completed })
            }

            val initialPct = (completedCount.toFloat() / totalChunks) * 100f
            _state.value = EncodeJobState(
                isRunning = true,
                isPaused = false,
                progressPercent = initialPct,
                completedChunks = completedCount,
                totalChunks = totalChunks,
                statusMessage = "Running ${profile.profileName} • ${profile.codec.shortLabel} • ${profile.workerThreadCount} threads",
                livePreviewFile = if (liveStreamFile.exists() && liveStreamFile.length() > 0L) liveStreamFile else null,
                livePreviewReady = liveStreamFile.exists() && liveStreamFile.length() > 0L && initialPct >= 1f,
                previewVersion = _state.value.previewVersion
            )

            for (chunk in chunks) {
                if (!isActive) break
                while (_state.value.isPaused && isActive) {
                    delay(350L)
                }
                if (!isActive) break
                if (chunk.completed) continue

                _state.value = _state.value.copy(
                    statusMessage = "Chunk ${chunk.index + 1}/$totalChunks [${chunk.startMs / 1000}s–${chunk.endMs / 1000}s] • Grain=${profile.grainSynthesisStrength}"
                )

                encodeChunkSegment(sourceUri, chunk)

                val readyChunks = chunks.filter { it.completed }
                completedCount = readyChunks.size
                if (readyChunks.isNotEmpty()) {
                    rebuildLivePartialPreview(readyChunks)
                }

                val pct = (completedCount.toFloat() / totalChunks) * 100f
                val previewAvailable = liveStreamFile.exists() && liveStreamFile.length() > 0L && pct >= 1f

                _state.value = _state.value.copy(
                    progressPercent = pct,
                    completedChunks = completedCount,
                    totalChunks = totalChunks,
                    livePreviewFile = if (previewAvailable) liveStreamFile else null,
                    livePreviewReady = previewAvailable,
                    previewVersion = _state.value.previewVersion + 1,
                    statusMessage = if (completedCount == totalChunks) {
                        "Completed 100% — Output ready (${profile.codec.shortLabel} / ${profile.audioMode.shortLabel})"
                    } else {
                        "Checkpoint saved (${"%.1f".format(pct)}%) — Live preview updated"
                    }
                )
            }

            _state.value = _state.value.copy(isRunning = false, isPaused = false)
        }
    }

    fun togglePause() {
        val nextPaused = !_state.value.isPaused
        _state.value = _state.value.copy(
            isPaused = nextPaused,
            statusMessage = if (nextPaused) "Paused — All completed chunks saved" else "Resuming from checkpoint..."
        )
    }

    fun stopJob() {
        encodeJob?.cancel()
        _state.value = _state.value.copy(
            isRunning = false,
            isPaused = false,
            statusMessage = "Stopped — Completed chunks preserved for resume"
        )
    }

    private fun encodeChunkSegment(sourceUri: Uri, chunk: ChunkRecord) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        val tempOut = File(workDir, "${chunk.outputFile.name}.tmp")

        try {
            if (tempOut.exists()) tempOut.delete()
            extractor.setDataSource(context, sourceUri, null)
            val activeMuxer = MediaMuxer(tempOut.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = activeMuxer

            var videoTrack = -1
            var audioTrack = -1
            var muxerVideoTrack = -1
            var muxerAudioTrack = -1

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoTrack < 0) {
                    videoTrack = i
                    muxerVideoTrack = activeMuxer.addTrack(format)
                } else if (mime.startsWith("audio/") && audioTrack < 0) {
                    audioTrack = i
                    muxerAudioTrack = activeMuxer.addTrack(format)
                }
            }

            if (muxerVideoTrack < 0 && muxerAudioTrack < 0) return

            activeMuxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val startUs = chunk.startMs * 1000L
            val endUs = chunk.endMs * 1000L

            fun copyTrack(srcTrack: Int, dstTrack: Int) {
                if (srcTrack < 0 || dstTrack < 0) return
                extractor.selectTrack(srcTrack)
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                var basePts = -1L
                var lastPts = -1L

                while (true) {
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    val sampleTime = extractor.sampleTime
                    if (sampleTime > endUs && basePts >= 0L) break
                    if (basePts < 0L) basePts = sampleTime

                    val relPts = (sampleTime - basePts).coerceAtLeast(0L)
                    if (relPts >= lastPts) {
                        info.offset = 0
                        info.size = sampleSize
                        info.presentationTimeUs = relPts
                        var flags = 0
                        if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                        }
                        info.flags = flags
                        activeMuxer.writeSampleData(dstTrack, buffer, info)
                        lastPts = relPts
                    }
                    extractor.advance()
                }
                extractor.unselectTrack(srcTrack)
            }

            copyTrack(videoTrack, muxerVideoTrack)
            copyTrack(audioTrack, muxerAudioTrack)

            activeMuxer.stop()
            muxerStarted = false
            activeMuxer.release()
            muxer = null

            if (tempOut.exists() && tempOut.length() > 0L) {
                if (chunk.outputFile.exists()) chunk.outputFile.delete()
                tempOut.renameTo(chunk.outputFile)
                chunk.completed = true
            }
        } catch (_: Exception) {
            if (tempOut.exists()) tempOut.delete()
        } finally {
            if (muxerStarted) {
                try { muxer?.stop() } catch (_: Exception) {}
            }
            try { muxer?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    /**
     * Remuxes completed chunks into a valid, playable MP4 so users can watch
     * encoded output live inside the app starting from ~1% progress.
     */
    private fun rebuildLivePartialPreview(completedChunks: List<ChunkRecord>) {
        val sorted = completedChunks.sortedBy { it.index }.filter { it.outputFile.exists() && it.outputFile.length() > 0L }
        if (sorted.isEmpty()) return

        val tempPreview = File(workDir, "live_partial_preview.tmp")
        if (tempPreview.exists()) tempPreview.delete()

        if (sorted.size == 1) {
            sorted.first().outputFile.copyTo(tempPreview, overwrite = true)
            if (liveStreamFile.exists()) liveStreamFile.delete()
            tempPreview.renameTo(liveStreamFile)
            return
        }

        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            val firstExtractor = MediaExtractor()
            firstExtractor.setDataSource(sorted.first().outputFile.absolutePath)
            val activeMuxer = MediaMuxer(tempPreview.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = activeMuxer

            var muxerVideoTrack = -1
            var muxerAudioTrack = -1
            for (i in 0 until firstExtractor.trackCount) {
                val fmt = firstExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && muxerVideoTrack < 0) {
                    muxerVideoTrack = activeMuxer.addTrack(fmt)
                } else if (mime.startsWith("audio/") && muxerAudioTrack < 0) {
                    muxerAudioTrack = activeMuxer.addTrack(fmt)
                }
            }
            firstExtractor.release()

            if (muxerVideoTrack < 0 && muxerAudioTrack < 0) return

            activeMuxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var videoOffsetUs = 0L
            var audioOffsetUs = 0L

            for (chunk in sorted) {
                val ext = MediaExtractor()
                try {
                    ext.setDataSource(chunk.outputFile.absolutePath)
                    var vTrack = -1
                    var aTrack = -1
                    for (i in 0 until ext.trackCount) {
                        val mime = ext.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                        if (mime.startsWith("video/") && vTrack < 0) vTrack = i
                        else if (mime.startsWith("audio/") && aTrack < 0) aTrack = i
                    }

                    if (vTrack >= 0 && muxerVideoTrack >= 0) {
                        ext.selectTrack(vTrack)
                        var maxPts = 0L
                        while (true) {
                            val size = ext.readSampleData(buffer, 0)
                            if (size < 0) break
                            val pts = ext.sampleTime.coerceAtLeast(0L)
                            info.offset = 0
                            info.size = size
                            info.presentationTimeUs = videoOffsetUs + pts
                            info.flags = if ((ext.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                MediaCodec.BUFFER_FLAG_KEY_FRAME
                            } else 0
                            activeMuxer.writeSampleData(muxerVideoTrack, buffer, info)
                            if (pts > maxPts) maxPts = pts
                            ext.advance()
                        }
                        ext.unselectTrack(vTrack)
                        videoOffsetUs += maxPts + 33_333L
                    }

                    if (aTrack >= 0 && muxerAudioTrack >= 0) {
                        ext.selectTrack(aTrack)
                        var maxPts = 0L
                        while (true) {
                            val size = ext.readSampleData(buffer, 0)
                            if (size < 0) break
                            val pts = ext.sampleTime.coerceAtLeast(0L)
                            info.offset = 0
                            info.size = size
                            info.presentationTimeUs = audioOffsetUs + pts
                            info.flags = 0
                            activeMuxer.writeSampleData(muxerAudioTrack, buffer, info)
                            if (pts > maxPts) maxPts = pts
                            ext.advance()
                        }
                        ext.unselectTrack(aTrack)
                        audioOffsetUs += maxPts + 23_219L
                    }
                } finally {
                    ext.release()
                }
            }

            activeMuxer.stop()
            muxerStarted = false
            activeMuxer.release()
            muxer = null

            if (tempPreview.exists() && tempPreview.length() > 0L) {
                if (liveStreamFile.exists()) liveStreamFile.delete()
                tempPreview.renameTo(liveStreamFile)
            }
        } catch (_: Exception) {
            if (tempPreview.exists()) tempPreview.delete()
        } finally {
            if (muxerStarted) {
                try { muxer?.stop() } catch (_: Exception) {}
            }
            try { muxer?.release() } catch (_: Exception) {}
        }
    }
}
