package com.talkingtess.avatar.speech

import java.util.Locale

enum class VoiceEngineMode(val label: String) {
    AUTO_NEURAL("Automatic (Kokoro Neural → Android TTS)"),
    KOKORO_NEURAL("Kokoro 82M Neural Voice"),
    ANDROID_TTS("Android System TTS"),
}

enum class KokoroModelTier(val label: String) {
    COMPACT_INT8("Compact INT8"),
    STUDIO_FP32("Studio FP32"),
}

enum class KokoroOnnxProvider(val onnxName: String, val label: String) {
    CPU("cpu", "CPU Multi-Thread"),
    XNNPACK("xnnpack", "XNNPACK Accelerated"),
}

enum class VoiceAccent(val label: String, val lexiconFile: String) {
    US("US English", "lexicon-us-en.txt"),
    UK("British English", "lexicon-gb-en.txt"),
}

data class KokoroModelPackSpec(
    val id: String,
    val tier: KokoroModelTier,
    val displayName: String,
    val subtitle: String,
    val archiveFileName: String,
    val archiveRootDir: String,
    val modelFileName: String,
    val downloadUrl: String,
    val expectedArchiveBytes: Long,
    val extractOverheadBytes: Long,
    val sha256: String,
    val estimatedRuntimeRamMb: Int,
    val recommended: Boolean = false,
)

data class CompanionArchiveSpec(
    val id: String,
    val archiveFileName: String,
    val downloadUrl: String,
    val expectedArchiveBytes: Long,
    val sha256: String,
    val targetFileName: String,
)

data class KokoroVoicePreset(
    val id: String,
    val sid: Int,
    val displayName: String,
    val accent: VoiceAccent,
    val description: String,
    val recommended: Boolean = false,
)

/**
 * Verified Kokoro-82M (Apache-2.0) voice packs & speaker presets for sherpa-onnx v2.0.4.
 * Voice packs download separately into private app storage (filesDir/voices/) and are never bundled in the APK.
 */
object KokoroVoiceCatalog {
    val COMPACT_INT8 = KokoroModelPackSpec(
        id = "kokoro-int8-v1_0",
        tier = KokoroModelTier.COMPACT_INT8,
        displayName = "Kokoro 82M Compact (INT8)",
        subtitle = "Recommended for phones. Fast neural synthesis, natural warmth, ~420 MB RAM.",
        archiveFileName = "kokoro-int8-multi-lang-v1_0.tar.bz2",
        archiveRootDir = "kokoro-int8-multi-lang-v1_0",
        modelFileName = "model.int8.onnx",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2",
        expectedArchiveBytes = 132_353_410L,
        extractOverheadBytes = 210L * 1024L * 1024L,
        sha256 = "72c347230107ef8a31098ec4d468a605244beef5f1ed00db97efa13518800653",
        estimatedRuntimeRamMb = 420,
        recommended = true,
    )

    val STUDIO_FP32 = KokoroModelPackSpec(
        id = "kokoro-fp32-v1_0",
        tier = KokoroModelTier.STUDIO_FP32,
        displayName = "Kokoro 82M Studio (FP32)",
        subtitle = "Full-precision weights for flagship phones (8+ GB RAM). Slightly richer timbre, ~900 MB RAM.",
        archiveFileName = "kokoro-multi-lang-v1_0.tar.bz2",
        archiveRootDir = "kokoro-multi-lang-v1_0",
        modelFileName = "model.onnx",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-multi-lang-v1_0.tar.bz2",
        expectedArchiveBytes = 349_886_476L,
        extractOverheadBytes = 420L * 1024L * 1024L,
        sha256 = "60703707bc05ccd48d60e1eb723f38b07d6e474795a0b6a588d7220400e0f7a4",
        estimatedRuntimeRamMb = 900,
        recommended = false,
    )

    val ENGLISH_TN = CompanionArchiveSpec(
        id = "english-tn",
        archiveFileName = "english-tn.tar.bz2",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/english-tn.tar.bz2",
        expectedArchiveBytes = 359_717L,
        sha256 = "d8155f6f4ce83840b740061691594beff9d2d6513e254c727022152457b8d3d0",
        targetFileName = "english_tn.fst",
    )

    val PACKS: List<KokoroModelPackSpec> = listOf(COMPACT_INT8, STUDIO_FP32)

    // Speaker IDs verified against k2-fsa/sherpa-onnx scripts/kokoro/v1.0/generate_voices_bin.py
    val FEMALE_VOICES: List<KokoroVoicePreset> = listOf(
        KokoroVoicePreset(
            id = "af_heart",
            sid = 3,
            displayName = "Heart",
            accent = VoiceAccent.US,
            description = "Warm, expressive, natural conversational tone",
            recommended = true,
        ),
        KokoroVoicePreset(
            id = "af_bella",
            sid = 2,
            displayName = "Bella",
            accent = VoiceAccent.US,
            description = "Smooth, friendly, and clear",
        ),
        KokoroVoicePreset(
            id = "af_nicole",
            sid = 6,
            displayName = "Nicole",
            accent = VoiceAccent.US,
            description = "Soft, gentle, and relaxed",
        ),
        KokoroVoicePreset(
            id = "af_sarah",
            sid = 9,
            displayName = "Sarah",
            accent = VoiceAccent.US,
            description = "Calm, balanced, and articulate",
        ),
        KokoroVoicePreset(
            id = "af_nova",
            sid = 7,
            displayName = "Nova",
            accent = VoiceAccent.US,
            description = "Bright, upbeat, and energetic",
        ),
        KokoroVoicePreset(
            id = "af_sky",
            sid = 10,
            displayName = "Sky",
            accent = VoiceAccent.US,
            description = "Light, airy, and youthful",
        ),
        KokoroVoicePreset(
            id = "af_aoede",
            sid = 1,
            displayName = "Aoede",
            accent = VoiceAccent.US,
            description = "Warm, melodic, and poised",
        ),
        KokoroVoicePreset(
            id = "bf_emma",
            sid = 21,
            displayName = "Emma",
            accent = VoiceAccent.UK,
            description = "Warm, natural British delivery",
        ),
        KokoroVoicePreset(
            id = "bf_alice",
            sid = 20,
            displayName = "Alice",
            accent = VoiceAccent.UK,
            description = "Crisp, clear British voice",
        ),
        KokoroVoicePreset(
            id = "bf_isabella",
            sid = 22,
            displayName = "Isabella",
            accent = VoiceAccent.UK,
            description = "Gentle, soothing British tone",
        ),
    )

    val DEFAULT_VOICE: KokoroVoicePreset = FEMALE_VOICES.first()

    const val MIN_SPEED = 0.75f
    const val MAX_SPEED = 1.35f
    const val DEFAULT_SPEED = 1.0f

    const val PREVIEW_PHRASE =
        "Hey! It's so nice to finally talk with a natural voice. How is your day going?"

    fun clampSpeed(speed: Float): Float = speed.coerceIn(MIN_SPEED, MAX_SPEED)

    fun findPackById(id: String?): KokoroModelPackSpec =
        PACKS.firstOrNull { it.id == id } ?: COMPACT_INT8

    fun findVoiceById(id: String?): KokoroVoicePreset =
        FEMALE_VOICES.firstOrNull { it.id == id } ?: DEFAULT_VOICE

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }
}
