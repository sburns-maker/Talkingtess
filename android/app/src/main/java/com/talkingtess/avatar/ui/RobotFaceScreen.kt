package com.talkingtess.avatar.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.talkingtess.avatar.TessViewModel
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.animation.RobotFacePose
import com.talkingtess.avatar.hardware.DeviceProfile
import com.talkingtess.avatar.memory.PersonalityPreset
import com.talkingtess.avatar.robot.RobotExpression
import com.talkingtess.avatar.robot.RobotVision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt
import kotlin.math.sin

private val FaceCyan = Color(0xFF64F2DE)
private val FaceIce = Color(0xFFC7FFF6)
private val FaceDark = Color(0xFF071019)

private enum class RobotSheet {
    NONE,
    CHAT,
    MEMORY,
    VOICE,
    MODELS,
    SETTINGS,
}

/**
 * Mini Tess v2.8.0 primary experience (legacy 3D human avatar retired).
 * Features expressive vector eyes with specular gaze depth glints, Duchenne smile / skeptical
 * lower-lid squints, organic idle micro-behaviors, opt-in local face tracking, live verified
 * voice status, and direct access to Chat, Memory, Voice Manager, Model Manager & Hardware Settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RobotFaceScreen(
    viewModel: TessViewModel,
    onTalk: () -> Unit,
    onArm: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val latencySummary by viewModel.latencySummary.collectAsState()
    val reflexProgress by viewModel.reflexCacheProgress.collectAsState()
    val activeVoice by viewModel.activeVoiceState.collectAsState()
    val trackedFace by viewModel.trackedFace.collectAsState()
    val modelDownloads by viewModel.modelDownloadStates.collectAsState()
    val voiceDownloads by viewModel.voiceDownloadStates.collectAsState()

    val latestPhase by rememberUpdatedState(state.phase)
    val latestExpression by rememberUpdatedState(state.robotExpression)
    val latestTrackedFace by rememberUpdatedState(trackedFace)
    val latestFaceTrackEnabled by rememberUpdatedState(state.settings.faceTrackingEnabled)
    val latestSarcasm by rememberUpdatedState(state.settings.sarcasmLevel)

    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var frontCamera by remember { mutableStateOf(true) }
    var companionSettings by remember { mutableStateOf(false) }
    var activeSheet by remember { mutableStateOf(RobotSheet.NONE) }

    val cameraGranted = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    var pendingEnableFaceTrack by remember { mutableStateOf(false) }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            viewModel.dismissError()
            if (pendingEnableFaceTrack) {
                viewModel.updateSettings(state.settings.copy(faceTrackingEnabled = true))
            }
        }
        pendingEnableFaceTrack = false
    }
    val look: () -> Unit = {
        if (cameraGranted()) viewModel.requestRobotLook()
        else {
            pendingEnableFaceTrack = false
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    // Opt-in local-only face tracking lifecycle binding (automatically pauses when looking or sleeping).
    val wantFaceTrack = state.settings.faceTrackingEnabled &&
        state.robotLookRequest == 0L &&
        state.robotExpression != RobotExpression.SLEEP &&
        cameraGranted()
    DisposableEffect(wantFaceTrack, frontCamera, owner) {
        if (wantFaceTrack) {
            viewModel.faceTracker.start(owner, frontCamera)
        } else {
            viewModel.faceTracker.stop()
        }
        onDispose { viewModel.faceTracker.stop() }
    }

    LaunchedEffect(state.robotLookRequest) {
        val id = state.robotLookRequest
        if (id == 0L) return@LaunchedEffect
        val ambient = state.robotAmbientLook
        if (ambient) {
            val labels = if (!cameraGranted()) null else try {
                @Suppress("DEPRECATION")
                val rotation = (context as? Activity)?.windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_0
                RobotVision.labels(context, owner, frontCamera, rotation)
            } catch (_: TimeoutCancellationException) {
                null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            viewModel.completeRobotPresence(id, labels)
            return@LaunchedEffect
        }
        if (!cameraGranted()) {
            viewModel.completeRobotLook(id, "No camera permission yet. Tap Look to enable it, then ask me again.")
            return@LaunchedEffect
        }
        val reply = try {
            @Suppress("DEPRECATION")
            val rotation = (context as? Activity)?.windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_0
            RobotVision.look(context, owner, frontCamera, rotation)
        } catch (_: TimeoutCancellationException) {
            "My camera took too long. Try again."
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "I couldn't get a clear camera view. Check the camera and try again."
        }
        viewModel.completeRobotLook(id, reply)
    }

    var face by remember { mutableStateOf(RobotFacePose()) }
    var elapsed by remember { mutableFloatStateOf(0f) }
    var exprStartElapsed by remember { mutableFloatStateOf(0f) }
    var lastTrackedExpr by remember { mutableStateOf(RobotExpression.NEUTRAL) }

    // Frame-clock driven (~30 FPS) reusing the shared rig + organic idle micro-behaviors + face tracking.
    LaunchedEffect(viewModel) {
        var previous = 0L
        while (isActive) {
            withFrameNanos { now ->
                if (previous == 0L) previous = now
                val delta = now - previous
                if (delta >= 32_000_000L) {
                    previous = now
                    val dt = (delta / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    elapsed = (elapsed + dt) % 3600f
                    val curExpr = latestExpression
                    if (curExpr != lastTrackedExpr) {
                        lastTrackedExpr = curExpr
                        exprStartElapsed = elapsed
                    }
                    val exprAge = (elapsed - exprStartElapsed).coerceAtLeast(0f)
                    val rigPose = viewModel.stepAnimationFrame(dt)
                    viewModel.pushActuatorPose(rigPose, curExpr)
                    val tf = latestTrackedFace
                    face = RobotFacePose.from(
                        pose = rigPose,
                        phase = latestPhase,
                        expression = curExpr,
                        expressionAgeSec = exprAge,
                        elapsedSec = elapsed,
                        faceTrackX = tf.normX,
                        faceTrackY = tf.normY,
                        faceTrackDetected = latestFaceTrackEnabled && tf.detected,
                        sarcasmLevel = latestSarcasm,
                    )
                }
            }
        }
    }

    val busy = state.phase == ConversationPhase.SPEAKING || state.phase == ConversationPhase.THINKING
    val phaseLabel = when {
        state.robotLookRequest != 0L -> "Camera on · looking"
        state.robotExpression == RobotExpression.SLEEP && state.phase == ConversationPhase.IDLE -> "Sleeping · tap to wake"
        state.robotArmed && state.robotWaitingForWake && state.phase == ConversationPhase.LISTENING -> "Mic on · Hey Tess"
        else -> when (state.phase) {
            ConversationPhase.IDLE -> when {
                state.statusText.startsWith("Wake session ended") -> "Tap Arm to resume"
                state.robotArmed -> "Armed"
                else -> "Ready"
            }
            ConversationPhase.LISTENING -> "Listening"
            ConversationPhase.THINKING -> "Thinking"
            ConversationPhase.SPEAKING -> "Speaking"
        }
    }

    if (companionSettings) {
        val s = state.settings
        AlertDialog(
            onDismissRequest = { companionSettings = false },
            title = { Text("Companion & Personality") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Arm the mic first for spontaneous banter and camera checks. Personality and quiet hours persist across restarts.",
                        fontSize = 12.sp,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Spontaneous banter", modifier = Modifier.weight(1f))
                        Switch(
                            checked = s.spontaneityLevel > 0f && state.robotCompanion,
                            enabled = state.robotArmed,
                            onCheckedChange = viewModel::setRobotCompanion,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Camera presence checks", modifier = Modifier.weight(1f))
                        Switch(
                            checked = state.robotPresence,
                            enabled = state.robotArmed && state.robotCompanion,
                            onCheckedChange = {
                                if (it && !cameraGranted()) cameraPermission.launch(Manifest.permission.CAMERA)
                                else viewModel.setRobotPresence(it)
                            },
                        )
                    }
                    Text("Personality", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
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
                    Text("Sarcasm: ${(s.sarcasmLevel * 100f).roundToInt()}%", fontSize = 12.sp)
                    Slider(
                        value = s.sarcasmLevel,
                        onValueChange = { viewModel.updateSettings(s.copy(sarcasmLevel = it)) },
                        valueRange = 0f..1f,
                    )
                    Text("Spontaneity: ${(s.spontaneityLevel * 100f).roundToInt()}%", fontSize = 12.sp)
                    Slider(
                        value = s.spontaneityLevel,
                        onValueChange = { viewModel.updateSettings(s.copy(spontaneityLevel = it)) },
                        valueRange = 0f..1f,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Family-friendly mode", modifier = Modifier.weight(1f))
                        Switch(
                            checked = s.familyFriendly,
                            onCheckedChange = { viewModel.updateSettings(s.copy(familyFriendly = it)) },
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Quiet hours (${s.quietHoursStart}:00–${s.quietHoursEnd}:00)", modifier = Modifier.weight(1f))
                        Switch(
                            checked = s.quietHoursEnabled,
                            onCheckedChange = { viewModel.updateSettings(s.copy(quietHoursEnabled = it)) },
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Instant Reflex cache", modifier = Modifier.weight(1f))
                        Switch(
                            checked = s.reflexModeEnabled,
                            onCheckedChange = { viewModel.updateSettings(s.copy(reflexModeEnabled = it)) },
                        )
                    }
                    Text(
                        "Reflex voice clips: ${reflexProgress.cachedCount} / ${reflexProgress.totalCount}" +
                            if (reflexProgress.isGenerating) " (warming…)" else "",
                        fontSize = 11.sp,
                    )
                    OutlinedButton(
                        onClick = { viewModel.warmReflexCacheNow() },
                        enabled = !reflexProgress.isGenerating,
                    ) {
                        Text(if (reflexProgress.isGenerating) "Warming Reflex Cache…" else "Warm Reflex Cache")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { companionSettings = false }) { Text("Done") } },
        )
    }

    if (activeSheet != RobotSheet.NONE) {
        ModalBottomSheet(
            onDismissRequest = { activeSheet = RobotSheet.NONE },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF0A111A),
        ) {
            when (activeSheet) {
                RobotSheet.CHAT -> ChatAndHistorySheet(
                    viewModel = viewModel,
                    onDismiss = { activeSheet = RobotSheet.NONE },
                )
                RobotSheet.MEMORY -> MemoryNotesSheet(
                    viewModel = viewModel,
                    onDismiss = { activeSheet = RobotSheet.NONE },
                )
                RobotSheet.VOICE -> VoiceManagerSheet(
                    engineMode = state.settings.voiceEngineMode,
                    selectedPackId = state.settings.selectedVoicePackId,
                    selectedVoiceId = state.settings.selectedVoiceId,
                    speechSpeed = state.settings.speechSpeed,
                    downloadStates = voiceDownloads,
                    totalStorageBytes = viewModel.voiceStorageUsedBytes(),
                    deviceSnapshot = viewModel.deviceSnapshot(),
                    onSelectEngineMode = viewModel::selectVoiceEngineMode,
                    onSelectPack = viewModel::selectVoicePack,
                    onSelectVoice = viewModel::selectVoicePreset,
                    onSpeedChange = viewModel::setSpeechSpeed,
                    onPreviewVoice = viewModel::previewVoice,
                    onStartOrResume = viewModel::startOrResumeVoiceDownload,
                    onPause = viewModel::pauseVoiceDownload,
                    onDelete = viewModel::deleteVoicePack,
                )
                RobotSheet.MODELS -> ModelManagerSheet(
                    selectedModelId = state.settings.selectedModelId,
                    downloadStates = modelDownloads,
                    totalStorageBytes = viewModel.modelStorageUsedBytes(),
                    deviceSnapshot = viewModel.deviceSnapshot(),
                    onSelectModel = viewModel::selectLocalModel,
                    onStartOrResume = viewModel::startOrResumeModelDownload,
                    onPause = viewModel::pauseModelDownload,
                    onDelete = viewModel::deleteLocalModel,
                )
                RobotSheet.SETTINGS -> RobotSettingsAndDiagnosticsSheet(
                    viewModel = viewModel,
                    onOpenModelManager = { activeSheet = RobotSheet.MODELS },
                    onOpenVoiceManager = { activeSheet = RobotSheet.VOICE },
                    onRequestCameraPermission = {
                        pendingEnableFaceTrack = true
                        cameraPermission.launch(Manifest.permission.CAMERA)
                    },
                    cameraGranted = cameraGranted(),
                    onDismiss = { activeSheet = RobotSheet.NONE },
                )
                RobotSheet.NONE -> Unit
            }
        }
    }

    val accent = when {
        face.sleeping -> Color(0xFF396D76)
        state.phase == ConversationPhase.LISTENING -> Color(0xFFA8FDC2)
        state.phase == ConversationPhase.THINKING -> Color(0xFFB3ADFF)
        face.expression == RobotExpression.EYE_ROLL || face.expression == RobotExpression.SKEPTICISM -> Color(0xFF7BE4FF)
        face.expression == RobotExpression.BOREDOM -> Color(0xFF6B9FAE)
        face.expression == RobotExpression.SURPRISE -> Color(0xFFFFD97D)
        else -> FaceCyan
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(FaceDark)
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        val isInnerFold = DeviceProfile.isFoldableInnerDisplay(maxWidth.value.toInt(), maxHeight.value.toInt())
        val sidePadding = if (isInnerFold) 28.dp else 0.dp

        Column(modifier = Modifier.fillMaxSize().padding(horizontal = sidePadding)) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text("T E S S", color = FaceIce, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Spacer(Modifier.width(6.dp))
                TextButton(onClick = { companionSettings = true }) {
                    Text(if (state.robotCompanion) "Companion●" else "Companion", fontSize = 12.sp)
                }
                TextButton(onClick = { activeSheet = RobotSheet.VOICE }) {
                    Text(
                        text = activeVoice.shortPillLabel(),
                        color = if (activeVoice.isFallbackToAndroid) Color(0xFFFFCF70) else FaceCyan,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
                TextButton(onClick = { activeSheet = RobotSheet.CHAT }) { Text("Chat", fontSize = 12.sp) }
                TextButton(onClick = { activeSheet = RobotSheet.MEMORY }) { Text("Memory", fontSize = 12.sp) }
                TextButton(onClick = { activeSheet = RobotSheet.SETTINGS }) { Text("Settings", fontSize = 12.sp) }
                latencySummary.latest?.let { m ->
                    Text(
                        text = m.shortBadge(),
                        color = accent.copy(alpha = 0.72f),
                        fontSize = 10.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(phaseLabel, color = accent, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .semantics { contentDescription = "Tess robot face. Tap to talk." }
                    .clickable(onClick = onTalk),
            ) {
                val unit = minOf(size.width / (if (isInnerFold) 620f else 720f), size.height / 300f)
                val motion = if (state.settings.reducedMotion) 0f else 1f
                val driftRate = if (face.sleeping) 0.14f else 1.25f
                val cx = size.width / 2f + sin(elapsed * 0.11f) * 6f * unit * motion
                val cy = size.height / 2f + sin(elapsed * driftRate) * (if (face.sleeping) 5f else 3f) * unit * motion
                val eyeY = cy - 35f * unit

                val expr = face.expression
                val amused = expr == RobotExpression.AMUSEMENT || state.emotion == Emotion.HAPPY || state.emotion == Emotion.LAUGHING
                val empathy = state.emotion == Emotion.EMPATHETIC
                val surprised = expr == RobotExpression.SURPRISE || state.emotion == Emotion.SURPRISED
                val think = expr == RobotExpression.THINKING || state.phase == ConversationPhase.THINKING
                val listen = expr == RobotExpression.LISTENING || state.phase == ConversationPhase.LISTENING
                val bored = expr == RobotExpression.BOREDOM
                val skeptic = expr == RobotExpression.SKEPTICISM
                val eyeRoll = expr == RobotExpression.EYE_ROLL
                val sleep = face.sleeping

                for (side in listOf(-1, 1)) {
                    val x = cx + side * 138f * unit + face.gazeX * (if (eyeRoll) 24f else 18f) * unit * motion
                    val y = eyeY + face.gazeY * (if (eyeRoll) -18f else -10f) * unit * motion
                    val blink = if (side == -1) face.blinkLeft else face.blinkRight
                    val droop = if (side == -1) face.upperLidDroopLeft else face.upperLidDroopRight
                    val lowerLift = if (side == -1) face.lowerLidLiftLeft else face.lowerLidLiftRight

                    if (sleep) {
                        val closed = Path().apply {
                            val sx = cx + side * 138f * unit
                            moveTo(sx - 46f * unit, eyeY + 8f * unit)
                            quadraticTo(sx, eyeY + 26f * unit, sx + 46f * unit, eyeY + 8f * unit)
                        }
                        drawPath(closed, accent.copy(alpha = 0.78f), style = Stroke(8f * unit, cap = StrokeCap.Round))
                        continue
                    }

                    val baseHeight = when {
                        surprised -> 128f
                        listen -> 118f
                        amused -> 88f
                        bored -> 96f
                        empathy -> 92f
                        else -> 106f
                    }
                    val openFactor = ((1f - blink * 0.94f) * (1f - droop * 0.58f)).coerceIn(0.08f, 1f)
                    val w = 114f * unit
                    val h = (baseHeight * openFactor).coerceAtLeast(8f) * unit
                    val top = Offset(x - w / 2f, y - h / 2f)

                    // Reactive ambient glow halo (expands softly with mic RMS while listening)
                    val haloExtra = if (listen) state.micLevel * 14f * unit else 0f
                    drawRoundRect(
                        accent.copy(alpha = if (bored) 0.05f else 0.11f),
                        top - Offset(14f * unit + haloExtra, 14f * unit + haloExtra),
                        Size(w + 28f * unit + haloExtra * 2f, h + 28f * unit + haloExtra * 2f),
                        CornerRadius(44f * unit),
                    )
                    drawRoundRect(
                        brush = Brush.verticalGradient(listOf(FaceIce, accent), y - h / 2f, y + h / 2f),
                        topLeft = top,
                        size = Size(w, h),
                        cornerRadius = CornerRadius(minOf(h / 2f, 36f * unit)),
                    )

                    // Specular gaze glint / depth highlight inside eye (tracks user when face tracking enabled)
                    if (h > 26f * unit) {
                        val glintR = minOf(w, h) * 0.14f
                        val gx = x + face.pupilOffsetX * (w * 0.24f) - w * 0.14f
                        val gy = y + face.pupilOffsetY * (h * 0.20f) - h * 0.16f
                        drawCircle(
                            color = Color.White.copy(alpha = if (bored) 0.28f else 0.55f),
                            radius = glintR,
                            center = Offset(gx, gy),
                        )
                        drawCircle(
                            color = FaceDark.copy(alpha = 0.20f),
                            radius = glintR * 1.4f,
                            center = Offset(
                                x + face.pupilOffsetX * (w * 0.22f),
                                y + face.pupilOffsetY * (h * 0.18f),
                            ),
                        )
                    }

                    // Upper eyelid mask for skepticism / eye roll / boredom
                    if (droop > 0.16f) {
                        val lidHeight = (h * (droop * 0.56f)).coerceAtMost(h * 0.62f)
                        drawRect(
                            color = FaceDark,
                            topLeft = Offset(top.x - 4f * unit, top.y - 4f * unit),
                            size = Size(w + 8f * unit, lidHeight),
                        )
                        drawLine(
                            color = accent.copy(alpha = 0.88f),
                            start = Offset(top.x, top.y + lidHeight - 2f * unit),
                            end = Offset(top.x + w, top.y + lidHeight - 2f * unit),
                            strokeWidth = 5f * unit,
                            cap = StrokeCap.Round,
                        )
                    }

                    // Lower eyelid Duchenne smile / skeptical squint curve
                    if (lowerLift > 0.12f && h > 22f * unit) {
                        val liftPx = (h * (lowerLift * 0.42f)).coerceAtMost(h * 0.40f)
                        val lowerMask = Path().apply {
                            moveTo(top.x - 4f * unit, top.y + h + 4f * unit)
                            lineTo(top.x - 4f * unit, top.y + h - liftPx * 0.45f)
                            quadraticTo(
                                x,
                                top.y + h - liftPx * 1.45f,
                                top.x + w + 4f * unit,
                                top.y + h - liftPx * 0.45f,
                            )
                            lineTo(top.x + w + 4f * unit, top.y + h + 4f * unit)
                            close()
                        }
                        drawPath(lowerMask, FaceDark)
                    }

                    if (blink < 0.75f) {
                        val tilt = if (side == -1) face.browTiltLeft else face.browTiltRight
                        val browBaseY = eyeY - (if (surprised) 98f else 82f) * unit
                        val archLift = when {
                            skeptic && side == 1 -> 34f
                            skeptic && side == -1 -> 2f
                            surprised -> 30f
                            think && side == 1 -> 22f
                            bored -> -8f
                            else -> 10f
                        }
                        val brow = Path().apply {
                            moveTo(x - 42f * unit, browBaseY + (tilt * 16f + if (empathy) side * 5f else 0f) * unit)
                            quadraticTo(
                                x,
                                browBaseY - archLift * unit,
                                x + 42f * unit,
                                browBaseY + (-tilt * 16f + if (empathy) -side * 5f else 0f) * unit,
                            )
                        }
                        drawPath(brow, accent.copy(alpha = if (bored) 0.50f else 0.74f), style = Stroke(6f * unit, cap = StrokeCap.Round))
                    }
                }

                // Mouth rendering
                val mouthY = cy + 100f * unit
                val open = face.mouthOpen
                val width = (84f + face.smile * 44f - face.roundMouth * 39f) * unit
                when {
                    sleep -> {
                        val m = Path().apply {
                            moveTo(cx - 28f * unit, mouthY + 4f * unit)
                            quadraticTo(cx, mouthY + 12f * unit, cx + 28f * unit, mouthY + 4f * unit)
                        }
                        drawPath(m, accent.copy(alpha = 0.5f), style = Stroke(7f * unit, cap = StrokeCap.Round))
                    }
                    surprised && state.phase != ConversationPhase.SPEAKING -> {
                        drawRoundRect(
                            color = accent,
                            topLeft = Offset(cx - 20f * unit, mouthY - 22f * unit),
                            size = Size(40f * unit, 44f * unit),
                            cornerRadius = CornerRadius(20f * unit),
                        )
                    }
                    state.phase == ConversationPhase.SPEAKING && open > 0.06f -> {
                        val h = (12f + open * 71f) * unit
                        drawRoundRect(
                            accent,
                            Offset(cx - width / 2f, mouthY - h / 2f),
                            Size(width, h),
                            CornerRadius(minOf(width, h) / 2f),
                        )
                    }
                    bored -> {
                        drawLine(
                            color = accent.copy(alpha = 0.85f),
                            start = Offset(cx - 38f * unit, mouthY + 2f * unit),
                            end = Offset(cx + 38f * unit, mouthY + 2f * unit),
                            strokeWidth = 8f * unit,
                            cap = StrokeCap.Round,
                        )
                    }
                    else -> {
                        val curve = when {
                            think -> 4f
                            amused -> 32f
                            else -> 12f + face.smile * 24f
                        }
                        val skewY = face.mouthSkew * 14f * unit
                        val smilePath = Path().apply {
                            moveTo(cx - width / 2f, mouthY - skewY)
                            quadraticTo(cx, mouthY + curve * unit, cx + width / 2f, mouthY + skewY)
                        }
                        drawPath(smilePath, accent, style = Stroke(9f * unit, cap = StrokeCap.Round))
                    }
                }

                // Rosy cheek glow on amusement or listening
                if (!sleep && (amused || listen)) {
                    for (side in listOf(-1, 1)) {
                        drawRoundRect(
                            Color(0xFFF4A6BD).copy(alpha = if (amused) 0.58f else 0.28f),
                            Offset(cx + side * 214f * unit - 20f * unit, cy + 48f * unit),
                            Size(40f * unit, 10f * unit),
                            CornerRadius(5f * unit),
                        )
                    }
                }
            }

            if (activeVoice.isFallbackToAndroid && activeVoice.fallbackWarning != null) {
                Text(
                    activeVoice.fallbackWarning.orEmpty(),
                    color = Color(0xFFFFCF70),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally).clickable { activeSheet = RobotSheet.VOICE },
                )
            } else if (state.errorBanner != null) {
                Text(
                    state.errorBanner.orEmpty(),
                    color = Color(0xFFFFB4AB),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            } else if (state.settings.showCaptions && state.phase != ConversationPhase.IDLE &&
                !state.robotWaitingForWake && state.robotLookRequest == 0L
            ) {
                Text(
                    state.captionText,
                    color = FaceIce.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = onArm) { Text(if (state.robotArmed) "Disarm" else "Arm mic") }
                OutlinedButton(onClick = look, enabled = state.robotLookRequest == 0L) { Text("Look") }
                TextButton(onClick = { frontCamera = !frontCamera }, enabled = state.robotLookRequest == 0L) {
                    Text(if (frontCamera) "Front" else "Rear")
                }
                Button(onClick = onTalk) {
                    Text(
                        when {
                            state.robotLookRequest != 0L -> "Stop camera"
                            state.phase == ConversationPhase.LISTENING -> "Stop mic"
                            busy -> "Interrupt & talk"
                            else -> "Talk"
                        }
                    )
                }
                OutlinedButton(onClick = { viewModel.stopAllAudio() }) { Text("Stop") }
            }
        }
    }
}
