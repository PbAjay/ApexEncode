package com.zyggor.apexencode

enum class TargetCodec(val shortLabel: String, val label: String, val mimeType: String, val containerExt: String) {
    AV1("AV1", "AV1 (Peak Low-Size Efficiency)", "video/av01", "mp4"),
    HEVC("HEVC", "HEVC / H.265 (High Efficiency)", "video/hevc", "mp4"),
    VP9("VP9", "VP9 (Open High Efficiency)", "video/x-vnd.on2.vp9", "webm"),
    AVI_LEGACY("AVI", "AVI Container Profile", "video/hevc", "avi")
}

enum class AudioMode(val shortLabel: String, val label: String, val bitrateKbps: Int, val passThrough: Boolean) {
    OPUS_ULTRA("Opus 192k", "Opus Peak Clarity (192 kbps)", 192, false),
    OPUS_COMPACT("Opus 128k", "Opus Ultra-Lean (128 kbps)", 128, false),
    PASS_THROUGH("Pass-Through", "Original Audio Pass-Through", 0, true)
}

/**
 * Locked "APEX ARCHIVAL" preset:
 * Configured for peak perceptual fidelity at ultra-low target bitrates
 * with chunked checkpoints and live partial playback starting at ~1%.
 */
data class ApexArchivalProfile(
    val profileName: String = "APEX ARCHIVAL (LOCKED)",
    val codec: TargetCodec = TargetCodec.AV1,
    val audioMode: AudioMode = AudioMode.OPUS_ULTRA,
    val chunkDurationMs: Long = 10_000L,
    val targetVideoBitrateBps: Int = 2_200_000,
    val grainSynthesisStrength: Float = 0.35f,
    val maxSafeTempCelsius: Float = 42.0f,
    val workerThreadCount: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
)
