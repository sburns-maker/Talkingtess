package com.talkingtess.avatar.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.talkingtess.avatar.llm.DeviceResourceSnapshot
import com.talkingtess.avatar.llm.LlmPerformanceStats
import com.talkingtess.avatar.llm.LocalLlmStatus
import com.talkingtess.avatar.llm.LocalModelCatalog
import com.talkingtess.avatar.llm.LocalModelSpec
import com.talkingtess.avatar.llm.ModelDownloadState
import com.talkingtess.avatar.llm.ModelDownloadStatus
import java.util.Locale

private val SheetAccentTeal = Color(0xFF8BC4C9)
private val SheetAccentAmber = Color(0xFFE6C27A)
private val SheetAccentRose = Color(0xFFE07A82)
private val SheetAccentGreen = Color(0xFF7BE0A3)
private val SheetTextPrimary = Color(0xFFF3F6F9)
private val SheetTextSecondary = Color(0xFFB5C2CE)
private val SheetBorder = Color(0x38FFFFFF)

@Composable
fun ModelManagerSheet(
    selectedModelId: String,
    downloadStates: Map<String, ModelDownloadState>,
    totalStorageBytes: Long,
    deviceSnapshot: DeviceResourceSnapshot,
    onSelectModel: (String) -> Unit,
    onStartOrResume: (String) -> Unit,
    onPause: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("On-Device Model Manager", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = SheetTextPrimary)
        Text(
            "Models download separately into private app storage and run 100% locally on CPU via llama.cpp. No paid APIs, no server, and reasoning mode is disabled for natural live conversation.",
            fontSize = 12.sp,
            color = SheetTextSecondary,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF0E141C))
                .border(1.dp, SheetBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Device RAM: ${deviceSnapshot.availableRamMb} / ${deviceSnapshot.totalRamMb} MB free",
                fontSize = 11.sp,
                color = SheetTextSecondary,
            )
            Text(
                text = "Used: ${LocalModelCatalog.formatBytes(totalStorageBytes)}",
                fontSize = 11.sp,
                color = SheetAccentTeal,
                fontWeight = FontWeight.Medium,
            )
        }

        LocalModelCatalog.ALL.forEach { spec ->
            val state = downloadStates[spec.id] ?: ModelDownloadState(
                modelId = spec.id,
                totalBytes = spec.expectedSizeBytes,
            )
            ModelCatalogCard(
                spec = spec,
                state = state,
                isSelected = selectedModelId == spec.id,
                deviceRamMb = deviceSnapshot.totalRamMb,
                onSelect = { onSelectModel(spec.id) },
                onStartOrResume = { onStartOrResume(spec.id) },
                onPause = { onPause(spec.id) },
                onDelete = { onDelete(spec.id) },
            )
        }

        Text(
            text = "All downloads are verified with SHA-256 before activation. Corrupt or partial downloads are never loaded.",
            fontSize = 11.sp,
            color = SheetTextSecondary,
        )
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun ModelCatalogCard(
    spec: LocalModelSpec,
    state: ModelDownloadState,
    isSelected: Boolean,
    deviceRamMb: Long,
    onSelect: () -> Unit,
    onStartOrResume: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
) {
    val borderColor = if (isSelected && state.status == ModelDownloadStatus.READY) {
        SheetAccentTeal
    } else {
        SheetBorder
    }
    val lowRam = deviceRamMb > 0L && (deviceRamMb / 1024.0 + 0.6) < spec.minRecommendedRamGb

    Surface(
        color = Color(0xFF1F2A38),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(14.dp)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "${spec.tier.label} · ${spec.displayName}",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SheetTextPrimary,
                        )
                        if (spec.recommended) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(SheetAccentTeal.copy(alpha = 0.22f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text("Recommended", fontSize = 10.sp, color = SheetAccentTeal, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    Text(
                        text = "${spec.quantization} · ${LocalModelCatalog.formatBytes(spec.expectedSizeBytes)} · ${spec.minRecommendedRamGb} GB+ RAM",
                        fontSize = 11.sp,
                        color = if (lowRam) SheetAccentAmber else SheetTextSecondary,
                    )
                }
                if (state.status == ModelDownloadStatus.READY && state.verifiedSha256) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "SHA-256 Verified",
                        tint = SheetAccentGreen,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Text(spec.subtitle, fontSize = 12.sp, color = SheetTextSecondary)

            if (lowRam) {
                Text(
                    text = "Heads up: this device may feel tight on memory with ${spec.displayName}.",
                    fontSize = 11.sp,
                    color = SheetAccentAmber,
                )
            }

            when (state.status) {
                ModelDownloadStatus.DOWNLOADING, ModelDownloadStatus.PAUSED, ModelDownloadStatus.VERIFYING -> {
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = if (state.status == ModelDownloadStatus.VERIFYING) SheetAccentAmber else SheetAccentTeal,
                        trackColor = Color(0xFF0E141C),
                    )
                    val pct = (state.progress * 100f).toInt()
                    val statusLine = when (state.status) {
                        ModelDownloadStatus.VERIFYING -> "Verifying SHA-256 checksum…"
                        ModelDownloadStatus.PAUSED -> "Paused · ${LocalModelCatalog.formatBytes(state.bytesDownloaded)} / ${LocalModelCatalog.formatBytes(state.totalBytes)} ($pct%)"
                        else -> {
                            val speed = if (state.bytesPerSecond > 0L) " · ${LocalModelCatalog.formatBytes(state.bytesPerSecond)}/s" else ""
                            val eta = state.etaSeconds?.let { " · ETA ${formatEta(it)}" } ?: ""
                            "${LocalModelCatalog.formatBytes(state.bytesDownloaded)} / ${LocalModelCatalog.formatBytes(state.totalBytes)} ($pct%)$speed$eta"
                        }
                    }
                    Text(statusLine, fontSize = 11.sp, color = SheetTextSecondary)
                }
                ModelDownloadStatus.READY -> {
                    Text(
                        text = if (isSelected) "Active · SHA-256 verified (${spec.sourceRepo})" else "Ready · SHA-256 verified (${spec.sourceRepo})",
                        fontSize = 11.sp,
                        color = if (isSelected) SheetAccentTeal else SheetAccentGreen,
                    )
                }
                ModelDownloadStatus.FAILED -> {
                    Text(
                        text = state.error ?: "Download failed",
                        fontSize = 11.sp,
                        color = SheetAccentRose,
                    )
                }
                ModelDownloadStatus.NOT_DOWNLOADED -> Unit
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (state.status) {
                    ModelDownloadStatus.NOT_DOWNLOADED, ModelDownloadStatus.FAILED -> {
                        Button(
                            onClick = onStartOrResume,
                            colors = ButtonDefaults.buttonColors(containerColor = SheetAccentTeal, contentColor = Color(0xFF0E1D21)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.status == ModelDownloadStatus.FAILED) "Retry Download" else "Download")
                        }
                    }
                    ModelDownloadStatus.DOWNLOADING -> {
                        OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp), tint = SheetTextPrimary)
                            Spacer(Modifier.width(6.dp))
                            Text("Pause", color = SheetTextPrimary)
                        }
                    }
                    ModelDownloadStatus.PAUSED -> {
                        Button(
                            onClick = onStartOrResume,
                            colors = ButtonDefaults.buttonColors(containerColor = SheetAccentTeal, contentColor = Color(0xFF0E1D21)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Resume")
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete partial file", tint = SheetAccentRose)
                        }
                    }
                    ModelDownloadStatus.VERIFYING -> {
                        OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.weight(1f)) {
                            Text("Verifying…", color = SheetTextSecondary)
                        }
                    }
                    ModelDownloadStatus.READY -> {
                        if (isSelected) {
                            OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.weight(1f)) {
                                Text("Active Model", color = SheetAccentTeal)
                            }
                        } else {
                            Button(
                                onClick = onSelect,
                                colors = ButtonDefaults.buttonColors(containerColor = SheetAccentTeal, contentColor = Color(0xFF0E1D21)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Use This Model")
                            }
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete model", tint = SheetAccentRose)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PerformanceDiagnosticsSection(
    stats: LlmPerformanceStats,
    deviceSnapshot: DeviceResourceSnapshot,
    onUnloadModel: () -> Unit,
    voiceStats: com.talkingtess.avatar.speech.NeuralTtsStats? = null,
    onUnloadVoiceModel: (() -> Unit)? = null,
    latencySummary: com.talkingtess.avatar.diagnostics.LatencySummary? = null,
) {
    HorizontalDivider(color = SheetBorder)
    Text("On-Device Performance Diagnostics", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = SheetTextPrimary)

    val statusText = when (stats.status) {
        LocalLlmStatus.NO_MODEL -> "No model downloaded"
        LocalLlmStatus.READY_TO_LOAD -> "Downloaded (loads on demand)"
        LocalLlmStatus.LOADING -> "Loading weights…"
        LocalLlmStatus.READY -> "Loaded & idle"
        LocalLlmStatus.GENERATING -> "Generating response…"
        LocalLlmStatus.UNAVAILABLE -> "Native runtime unavailable"
        LocalLlmStatus.ERROR -> "Error"
    }

    val lines = buildString {
        appendLine("LLM: ${stats.activeModelName} ($statusText)")
        appendLine("Context: ${stats.contextUsed} / ${stats.contextLimit} tokens")
        appendLine("CPU Threads: ${if (stats.activeThreads > 0) stats.activeThreads else deviceSnapshot.recommendedThreads} / ${deviceSnapshot.cpuCores} cores · Thermal: ${deviceSnapshot.thermalStatusLabel}")
        appendLine("RAM Free: ${deviceSnapshot.availableRamMb} / ${deviceSnapshot.totalRamMb} MB (Java ${deviceSnapshot.appJavaHeapMb} MB · Native ${deviceSnapshot.appNativeHeapMb} MB)")
        if (stats.generatedTokens > 0 || stats.promptTokens > 0) {
            appendLine(
                String.format(
                    Locale.US,
                    "LLM Turn: TTFT %.0f ms · %.1f tok/s · Prompt %d (cached %d) · Gen %d",
                    stats.ttftMs,
                    stats.tokensPerSec,
                    stats.promptTokens,
                    stats.cachedPrefixTokens,
                    stats.generatedTokens,
                )
            )
        }
        if (stats.loadTimeMs > 0L) {
            appendLine("LLM Load Time: ${stats.loadTimeMs} ms")
        }
        if (stats.backendInfo.isNotBlank()) {
            appendLine("LLM Backend: ${stats.backendInfo}")
        }
        if (voiceStats != null) {
            val vStatus = when (voiceStats.status) {
                com.talkingtess.avatar.speech.NeuralTtsStatus.NO_MODEL -> "Not downloaded (Android TTS fallback)"
                com.talkingtess.avatar.speech.NeuralTtsStatus.READY_TO_LOAD -> "Downloaded (loads on demand)"
                com.talkingtess.avatar.speech.NeuralTtsStatus.LOADING -> "Loading…"
                com.talkingtess.avatar.speech.NeuralTtsStatus.READY -> "Loaded & ready"
                com.talkingtess.avatar.speech.NeuralTtsStatus.SYNTHESIZING -> "Synthesizing…"
                com.talkingtess.avatar.speech.NeuralTtsStatus.UNAVAILABLE -> "Native runtime unavailable"
                com.talkingtess.avatar.speech.NeuralTtsStatus.ERROR -> "Error"
            }
            appendLine("Voice: ${voiceStats.activeVoiceName} ($vStatus)")
            if (voiceStats.lastSynthMs > 0L) {
                appendLine(
                    String.format(
                        Locale.US,
                        "Voice Last: %d ms synth · %.2fs audio · RTF %.2f · %d threads · %d Hz",
                        voiceStats.lastSynthMs,
                        voiceStats.lastAudioSec,
                        voiceStats.lastRtf,
                        voiceStats.activeThreads,
                        voiceStats.sampleRate,
                    )
                )
            }
        }
        latencySummary?.latest?.let { m ->
            appendLine(
                String.format(
                    Locale.US,
                    "Latency [%s%s]: E2E %dms · EOS %dms · ASR %dms · Face %dms",
                    m.tier.label,
                    if (m.cacheHit) " cache" else "",
                    m.userSpeechEndToFirstAudioMs,
                    m.eosDetectionMs,
                    m.asrCompletionMs,
                    m.facialReactionMs,
                )
            )
            appendLine(
                String.format(
                    Locale.US,
                    "Pipeline: TTFT %dms · Phrase %dms · TTS %dms · %.1f tok/s",
                    m.llmTtftMs,
                    m.firstPhraseReadyMs,
                    m.ttsSynthesisMs,
                    m.llmTokensPerSec,
                )
            )
            latencySummary.byTier.values.forEach { ts ->
                appendLine(
                    String.format(
                        Locale.US,
                        "Tier %s (%d): p50=%dms avg=%dms ttft=%dms tts=%dms",
                        ts.tier.label,
                        ts.count,
                        ts.p50FirstAudioMs,
                        ts.meanFirstAudioMs,
                        ts.meanTtftMs,
                        ts.meanTtsSynthMs,
                    )
                )
            }
        }
        if (!stats.lastError.isNullOrBlank()) {
            append("LLM Error: ${stats.lastError}")
        } else if (!voiceStats?.lastError.isNullOrBlank()) {
            append("Voice Error: ${voiceStats?.lastError}")
        }
    }.trimEnd()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0E141C))
            .border(1.dp, SheetBorder, RoundedCornerShape(10.dp))
            .padding(10.dp),
    ) {
        Text(
            text = lines,
            color = SheetTextSecondary,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            fontFamily = FontFamily.Monospace,
        )
    }

    if (stats.status == LocalLlmStatus.READY || stats.status == LocalLlmStatus.READY_TO_LOAD) {
        OutlinedButton(onClick = onUnloadModel, modifier = Modifier.fillMaxWidth()) {
            Text("Unload AI Model to Free RAM", color = SheetTextPrimary, fontSize = 12.sp)
        }
    }
    if (onUnloadVoiceModel != null &&
        (voiceStats?.status == com.talkingtess.avatar.speech.NeuralTtsStatus.READY)
    ) {
        OutlinedButton(onClick = onUnloadVoiceModel, modifier = Modifier.fillMaxWidth()) {
            Text("Unload Voice Model to Free RAM", color = SheetTextPrimary, fontSize = 12.sp)
        }
    }
}

private fun formatEta(seconds: Long): String {
    if (seconds < 60L) return "${seconds}s"
    val mins = seconds / 60L
    val rem = seconds % 60L
    return "${mins}m ${rem}s"
}
