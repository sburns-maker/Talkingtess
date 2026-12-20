package com.talkingtess.avatar.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.talkingtess.avatar.llm.DeviceResourceSnapshot
import com.talkingtess.avatar.speech.KokoroModelPackSpec
import com.talkingtess.avatar.speech.KokoroVoiceCatalog
import com.talkingtess.avatar.speech.KokoroVoicePreset
import com.talkingtess.avatar.speech.VoiceAccent
import com.talkingtess.avatar.speech.VoiceDownloadState
import com.talkingtess.avatar.speech.VoiceDownloadStatus
import com.talkingtess.avatar.speech.VoiceEngineMode
import java.util.Locale

private val VoiceTeal = Color(0xFF8BC4C9)
private val VoiceAmber = Color(0xFFE6C27A)
private val VoiceRose = Color(0xFFE07A82)
private val VoiceGreen = Color(0xFF7BE0A3)
private val VoiceTextPrimary = Color(0xFFF3F6F9)
private val VoiceTextSecondary = Color(0xFFB5C2CE)
private val VoiceBorder = Color(0x38FFFFFF)

@Composable
fun VoiceManagerSheet(
    engineMode: VoiceEngineMode,
    selectedPackId: String,
    selectedVoiceId: String,
    speechSpeed: Float,
    downloadStates: Map<String, VoiceDownloadState>,
    totalStorageBytes: Long,
    deviceSnapshot: DeviceResourceSnapshot,
    onSelectEngineMode: (VoiceEngineMode) -> Unit,
    onSelectPack: (String) -> Unit,
    onSelectVoice: (String) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onPreviewVoice: (String) -> Unit,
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
        Text("Natural Voice Manager (Kokoro 82M)", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = VoiceTextPrimary)
        Text(
            "Offline neural speech powered by Kokoro 82M (Apache-2.0) and sherpa-onnx (Apache-2.0). Voice packs download separately with SHA-256 verification. Android TTS remains available as fallback.",
            fontSize = 12.sp,
            color = VoiceTextSecondary,
        )

        // Engine selector
        Text("Voice Engine", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = VoiceTextPrimary)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            VoiceEngineMode.entries.forEach { mode ->
                FilterChip(
                    selected = engineMode == mode,
                    onClick = { onSelectEngineMode(mode) },
                    label = { Text(mode.label, fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = VoiceTeal.copy(alpha = 0.25f),
                        selectedLabelColor = VoiceTeal,
                        labelColor = VoiceTextPrimary,
                    ),
                )
            }
        }

        // Storage & RAM header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF0E141C))
                .border(1.dp, VoiceBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "RAM Free: ${deviceSnapshot.availableRamMb} / ${deviceSnapshot.totalRamMb} MB",
                fontSize = 11.sp,
                color = VoiceTextSecondary,
            )
            Text(
                text = "Voices: ${KokoroVoiceCatalog.formatBytes(totalStorageBytes)}",
                fontSize = 11.sp,
                color = VoiceTeal,
                fontWeight = FontWeight.Medium,
            )
        }

        // Downloadable voice model packs
        Text("Voice Model Packs", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = VoiceTextPrimary)
        KokoroVoiceCatalog.PACKS.forEach { spec ->
            val state = downloadStates[spec.id] ?: VoiceDownloadState(
                packId = spec.id,
                totalBytes = spec.expectedArchiveBytes,
            )
            VoicePackCard(
                spec = spec,
                state = state,
                isSelected = selectedPackId == spec.id,
                onSelect = { onSelectPack(spec.id) },
                onStartOrResume = { onStartOrResume(spec.id) },
                onPause = { onPause(spec.id) },
                onDelete = { onDelete(spec.id) },
            )
        }

        HorizontalDivider(color = VoiceBorder)

        // Speaking Speed Slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Speaking Speed: ${String.format(Locale.US, "%.2fx", speechSpeed)}",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = VoiceTextPrimary,
            )
            OutlinedButton(
                onClick = { onSpeedChange(KokoroVoiceCatalog.DEFAULT_SPEED) },
                enabled = kotlin.math.abs(speechSpeed - KokoroVoiceCatalog.DEFAULT_SPEED) > 0.01f,
            ) {
                Text("Reset 1.0x", fontSize = 11.sp, color = VoiceTextPrimary)
            }
        }
        Slider(
            value = speechSpeed,
            onValueChange = onSpeedChange,
            valueRange = KokoroVoiceCatalog.MIN_SPEED..KokoroVoiceCatalog.MAX_SPEED,
            colors = SliderDefaults.colors(
                thumbColor = VoiceTeal,
                activeTrackColor = VoiceTeal,
                inactiveTrackColor = Color(0xFF283546),
            ),
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("0.75x (Relaxed)", fontSize = 10.sp, color = VoiceTextSecondary)
            Text("1.35x (Brisk)", fontSize = 10.sp, color = VoiceTextSecondary)
        }

        Button(
            onClick = { onPreviewVoice(selectedVoiceId) },
            colors = ButtonDefaults.buttonColors(containerColor = VoiceTeal, contentColor = Color(0xFF0E1D21)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Preview Selected Voice (${KokoroVoiceCatalog.findVoiceById(selectedVoiceId).displayName})")
        }

        HorizontalDivider(color = VoiceBorder)

        // Female Voice Presets (US & UK)
        Text("Female Voices (10 presets · instant switch)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = VoiceTextPrimary)
        listOf(VoiceAccent.US, VoiceAccent.UK).forEach { accent ->
            Text(accent.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = VoiceTeal)
            KokoroVoiceCatalog.FEMALE_VOICES.filter { it.accent == accent }.forEach { preset ->
                VoicePresetRow(
                    preset = preset,
                    selected = selectedVoiceId == preset.id,
                    onSelect = { onSelectVoice(preset.id) },
                    onPreview = {
                        onSelectVoice(preset.id)
                        onPreviewVoice(preset.id)
                    },
                )
            }
        }

        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun VoicePackCard(
    spec: KokoroModelPackSpec,
    state: VoiceDownloadState,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onStartOrResume: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
) {
    val borderColor = if (isSelected && state.status == VoiceDownloadStatus.READY) VoiceTeal else VoiceBorder
    Surface(
        color = Color(0xFF1F2A38),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(14.dp)),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(spec.displayName, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = VoiceTextPrimary)
                        if (spec.recommended) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(VoiceTeal.copy(alpha = 0.22f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text("Recommended", fontSize = 10.sp, color = VoiceTeal, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    Text(
                        "${KokoroVoiceCatalog.formatBytes(spec.expectedArchiveBytes)} download · ~${spec.estimatedRuntimeRamMb} MB RAM",
                        fontSize = 11.sp,
                        color = VoiceTextSecondary,
                    )
                }
                if (state.status == VoiceDownloadStatus.READY && state.verifiedSha256) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = "Verified", tint = VoiceGreen, modifier = Modifier.size(20.dp))
                }
            }

            Text(spec.subtitle, fontSize = 12.sp, color = VoiceTextSecondary)

            when (state.status) {
                VoiceDownloadStatus.DOWNLOADING, VoiceDownloadStatus.PAUSED, VoiceDownloadStatus.VERIFYING, VoiceDownloadStatus.EXTRACTING -> {
                    LinearProgressIndicator(
                        progress = { if (state.status == VoiceDownloadStatus.EXTRACTING) 1f else state.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = if (state.status == VoiceDownloadStatus.VERIFYING || state.status == VoiceDownloadStatus.EXTRACTING) VoiceAmber else VoiceTeal,
                        trackColor = Color(0xFF0E141C),
                    )
                    val pct = (state.progress * 100f).toInt()
                    val msg = when (state.status) {
                        VoiceDownloadStatus.VERIFYING -> "Verifying SHA-256 checksum…"
                        VoiceDownloadStatus.EXTRACTING -> "Extracting neural voice files…"
                        VoiceDownloadStatus.PAUSED -> "Paused · ${KokoroVoiceCatalog.formatBytes(state.bytesDownloaded)} / ${KokoroVoiceCatalog.formatBytes(state.totalBytes)} ($pct%)"
                        else -> {
                            val speed = if (state.bytesPerSecond > 0L) " · ${KokoroVoiceCatalog.formatBytes(state.bytesPerSecond)}/s" else ""
                            val eta = state.etaSeconds?.let { " · ETA ${formatVoiceEta(it)}" } ?: ""
                            "${KokoroVoiceCatalog.formatBytes(state.bytesDownloaded)} / ${KokoroVoiceCatalog.formatBytes(state.totalBytes)} ($pct%)$speed$eta"
                        }
                    }
                    Text(msg, fontSize = 11.sp, color = VoiceTextSecondary)
                }
                VoiceDownloadStatus.READY -> {
                    val tnLabel = if (state.hasEnglishTn) " · English TN ready" else ""
                    Text(
                        text = if (isSelected) "Active · SHA-256 verified$tnLabel" else "Ready · SHA-256 verified$tnLabel",
                        fontSize = 11.sp,
                        color = if (isSelected) VoiceTeal else VoiceGreen,
                    )
                }
                VoiceDownloadStatus.FAILED -> {
                    Text(state.error ?: "Download failed", fontSize = 11.sp, color = VoiceRose)
                }
                VoiceDownloadStatus.NOT_DOWNLOADED -> Unit
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when (state.status) {
                    VoiceDownloadStatus.NOT_DOWNLOADED, VoiceDownloadStatus.FAILED -> {
                        Button(
                            onClick = onStartOrResume,
                            colors = ButtonDefaults.buttonColors(containerColor = VoiceTeal, contentColor = Color(0xFF0E1D21)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.status == VoiceDownloadStatus.FAILED) "Retry Download" else "Download")
                        }
                    }
                    VoiceDownloadStatus.DOWNLOADING -> {
                        OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp), tint = VoiceTextPrimary)
                            Spacer(Modifier.width(6.dp))
                            Text("Pause", color = VoiceTextPrimary)
                        }
                    }
                    VoiceDownloadStatus.PAUSED -> {
                        Button(
                            onClick = onStartOrResume,
                            colors = ButtonDefaults.buttonColors(containerColor = VoiceTeal, contentColor = Color(0xFF0E1D21)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Resume")
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete partial", tint = VoiceRose)
                        }
                    }
                    VoiceDownloadStatus.VERIFYING, VoiceDownloadStatus.EXTRACTING -> {
                        OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.weight(1f)) {
                            Text("Preparing…", color = VoiceTextSecondary)
                        }
                    }
                    VoiceDownloadStatus.READY -> {
                        if (isSelected) {
                            OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.weight(1f)) {
                                Text("Active Pack", color = VoiceTeal)
                            }
                        } else {
                            Button(
                                onClick = onSelect,
                                colors = ButtonDefaults.buttonColors(containerColor = VoiceTeal, contentColor = Color(0xFF0E1D21)),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Use This Pack")
                            }
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete voice pack", tint = VoiceRose)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoicePresetRow(
    preset: KokoroVoicePreset,
    selected: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit,
) {
    Surface(
        color = if (selected) VoiceTeal.copy(alpha = 0.16f) else Color(0xFF1F2A38),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (selected) VoiceTeal else VoiceBorder, RoundedCornerShape(12.dp))
            .clickable(onClick = onSelect),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = preset.displayName,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) VoiceTeal else VoiceTextPrimary,
                    )
                    if (preset.recommended) {
                        Text("Default", fontSize = 10.sp, color = VoiceTeal)
                    }
                }
                Text(preset.description, fontSize = 11.sp, color = VoiceTextSecondary)
            }
            IconButton(onClick = onPreview, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Rounded.VolumeUp,
                    contentDescription = "Preview ${preset.displayName}",
                    tint = VoiceTeal,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

private fun formatVoiceEta(seconds: Long): String {
    if (seconds < 60L) return "${seconds}s"
    return "${seconds / 60L}m ${seconds % 60L}s"
}
