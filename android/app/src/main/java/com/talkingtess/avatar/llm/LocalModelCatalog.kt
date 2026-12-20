package com.talkingtess.avatar.llm

/**
 * Verified Qwen3 GGUF model catalog downloaded on-demand to private app storage (filesDir/models/).
 * Models are never bundled in the APK.
 */
enum class ModelTier(val label: String) {
    LITE("Lite"),
    STANDARD("Standard"),
    ADVANCED("Advanced"),
}

data class LocalModelSpec(
    val id: String,
    val tier: ModelTier,
    val displayName: String,
    val subtitle: String,
    val quantization: String,
    val fileName: String,
    val downloadUrl: String,
    val sourceRepo: String,
    val expectedSizeBytes: Long,
    val sha256: String,
    val minRecommendedRamGb: Int,
    val estimatedRuntimeRamMb: Int,
    val recommended: Boolean = false,
)

object LocalModelCatalog {
    val LITE = LocalModelSpec(
        id = "qwen3-0.6b-q4km",
        tier = ModelTier.LITE,
        displayName = "Qwen3 0.6B",
        subtitle = "Fastest startup & lowest memory. Ideal for older phones or battery saving.",
        quantization = "Q4_K_M",
        fileName = "Qwen3-0.6B-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf",
        sourceRepo = "unsloth/Qwen3-0.6B-GGUF",
        expectedSizeBytes = 396_705_472L,
        sha256 = "ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a",
        minRecommendedRamGb = 4,
        estimatedRuntimeRamMb = 720,
        recommended = false,
    )

    val STANDARD = LocalModelSpec(
        id = "qwen3-1.7b-q4km",
        tier = ModelTier.STANDARD,
        displayName = "Qwen3 1.7B",
        subtitle = "Best balance of warmth, memory recall, and speed for daily conversation.",
        quantization = "Q4_K_M",
        fileName = "Qwen3-1.7B-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf",
        sourceRepo = "unsloth/Qwen3-1.7B-GGUF",
        expectedSizeBytes = 1_107_409_472L,
        sha256 = "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897",
        minRecommendedRamGb = 6,
        estimatedRuntimeRamMb = 1_650,
        recommended = true,
    )

    val ADVANCED = LocalModelSpec(
        id = "qwen3-4b-q4km",
        tier = ModelTier.ADVANCED,
        displayName = "Qwen3 4B",
        subtitle = "Highest conversational depth. Best on flagship devices with 8–12 GB RAM.",
        quantization = "Q4_K_M",
        fileName = "Qwen3-4B-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/Qwen/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_K_M.gguf",
        sourceRepo = "Qwen/Qwen3-4B-GGUF",
        expectedSizeBytes = 2_497_280_256L,
        sha256 = "7485fe6f11af29433bc51cab58009521f205840f5b4ae3a32fa7f92e8534fdf5",
        minRecommendedRamGb = 8,
        estimatedRuntimeRamMb = 3_300,
        recommended = false,
    )

    val ALL: List<LocalModelSpec> = listOf(LITE, STANDARD, ADVANCED)

    fun findById(id: String?): LocalModelSpec {
        return ALL.firstOrNull { it.id == id } ?: STANDARD
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(java.util.Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(java.util.Locale.US, "%.2f GB", gb)
    }
}
