package com.talkingtess.avatar.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.talkingtess.avatar.TessViewModel
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.hardware.ActuatorConnectionState
import com.talkingtess.avatar.hardware.BleDeviceCandidate
import com.talkingtess.avatar.llm.ComputeBackendMode
import com.talkingtess.avatar.llm.GpuBenchmarkRow
import com.talkingtess.avatar.memory.BackendMode
import com.talkingtess.avatar.memory.PersonalityPreset
import com.talkingtess.avatar.speech.KokoroOnnxProvider
import com.talkingtess.avatar.speech.KokoroVoiceCatalog
import java.util.Locale
import kotlin.math.roundToInt

private val SheetCyan = Color(0xFF64F2DE)
private val SheetAmber = Color(0xFFFFCF70)
private val SheetRose = Color(0xFFFF9A9E)
private val SheetCardBg = Color(0xFF0E1722)
private val SheetCardBorder = Color(0x3364F2DE)
private val SheetText = Color(0xFFEAF7F5)
private val SheetMuted = Color(0xFF9EB5BC)

@Composable
fun ChatAndHistorySheet(
    viewModel: TessViewModel,
    onDismiss: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    var input by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Conversation", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = SheetText)
            Row {
                TextButton(onClick = { viewModel.clearHistory() }) { Text("Clear") }
                TextButton(onClick = onDismiss) { Text("Done") }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("Type a message to Tess…", fontSize = 13.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    val trimmed = input.trim()
                    if (trimmed.isNotEmpty()) {
                        viewModel.sendMessage(trimmed)
                        input = ""
                    }
                },
            ) { Text("Send") }
        }
        HorizontalDivider(color = SheetCardBorder)
        if (state.history.isEmpty()) {
            Text("No messages yet. Say hi or type above!", fontSize = 12.sp, color = SheetMuted)
        } else {
            state.history.takeLast(30).reversed().forEach { msg ->
                val isUser = msg.role == "user"
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isUser) Color(0xFF142433) else SheetCardBg)
                        .border(1.dp, if (isUser) Color(0x3370B5FF) else SheetCardBorder, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                ) {
                    Text(
                        if (isUser) "You" else "Tess",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isUser) Color(0xFF8CC4FF) else SheetCyan,
                    )
                    Text(msg.content, fontSize = 13.sp, color = SheetText)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
fun MemoryNotesSheet(
    viewModel: TessViewModel,
    onDismiss: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    var noteDraft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Memory Facts (${state.notes.size}/40)", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = SheetText)
            TextButton(onClick = onDismiss) { Text("Done") }
        }
        Text(
            "Stored locally in SQLite on this device. Tess uses these facts as context without sending them to any mandatory server.",
            fontSize = 12.sp,
            color = SheetMuted,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = noteDraft,
                onValueChange = { noteDraft = it },
                placeholder = { Text("e.g., My dog's name is Barnaby", fontSize = 13.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    val trimmed = noteDraft.trim()
                    if (trimmed.isNotEmpty()) {
                        viewModel.addMemoryNote(trimmed)
                        noteDraft = ""
                    }
                },
            ) { Text("Save") }
        }
        if (state.notes.isEmpty()) {
            Text("No saved memories yet.", fontSize = 12.sp, color = SheetMuted)
        } else {
            state.notes.forEach { note ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SheetCardBg)
                        .border(1.dp, SheetCardBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(note.text, fontSize = 13.sp, color = SheetText, modifier = Modifier.weight(1f))
                    TextButton(onClick = { viewModel.removeMemoryNote(note.id) }) {
                        Text("Remove", color = SheetRose, fontSize = 12.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

/**
 * Unified Mini Tess v2.8.0 settings & diagnostics sheet.
 * Controls bind DIRECTLY to live `state.settings` via `viewModel.updateSettings(...)` —
 * eliminating stale `draft` copies that previously caused voice/speed edits to revert.
 */
@Composable
fun RobotSettingsAndDiagnosticsSheet(
    viewModel: TessViewModel,
    onOpenModelManager: () -> Unit,
    onOpenVoiceManager: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    cameraGranted: Boolean,
    onDismiss: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val s = state.settings
    val llmStats by viewModel.llmStats.collectAsState()
    val gpuProbe by viewModel.gpuProbe.collectAsState()
    val benchRows by viewModel.gpuBenchmarkResults.collectAsState()
    val benchRunning by viewModel.gpuBenchmarkRunning.collectAsState()
    val ttsStats by viewModel.neuralTtsStats.collectAsState()
    val activeVoice by viewModel.activeVoiceState.collectAsState()
    val offlineListening by viewModel.speechController.offlineListening.state.collectAsState()
    val latencySummary by viewModel.latencySummary.collectAsState()
    val reflexProgress by viewModel.reflexCacheProgress.collectAsState()
    val cloudUsage by viewModel.cloudUsage.collectAsState()
    val bleState by viewModel.bleState.collectAsState()
    val bleStatus by viewModel.bleStatusText.collectAsState()
    val bleDevices by viewModel.bleDevices.collectAsState()
    val bleAck by viewModel.bleLastAck.collectAsState()
    val faceTrack by viewModel.trackedFace.collectAsState()
    val devSnap = remember(state.phase, llmStats.status, ttsStats.status) { viewModel.deviceSnapshot() }

    var apiKeyDraft by remember { mutableStateOf("") }
    var macDraft by remember(s.esp32DeviceAddress) { mutableStateOf(s.esp32DeviceAddress) }
    var showCrashLog by remember { mutableStateOf(false) }

    val blePermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)
        }
    }
    var pendingBleAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val blePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) {
            pendingBleAction?.invoke()
        }
        pendingBleAction = null
    }
    val withBlePerm: (() -> Unit) -> Unit = { action ->
        val ok = viewModel.bleTransport.hasScanPermission() && viewModel.bleTransport.hasConnectPermission()
        if (ok) action() else {
            pendingBleAction = action
            blePermLauncher.launch(blePermissions)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("Mini Tess v2.8.0 Settings", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = SheetText)
                Text("Device: ${viewModel.deviceProfile.displayName} · Robot Face Only", fontSize = 11.sp, color = SheetMuted)
            }
            TextButton(onClick = onDismiss) { Text("Done") }
        }

        // ---- 1. AI & Hardware Acceleration ----
        SettingsSectionCard("1. AI & Hardware Acceleration") {
            Text("Intelligence Mode", fontSize = 12.sp, color = SheetMuted)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BackendMode.entries.forEach { mode ->
                    FilterChip(
                        selected = s.backendMode == mode,
                        onClick = { viewModel.updateSettings(s.copy(backendMode = mode)) },
                        label = { Text(mode.label, fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            OutlinedButton(onClick = onOpenModelManager, modifier = Modifier.fillMaxWidth()) {
                Text("Open Model Manager (${state.sourceLabel})")
            }

            HorizontalDivider(color = SheetCardBorder)
            Text("llama.cpp Compute Backend", fontSize = 12.sp, color = SheetMuted)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ComputeBackendMode.entries.forEach { bm ->
                    FilterChip(
                        selected = s.computeBackendMode == bm,
                        onClick = { viewModel.updateSettings(s.copy(computeBackendMode = bm)) },
                        label = { Text(bm.label, fontSize = 11.sp) },
                    )
                }
            }
            Text(
                text = if (gpuProbe.gpuAvailable) {
                    "GPU detected: ${gpuProbe.deviceDescription.ifBlank { gpuProbe.deviceName }} " +
                        if (gpuProbe.totalMb > 0) "(${gpuProbe.freeMb}/${gpuProbe.totalMb} MB)" else ""
                } else {
                    "Vulkan GPU probe: no GPU device reported by ggml — ARM KleidiAI CPU active"
                },
                fontSize = 11.sp,
                color = if (gpuProbe.gpuAvailable) SheetCyan else SheetMuted,
            )
            Text(
                text = "Active runtime backend: ${llmStats.activeBackendLabel}" +
                    (llmStats.fallbackReason?.let { "\nFallback: $it" } ?: ""),
                fontSize = 11.sp,
                color = if (llmStats.fallbackReason != null) SheetAmber else SheetText,
                fontFamily = FontFamily.Monospace,
            )

            val layerLabel = when {
                s.gpuOffloadLayers < 0 -> "Auto"
                s.gpuOffloadLayers == 0 -> "0 (CPU only)"
                s.gpuOffloadLayers > 7 -> "Limited to 7 layers (safety hotfix)"
                else -> "${s.gpuOffloadLayers} layers"
            }
            Text("GPU Layer Offload: $layerLabel", fontSize = 12.sp, color = SheetText)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = s.gpuOffloadLayers < 0,
                    onClick = { viewModel.updateSettings(s.copy(gpuOffloadLayers = -1)) },
                    label = { Text("Auto", fontSize = 11.sp) },
                )
                FilterChip(
                    selected = s.gpuOffloadLayers == 0,
                    onClick = { viewModel.updateSettings(s.copy(gpuOffloadLayers = 0)) },
                    label = { Text("CPU", fontSize = 11.sp) },
                )
                FilterChip(
                    selected = s.gpuOffloadLayers == 4,
                    onClick = { viewModel.updateSettings(s.copy(gpuOffloadLayers = 4)) },
                    label = { Text("4L Partial", fontSize = 11.sp) },
                )
                FilterChip(
                    selected = s.gpuOffloadLayers == 7,
                    onClick = { viewModel.updateSettings(s.copy(gpuOffloadLayers = 7)) },
                    label = { Text("7L Partial", fontSize = 11.sp) },
                )
            }
            if (s.gpuOffloadLayers in 1..98) {
                Slider(
                    value = s.gpuOffloadLayers.coerceIn(1, 7).toFloat(),
                    onValueChange = { viewModel.updateSettings(s.copy(gpuOffloadLayers = it.roundToInt())) },
                    valueRange = 1f..7f,
                )
            }

            Button(
                onClick = { viewModel.runGpuOffloadBenchmark() },
                enabled = !benchRunning,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (benchRunning) "Benchmark running…" else "Benchmark CPU baseline")
            }
            OutlinedButton(
                onClick = { viewModel.runGpuOffloadBenchmark(gpu = true) },
                enabled = !benchRunning && gpuProbe.gpuAvailable,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Test GPU (4 layers)") }
            Text("Experimental: run CPU and GPU tests separately on a cool phone. Full offload disabled.", fontSize = 11.sp, color = SheetMuted)
            if (benchRows.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    benchRows.forEach { row ->
                        val summary = if (row.error != null) {
                            "${row.label}: ERROR ${row.error}"
                        } else {
                            String.format(
                                Locale.US,
                                "%s -> %s | %.1f tok/s | TTFT %.0fms | load %dms",
                                row.label, row.verifiedBackend, row.tokensPerSec, row.ttftMs, row.loadTimeMs,
                            )
                        }
                        Text(summary, fontSize = 10.sp, color = SheetText, fontFamily = FontFamily.Monospace)
                    }
                }
            }
            Text(
                "Note: Qualcomm Hexagon/QNN NPU requires proprietary vendor SDK & signed DSP binaries unavailable in standard Android builds; S20 FE's Hexagon v66 is unsupported by ggml-hexagon (v73+).",
                fontSize = 10.sp,
                color = SheetMuted,
            )
        }

        // ---- 2. Natural Voice (Kokoro 82M) ----
        SettingsSectionCard("2. Natural Voice (Kokoro Studio FP32 / INT8)") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0A121B))
                    .border(
                        1.dp,
                        if (activeVoice.isFallbackToAndroid) SheetAmber else SheetCardBorder,
                        RoundedCornerShape(8.dp),
                    )
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    "Verified Engine: ${activeVoice.engineLabel}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (activeVoice.isFallbackToAndroid) SheetAmber else SheetCyan,
                )
                Text(
                    "Speaker: ${activeVoice.voiceName} (${activeVoice.voiceId}, sid=${activeVoice.speakerSid}) · " +
                        "Speed: ${String.format(Locale.US, "%.2fx", activeVoice.appliedSpeed)} · Provider: ${activeVoice.onnxProvider}",
                    fontSize = 11.sp,
                    color = SheetText,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    String.format(
                        Locale.US,
                        "Last synth: %dms · RTF %.2fx · Threads: %d",
                        ttsStats.lastSynthMs, ttsStats.lastRtf, ttsStats.activeThreads,
                    ),
                    fontSize = 11.sp,
                    color = SheetMuted,
                    fontFamily = FontFamily.Monospace,
                )
                activeVoice.fallbackWarning?.let { warn ->
                    Text("⚠ $warn", fontSize = 11.sp, color = SheetAmber)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KokoroOnnxProvider.entries.forEach { prov ->
                    FilterChip(
                        selected = s.kokoroProvider == prov,
                        onClick = { viewModel.updateSettings(s.copy(kokoroProvider = prov)) },
                        label = { Text(prov.label, fontSize = 11.sp) },
                    )
                }
            }

            Text(
                "Speaking Speed: ${String.format(Locale.US, "%.2fx", s.speechSpeed)}",
                fontSize = 12.sp,
                color = SheetText,
            )
            Slider(
                value = s.speechSpeed,
                onValueChange = { viewModel.setSpeechSpeed(it) },
                valueRange = KokoroVoiceCatalog.MIN_SPEED..KokoroVoiceCatalog.MAX_SPEED,
            )

            Text("Quick Speaker Select", fontSize = 12.sp, color = SheetMuted)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                KokoroVoiceCatalog.FEMALE_VOICES.forEach { voice ->
                    FilterChip(
                        selected = s.selectedVoiceId == voice.id,
                        onClick = { viewModel.selectVoicePreset(voice.id) },
                        label = { Text("${voice.displayName} (${voice.accent.name})", fontSize = 11.sp) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = { viewModel.previewVoice(s.selectedVoiceId) }, modifier = Modifier.weight(1f)) {
                    Text("Preview Voice")
                }
                OutlinedButton(onClick = onOpenVoiceManager, modifier = Modifier.weight(1f)) {
                    Text("Voice Packs")
                }
            }
        }

        // ---- 3. Personality, Reflex & Display ----
        SettingsSectionCard("3. Personality, Reflex & Display") {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PersonalityPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = s.personalityPreset == preset,
                        onClick = { viewModel.updateSettings(s.copy(personalityPreset = preset)) },
                        label = { Text(preset.label, fontSize = 11.sp) },
                    )
                }
            }
            Text("Sarcasm: ${(s.sarcasmLevel * 100f).roundToInt()}%", fontSize = 12.sp, color = SheetText)
            Slider(
                value = s.sarcasmLevel,
                onValueChange = { viewModel.updateSettings(s.copy(sarcasmLevel = it)) },
                valueRange = 0f..1f,
            )
            Text("Spontaneity: ${(s.spontaneityLevel * 100f).roundToInt()}%", fontSize = 12.sp, color = SheetText)
            Slider(
                value = s.spontaneityLevel,
                onValueChange = { viewModel.updateSettings(s.copy(spontaneityLevel = it)) },
                valueRange = 0f..1f,
            )
            ToggleRow("Speak replies aloud", s.speakReplies) { viewModel.updateSettings(s.copy(speakReplies = it)) }
            ToggleRow("Show live captions", s.showCaptions) { viewModel.updateSettings(s.copy(showCaptions = it)) }
            ToggleRow("Family-friendly mode", s.familyFriendly) { viewModel.updateSettings(s.copy(familyFriendly = it)) }
            ToggleRow("Quiet hours (${s.quietHoursStart}:00–${s.quietHoursEnd}:00)", s.quietHoursEnabled) {
                viewModel.updateSettings(s.copy(quietHoursEnabled = it))
            }
            ToggleRow("Instant Reflex cache (${reflexProgress.cachedCount}/${reflexProgress.totalCount})", s.reflexModeEnabled) {
                viewModel.updateSettings(s.copy(reflexModeEnabled = it))
            }
            ToggleRow("Lock landscape (desk stand mode)", s.landscapeLock) {
                viewModel.updateSettings(s.copy(landscapeLock = it))
            }
            ToggleRow("Reduced motion", s.reducedMotion) {
                viewModel.updateSettings(s.copy(reducedMotion = it))
            }
        }

        SettingsSectionCard("Offline Listening (experimental)") {
            Text("English streaming speech recognition runs directly on this phone. No microphone audio is sent to a server by this engine.", fontSize = 12.sp, color = SheetMuted)
            Text(offlineListening.detail, fontSize = 12.sp, color = if (offlineListening.ready) SheetCyan else SheetMuted)
            if (!offlineListening.ready) {
                Button(
                    enabled = !offlineListening.downloading && !benchRunning,
                    onClick = { viewModel.speechController.offlineListening.download() },
                ) { Text(if (offlineListening.downloading) "Downloading…" else "Download English model (~73 MB)") }
            } else {
                ToggleRow("Use local streaming listener", offlineListening.enabled) { enabled ->
                    viewModel.stopAllAudio()
                    viewModel.speechController.setOfflineListeningEnabled(enabled)
                }
                Text("Applies on the next Talk / Arm. If unavailable, falls back to Android on-device speech recognition only. Disable to restore the original behavior.", fontSize = 11.sp, color = SheetMuted)
            }
        }

        // ---- 4. Physical Robot (Face Tracking & ESP32 MG90S Servos) ----
        SettingsSectionCard("4. Physical Robot (Face Tracking & ESP32 MG90S)") {
            ToggleRow("On-device camera face tracking (local only)", s.faceTrackingEnabled) { enabled ->
                if (enabled && !cameraGranted) {
                    onRequestCameraPermission()
                } else {
                    viewModel.updateSettings(s.copy(faceTrackingEnabled = enabled))
                }
            }
            if (s.faceTrackingEnabled) {
                Text(
                    if (faceTrack.detected) {
                        String.format(Locale.US, "Face locked: x=%+.2f y=%+.2f (conf=%.2f)", faceTrack.normX, faceTrack.normY, faceTrack.confidence)
                    } else "Searching locally for a face (zero frames saved or uploaded)…",
                    fontSize = 11.sp,
                    color = if (faceTrack.detected) SheetCyan else SheetMuted,
                    fontFamily = FontFamily.Monospace,
                )
            }

            HorizontalDivider(color = SheetCardBorder)
            ToggleRow("Enable ESP32 BLE servo head", s.esp32HeadEnabled) {
                viewModel.updateSettings(
                    s.copy(
                        esp32HeadEnabled = it,
                        servoMovementArmed = if (!it) false else s.servoMovementArmed,
                    )
                )
            }
            Text("Status: $bleStatus", fontSize = 11.sp, color = if (bleState == ActuatorConnectionState.CONNECTED) SheetCyan else SheetMuted)
            bleAck?.let { ack ->
                Text(
                    "Last ESP32 ACK: ${ack.raw} (Y=${ack.currentYawDeg}°, P=${ack.currentPitchDeg}°)",
                    fontSize = 10.sp,
                    color = SheetMuted,
                    fontFamily = FontFamily.Monospace,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { withBlePerm { viewModel.startBleScan() } },
                    enabled = s.esp32HeadEnabled && bleState != ActuatorConnectionState.SCANNING,
                    modifier = Modifier.weight(1f),
                ) { Text(if (bleState == ActuatorConnectionState.SCANNING) "Scanning…" else "Scan BLE") }
                OutlinedButton(
                    onClick = { viewModel.disconnectBleDevice() },
                    enabled = bleState == ActuatorConnectionState.CONNECTED || bleState == ActuatorConnectionState.CONNECTING,
                    modifier = Modifier.weight(1f),
                ) { Text("Disconnect") }
            }

            bleDevices.forEach { dev ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0A121B))
                        .border(1.dp, SheetCardBorder, RoundedCornerShape(8.dp))
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(dev.name, fontSize = 12.sp, color = SheetText, fontWeight = FontWeight.Medium)
                        Text("${dev.address} · ${dev.rssi} dBm", fontSize = 10.sp, color = SheetMuted)
                    }
                    Button(onClick = { withBlePerm { viewModel.connectBleDevice(dev.address) } }) {
                        Text("Connect", fontSize = 11.sp)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = macDraft,
                    onValueChange = { macDraft = it },
                    label = { Text("Manual ESP32 BLE MAC", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { withBlePerm { viewModel.connectBleDevice(macDraft) } },
                    enabled = s.esp32HeadEnabled && macDraft.isNotBlank(),
                ) { Text("Link") }
            }

            HorizontalDivider(color = SheetCardBorder)
            Text("MG90S Calibration & Safety Limits", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = SheetText)
            Text("Pan Center Trim: ${s.servoPanTrimDeg.roundToInt()}°", fontSize = 11.sp, color = SheetText)
            Slider(value = s.servoPanTrimDeg, onValueChange = { viewModel.updateSettings(s.copy(servoPanTrimDeg = it)) }, valueRange = -20f..20f)
            Text("Tilt Center Trim: ${s.servoTiltTrimDeg.roundToInt()}°", fontSize = 11.sp, color = SheetText)
            Slider(value = s.servoTiltTrimDeg, onValueChange = { viewModel.updateSettings(s.copy(servoTiltTrimDeg = it)) }, valueRange = -20f..20f)
            Text("Pan Limits: ${s.servoPanMinDeg.roundToInt()}° .. +${s.servoPanMaxDeg.roundToInt()}°", fontSize = 11.sp, color = SheetText)
            Slider(value = s.servoPanMaxDeg, onValueChange = { viewModel.updateSettings(s.copy(servoPanMaxDeg = it, servoPanMinDeg = -it)) }, valueRange = 15f..65f)
            Text("Tilt Limits: ${s.servoTiltMinDeg.roundToInt()}° .. +${s.servoTiltMaxDeg.roundToInt()}°", fontSize = 11.sp, color = SheetText)
            Slider(value = s.servoTiltMaxDeg, onValueChange = { viewModel.updateSettings(s.copy(servoTiltMaxDeg = it)) }, valueRange = 5f..30f)
            Text("Max Speed: ${s.servoMaxSpeedDegPerSec.roundToInt()} °/s", fontSize = 11.sp, color = SheetText)
            Slider(value = s.servoMaxSpeedDegPerSec, onValueChange = { viewModel.updateSettings(s.copy(servoMaxSpeedDegPerSec = it)) }, valueRange = 20f..180f)
            ToggleRow("Invert Pan axis", s.servoInvertPan) { viewModel.updateSettings(s.copy(servoInvertPan = it)) }
            ToggleRow("Invert Tilt axis", s.servoInvertTilt) { viewModel.updateSettings(s.copy(servoInvertTilt = it)) }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                OutlinedButton(onClick = { viewModel.testActuatorCenter() }, enabled = bleState == ActuatorConnectionState.CONNECTED) { Text("Center") }
                OutlinedButton(onClick = { viewModel.jogActuator(-10f, 0f) }, enabled = bleState == ActuatorConnectionState.CONNECTED) { Text("Pan -10°") }
                OutlinedButton(onClick = { viewModel.jogActuator(10f, 0f) }, enabled = bleState == ActuatorConnectionState.CONNECTED) { Text("Pan +10°") }
                OutlinedButton(onClick = { viewModel.jogActuator(0f, 8f) }, enabled = bleState == ActuatorConnectionState.CONNECTED) { Text("Tilt +8°") }
                OutlinedButton(onClick = { viewModel.jogActuator(0f, -8f) }, enabled = bleState == ActuatorConnectionState.CONNECTED) { Text("Tilt -8°") }
                OutlinedButton(onClick = { viewModel.runActuatorSweepTest() }, enabled = bleState == ActuatorConnectionState.CONNECTED) { Text("Sweep Test") }
            }

            ToggleRow(
                label = "Mark calibrated & arm live movement",
                checked = s.servoCalibrated && s.servoMovementArmed,
                enabled = bleState == ActuatorConnectionState.CONNECTED,
            ) { arm ->
                viewModel.setServoCalibratedAndArmed(calibrated = arm, armed = arm)
            }
            Text(
                if (viewModel.headActuator.isLiveMovementPermitted) {
                    "ARMED: live head pose & face-tracking commands active."
                } else {
                    "SAFETY LOCKED: connect ESP32 and complete calibration before arming movement."
                },
                fontSize = 11.sp,
                color = if (viewModel.headActuator.isLiveMovementPermitted) SheetCyan else SheetAmber,
            )
        }

        // ---- 5. Optional Cloud Acceleration & Privacy ----
        SettingsSectionCard("5. Optional Cloud Acceleration & Privacy") {
            Text("Key status: ${state.cloudKeyMasked} (stored in AndroidKeyStore AES-GCM)", fontSize = 11.sp, color = SheetMuted)
            Text(
                "Monthly spend: ${cloudUsage.summaryLine(s.cloudMonthlyLimitUsd)}",
                fontSize = 11.sp,
                color = SheetText,
                fontFamily = FontFamily.Monospace,
            )
            OutlinedTextField(
                value = apiKeyDraft,
                onValueChange = { apiKeyDraft = it },
                label = { Text("Cloud API Key (optional)", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { if (apiKeyDraft.isNotBlank()) { viewModel.saveCloudApiKey(apiKeyDraft); apiKeyDraft = "" } }) {
                    Text("Save Key")
                }
                OutlinedButton(onClick = { viewModel.clearCloudApiKey() }) { Text("Clear Key") }
                TextButton(onClick = { viewModel.resetCloudUsage() }) { Text("Reset $") }
            }
            ToggleRow("Allow camera scene labels in cloud prompts", s.allowCloudCameraLabels) {
                viewModel.updateSettings(s.copy(allowCloudCameraLabels = it))
            }
        }

        // ---- 6. Live Telemetry & Crash Diagnostics ----
        SettingsSectionCard("6. Diagnostics & Telemetry") {
            Text(
                String.format(
                    Locale.US,
                    "RAM: %d / %d MB free (Native heap: %d MB)\nThermal: %s (level=%d)\n" +
                        "LLM: %s | %.1f tok/s | TTFT %.0fms | %d/%d layers\n" +
                        "TTS: %s | RTF %.2fx | %dms\n" +
                        "Latest turn: %s",
                    devSnap.availableRamMb,
                    devSnap.totalRamMb,
                    devSnap.appNativeHeapMb,
                    devSnap.thermalStatusLabel,
                    devSnap.thermalLevel,
                    llmStats.activeBackendLabel,
                    llmStats.tokensPerSec,
                    llmStats.ttftMs,
                    llmStats.offloadedLayers,
                    llmStats.totalLayers,
                    activeVoice.shortPillLabel(),
                    ttsStats.lastRtf,
                    ttsStats.lastSynthMs,
                    latencySummary.latest?.shortBadge() ?: "None yet",
                ),
                fontSize = 11.sp,
                color = SheetText,
                fontFamily = FontFamily.Monospace,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showCrashLog = !showCrashLog }) {
                    Text(if (showCrashLog) "Hide Log" else "View Event Log")
                }
                OutlinedButton(onClick = { viewModel.testBackendConnection() }) {
                    Text(if (state.isTestingConnection) "Testing…" else "Test LAN")
                }
            }
            state.healthResult?.let { hr ->
                Text("${if (hr.reachable) "OK" else "FAIL"}: ${hr.detail}", fontSize = 11.sp, color = if (hr.reachable) SheetCyan else SheetRose)
            }
            if (showCrashLog) {
                val logText = remember(showCrashLog) { TessDiagnostics.formattedText().takeLast(4000) }
                Text(
                    logText.ifBlank { "(No diagnostics recorded yet)" },
                    fontSize = 10.sp,
                    color = SheetMuted,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SheetCardBg)
            .border(1.dp, SheetCardBorder, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = SheetCyan)
        content()
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, color = if (enabled) SheetText else SheetMuted, modifier = Modifier.weight(1f))
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}
