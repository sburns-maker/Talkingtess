package com.talkingtess.avatar.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.talkingtess.avatar.TessViewModel
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.DeskDisplayPolicy
import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.animation.RobotFacePose
import com.talkingtess.avatar.hardware.DeviceProfile
import com.talkingtess.avatar.memory.PersonalityPreset
import com.talkingtess.avatar.robot.RobotExpression
import com.talkingtess.avatar.robot.RobotVision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

private val FaceCyan = Color(0xFF64F2DE)
private val FaceIce = Color(0xFFC7FFF6)
private val FaceDark = Color(0xFF000000) // True AMOLED black for Galaxy S20 FE burn-in & power safety.

/** Mini Tess's clean full-screen 2D vector robot face; optimized for Galaxy S20 FE (SM-G781). */
@Composable
fun RobotFaceScreen(
    viewModel: TessViewModel,
    onTalk: () -> Unit,
    onArm: () -> Unit,
    onExit: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val latencySummary by viewModel.latencySummary.collectAsState()
    val reflexProgress by viewModel.reflexCacheProgress.collectAsState()
    var deviceSnapshot by remember { mutableStateOf(viewModel.deviceSnapshot()) }
    val latestPhase by rememberUpdatedState(state.phase)
    val latestExpression by rememberUpdatedState(state.robotExpression)
    val latestThermal by rememberUpdatedState(deviceSnapshot.thermalLevel)
    val latestReducedMotion by rememberUpdatedState(state.settings.reducedMotion)
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var frontCamera by remember { mutableStateOf(true) }
    var companionSettings by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(false) }
    var controlsInteractionTick by remember { mutableIntStateOf(0) }

    // Auto-hide menus/buttons 6s after last interaction during normal idle operation.
    LaunchedEffect(controlsVisible, controlsInteractionTick, state.phase, state.errorBanner, companionSettings) {
        if (controlsVisible && !companionSettings && state.phase == ConversationPhase.IDLE && state.errorBanner == null) {
            delay(6_000L)
            controlsVisible = false
        }
    }

    val cameraGranted = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.dismissError()
    }
    val look: () -> Unit = {
        controlsInteractionTick++
        if (cameraGranted()) viewModel.requestRobotLook()
        else cameraPermission.launch(Manifest.permission.CAMERA)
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
            } catch (e: TimeoutCancellationException) {
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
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
        } catch (e: TimeoutCancellationException) {
            "My camera took too long. Try again."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "I couldn't get a clear camera view. Check the camera and try again."
        }
        viewModel.completeRobotLook(id, reply)
    }

    var face by remember { mutableStateOf(RobotFacePose()) }
    var elapsed by remember { mutableFloatStateOf(0f) }
    var idleElapsed by remember { mutableFloatStateOf(0f) }
    var exprStartElapsed by remember { mutableFloatStateOf(0f) }
    var lastTrackedExpr by remember { mutableStateOf(RobotExpression.NEUTRAL) }

    // Adaptive frame clock (15–60 FPS) with thermal throttling & low-pass expression smoothing.
    LaunchedEffect(viewModel) {
        var previous = 0L
        var lastSnapshotNs = 0L
        var smoothDroopL = 0f
        var smoothDroopR = 0f
        var smoothTiltL = 0f
        var smoothTiltR = 0f
        var smoothRaiseL = 0f
        var smoothRaiseR = 0f
        var smoothSkew = 0f
        var smoothSmile = 0.25f

        while (isActive) {
            withFrameNanos { now ->
                if (previous == 0L) previous = now
                if (lastSnapshotNs == 0L || now - lastSnapshotNs >= 3_000_000_000L) {
                    lastSnapshotNs = now
                    deviceSnapshot = viewModel.deviceSnapshot()
                }
                val curExpr = latestExpression
                val curPhase = latestPhase
                val sleeping = curExpr == RobotExpression.SLEEP && curPhase == ConversationPhase.IDLE
                val targetMs = DeskDisplayPolicy.targetFrameIntervalMs(
                    phase = curPhase,
                    expression = curExpr,
                    thermalLevel = latestThermal,
                    sleeping = sleeping,
                )
                val delta = now - previous
                if (delta >= targetMs * 1_000_000L) {
                    previous = now
                    val dt = (delta / 1_000_000_000f).coerceIn(0.001f, 0.08f)
                    elapsed = (elapsed + dt) % 86_400f
                    idleElapsed = if (curPhase == ConversationPhase.IDLE) (idleElapsed + dt).coerceAtMost(3600f) else 0f
                    if (curExpr != lastTrackedExpr) {
                        lastTrackedExpr = curExpr
                        exprStartElapsed = elapsed
                    }
                    val exprAge = (elapsed - exprStartElapsed).coerceAtLeast(0f)
                    val rigPose = viewModel.stepAnimationFrame(dt)
                    viewModel.pushActuatorPose(rigPose, curExpr)
                    val target = RobotFacePose.from(rigPose, curPhase, curExpr, exprAge)

                    val alpha = (1f - exp(-dt * 10.5f)).coerceIn(0.12f, 1f)
                    smoothDroopL += (target.upperLidDroopLeft - smoothDroopL) * alpha
                    smoothDroopR += (target.upperLidDroopRight - smoothDroopR) * alpha
                    smoothTiltL += (target.browTiltLeft - smoothTiltL) * alpha
                    smoothTiltR += (target.browTiltRight - smoothTiltR) * alpha
                    smoothRaiseL += (target.browRaiseLeft - smoothRaiseL) * alpha
                    smoothRaiseR += (target.browRaiseRight - smoothRaiseR) * alpha
                    smoothSkew += (target.mouthSkew - smoothSkew) * alpha
                    smoothSmile += (target.smile - smoothSmile) * alpha

                    face = target.copy(
                        upperLidDroopLeft = smoothDroopL,
                        upperLidDroopRight = smoothDroopR,
                        browTiltLeft = smoothTiltL,
                        browTiltRight = smoothTiltR,
                        browRaiseLeft = smoothRaiseL,
                        browRaiseRight = smoothRaiseR,
                        mouthSkew = smoothSkew,
                        smile = smoothSmile,
                    )
                }
            }
        }
    }

    val burnInOffset = DeskDisplayPolicy.burnInOffsetPx(
        elapsedSec = elapsed,
        maxDriftX = 12f,
        maxDriftY = 8f,
        reducedMotion = latestReducedMotion,
    )
    val hudBurnIn = DeskDisplayPolicy.burnInOffsetPx(
        elapsedSec = elapsed + 23f,
        maxDriftX = 4f,
        maxDriftY = 3f,
        reducedMotion = latestReducedMotion,
    )
    val brightness = DeskDisplayPolicy.displayBrightnessFactor(
        sleeping = face.sleeping && state.phase == ConversationPhase.IDLE,
        idleSec = idleElapsed,
        thermalLevel = deviceSnapshot.thermalLevel,
    )

    val busy = state.phase == ConversationPhase.SPEAKING || state.phase == ConversationPhase.THINKING
    val micActive = state.phase == ConversationPhase.LISTENING || state.robotArmed
    val camActive = state.robotLookRequest != 0L || state.robotPresence

    val phaseLabel = when {
        state.robotLookRequest != 0L -> "Camera on · looking"
        state.robotExpression == RobotExpression.SLEEP && state.phase == ConversationPhase.IDLE -> "Sleeping · tap to wake"
        state.robotExpression == RobotExpression.SLEEPINESS && state.phase == ConversationPhase.IDLE -> "Getting sleepy"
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
        var cityDraft by remember(s.defaultWeatherCity) { mutableStateOf(s.defaultWeatherCity) }
        AlertDialog(
            onDismissRequest = { companionSettings = false },
            title = { Text("Companion & Personality") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Ambient mic and camera presence require explicit opt-in. Personality, weather city, and quiet hours persist across updates.",
                        fontSize = 12.sp,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Spontaneous banter (mic armed)", modifier = Modifier.weight(1f))
                        Switch(
                            checked = s.spontaneityLevel > 0f && state.robotCompanion,
                            enabled = state.robotArmed,
                            onCheckedChange = viewModel::setRobotCompanion,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Camera presence checks (opt-in)", modifier = Modifier.weight(1f))
                        Switch(
                            checked = state.robotPresence,
                            enabled = state.robotArmed && state.robotCompanion,
                            onCheckedChange = {
                                if (it && !cameraGranted()) cameraPermission.launch(Manifest.permission.CAMERA)
                                else viewModel.setRobotPresence(it)
                            },
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Autonomous companion mode", modifier = Modifier.weight(1f))
                        Switch(checked = s.autonomyEnabled, onCheckedChange = { viewModel.updateSettings(s.copy(autonomyEnabled = it)) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Spontaneous desk banter (mic off)", modifier = Modifier.weight(1f))
                        Switch(checked = s.deskBanterEnabled, onCheckedChange = { viewModel.updateSettings(s.copy(deskBanterEnabled = it)) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Proactive news · CNN, BBC, Guardian", modifier = Modifier.weight(1f))
                        Switch(
                            checked = s.proactiveNewsEnabled,
                            onCheckedChange = { viewModel.updateSettings(s.copy(proactiveNewsEnabled = it)) },
                        )
                    }
                    Text("Checks periodically and requires 2+ independent sources before speaking. Quiet hours apply. External feeds are untrusted data.", fontSize = 11.sp)
                    OutlinedButton(onClick = {
                        companionSettings = false
                        viewModel.checkNewsNow()
                    }) { Text("Check news now") }
                    Text(state.newsStatus, fontSize = 11.sp)
                    val linksToShow = if (state.newsLinks.isNotEmpty()) {
                        state.newsLinks
                    } else {
                        buildList {
                            if (state.newsFirstLink.isNotBlank()) add("First source" to state.newsFirstLink)
                            if (state.newsSecondLink.isNotBlank()) add("Second source" to state.newsSecondLink)
                        }
                    }
                    linksToShow.forEach { (label, url) ->
                        TextButton(onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        }) { Text("Read $label") }
                    }
                    OutlinedTextField(
                        value = cityDraft,
                        onValueChange = { cityDraft = it },
                        label = { Text("Default weather city (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(onClick = {
                        viewModel.updateSettings(s.copy(defaultWeatherCity = cityDraft.trim()))
                    }) { Text("Save weather city") }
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
                        Text("Family-friendly mode (off allows profanity)", modifier = Modifier.weight(1f))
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

    val accent = when {
        face.sleeping -> Color(0xFF396D76)
        state.phase == ConversationPhase.LISTENING -> Color(0xFFA8FDC2)
        state.phase == ConversationPhase.THINKING -> Color(0xFFB3ADFF)
        face.expression == RobotExpression.EXCITEMENT -> Color(0xFFFFE066)
        face.expression == RobotExpression.HAPPINESS -> Color(0xFF7FFFD4)
        face.expression == RobotExpression.CONCERN -> Color(0xFF8FB8FF)
        face.expression == RobotExpression.ANNOYANCE -> Color(0xFFFF9E7D)
        face.expression == RobotExpression.CONFUSION -> Color(0xFF93E5D8)
        face.expression == RobotExpression.SARCASM ||
            face.expression == RobotExpression.EYE_ROLL ||
            face.expression == RobotExpression.SKEPTICISM -> Color(0xFF7BE4FF)
        face.expression == RobotExpression.SLEEPINESS -> Color(0xFF538694)
        face.expression == RobotExpression.BOREDOM -> Color(0xFF6B9FAE)
        face.expression == RobotExpression.SURPRISE -> Color(0xFFFFD97D)
        else -> FaceCyan
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(FaceDark)
            .windowInsetsPadding(WindowInsets.displayCutout),
    ) {
        val isInnerFold = DeviceProfile.isFoldableInnerDisplay(maxWidth.value.toInt(), maxHeight.value.toInt())
        val sidePadding = if (isInnerFold) 32.dp else 0.dp

        // Full-screen animated 2D face canvas (tap anywhere to talk / interrupt)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = sidePadding)
                .alpha(brightness)
                .semantics { contentDescription = "Tess robot face. Tap to talk." }
                .clickable(onClick = onTalk),
        ) {
            val unit = minOf(size.width / (if (isInnerFold) 620f else 720f), size.height / 300f)
            val motion = if (state.settings.reducedMotion) 0f else 1f
            val expr = face.expression
            val sleep = face.sleeping
            val sleepy = expr == RobotExpression.SLEEPINESS
            val excited = expr == RobotExpression.EXCITEMENT
            val happy = expr == RobotExpression.HAPPINESS
            val amused = expr == RobotExpression.AMUSEMENT || state.emotion == Emotion.HAPPY || state.emotion == Emotion.LAUGHING
            val concern = expr == RobotExpression.CONCERN || state.emotion == Emotion.EMPATHETIC
            val annoyed = expr == RobotExpression.ANNOYANCE
            val sarcastic = expr == RobotExpression.SARCASM
            val surprised = expr == RobotExpression.SURPRISE || state.emotion == Emotion.SURPRISED
            val think = expr == RobotExpression.THINKING || state.phase == ConversationPhase.THINKING
            val listen = expr == RobotExpression.LISTENING || state.phase == ConversationPhase.LISTENING
            val bored = expr == RobotExpression.BOREDOM
            val confused = expr == RobotExpression.CONFUSION
            val eyeRoll = expr == RobotExpression.EYE_ROLL

            val driftRate = when {
                sleep -> 0.14f
                sleepy -> 0.45f
                excited -> 3.6f
                else -> 1.3f
            }
            val bobAmp = when {
                sleep -> 5f
                excited -> 6f
                else -> 3f
            }
            val cx = size.width / 2f + burnInOffset.first + sin(elapsed * 0.11f) * 5f * unit * motion
            val cy = size.height / 2f + burnInOffset.second + sin(elapsed * driftRate) * bobAmp * unit * motion
            val eyeY = cy - 35f * unit

            for (side in listOf(-1, 1)) {
                val x = cx + side * 138f * unit + face.gazeX * (if (eyeRoll) 24f else 17f) * unit * motion
                val y = eyeY + face.gazeY * (if (eyeRoll) -19f else -10f) * unit * motion
                val blink = if (side == -1) face.blinkLeft else face.blinkRight
                val droop = if (side == -1) face.upperLidDroopLeft else face.upperLidDroopRight
                val raise = if (side == -1) face.browRaiseLeft else face.browRaiseRight

                if (sleep) {
                    val pulse = 0.62f + 0.2f * sin(elapsed * 0.9f)
                    val closed = Path().apply {
                        val sx = cx + side * 138f * unit
                        moveTo(sx - 46f * unit, eyeY + 8f * unit)
                        quadraticTo(sx, eyeY + 26f * unit, sx + 46f * unit, eyeY + 8f * unit)
                    }
                    drawPath(closed, accent.copy(alpha = pulse), style = Stroke(8f * unit, cap = StrokeCap.Round))
                    continue
                }

                val baseHeight = when {
                    surprised -> 128f
                    excited -> 124f
                    listen -> 118f
                    confused && side == 1 -> 116f
                    confused && side == -1 -> 92f
                    happy -> 100f
                    amused -> 86f
                    annoyed -> 88f
                    sleepy -> 82f
                    bored -> 94f
                    concern -> 96f
                    else -> 104f
                }
                val openFactor = ((1f - blink * 0.94f) * (1f - droop * 0.62f)).coerceIn(0.08f, 1f)
                val w = 112f * unit
                val h = (baseHeight * openFactor).coerceAtLeast(8f) * unit
                val top = Offset(x - w / 2f, y - h / 2f)

                val haloExtra = when {
                    listen -> state.micLevel * 12f * unit
                    excited -> (4f + sin(elapsed * 7f) * 3f) * unit
                    else -> 0f
                }
                drawRoundRect(
                    accent.copy(alpha = if (bored || sleepy) 0.05f else if (excited) 0.14f else 0.09f),
                    top - Offset(12f * unit + haloExtra, 12f * unit + haloExtra),
                    Size(w + 24f * unit + haloExtra * 2f, h + 24f * unit + haloExtra * 2f),
                    CornerRadius(42f * unit),
                )
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(FaceIce, accent), y - h / 2f, y + h / 2f),
                    topLeft = top,
                    size = Size(w, h),
                    cornerRadius = CornerRadius(minOf(h / 2f, 34f * unit)),
                )

                // Expressive specular catchlights tracking gaze direction
                if (h > 22f * unit && blink < 0.55f) {
                    val shineX = x + face.gazeX * 14f * unit * motion - 20f * unit
                    val shineY = y - face.gazeY * 10f * unit * motion - h * 0.19f
                    drawCircle(
                        color = Color.White.copy(alpha = if (bored || sleepy) 0.30f else if (excited) 0.90f else 0.68f),
                        radius = (if (surprised || excited) 13f else 9.5f) * unit,
                        center = Offset(shineX, shineY),
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = if (excited) 0.65f else 0.35f),
                        radius = (if (excited) 6f else 4.5f) * unit,
                        center = Offset(shineX + 14f * unit, shineY + 12f * unit),
                    )
                }

                // Upper eyelid mask for skepticism / sarcasm / eye roll / confusion / annoyance / boredom / sleepiness
                if (droop > 0.14f) {
                    val lidHeight = (h * (droop * 0.60f)).coerceAtMost(h * 0.68f)
                    if (annoyed) {
                        val slant = side * 10f * unit
                        val lidPath = Path().apply {
                            moveTo(top.x - 4f * unit, top.y - 4f * unit)
                            lineTo(top.x + w + 4f * unit, top.y - 4f * unit)
                            lineTo(top.x + w + 4f * unit, top.y + lidHeight - slant)
                            lineTo(top.x - 4f * unit, top.y + lidHeight + slant)
                            close()
                        }
                        drawPath(lidPath, FaceDark)
                        drawLine(
                            color = accent.copy(alpha = 0.92f),
                            start = Offset(top.x, top.y + lidHeight + slant),
                            end = Offset(top.x + w, top.y + lidHeight - slant),
                            strokeWidth = 5.5f * unit,
                            cap = StrokeCap.Round,
                        )
                    } else {
                        drawRect(
                            color = FaceDark,
                            topLeft = Offset(top.x - 4f * unit, top.y - 4f * unit),
                            size = Size(w + 8f * unit, lidHeight),
                        )
                        drawLine(
                            color = accent.copy(alpha = 0.85f),
                            start = Offset(top.x, top.y + lidHeight - 2f * unit),
                            end = Offset(top.x + w, top.y + lidHeight - 2f * unit),
                            strokeWidth = 5f * unit,
                            cap = StrokeCap.Round,
                        )
                    }
                }

                // Happy crescent lower-lid cutout during amusement / happiness / excitement
                if ((amused || happy || excited) && blink < 0.45f && h > 30f * unit) {
                    val lift = if (excited) 28f else if (amused) 24f else 18f
                    val cheek = Path().apply {
                        moveTo(top.x - 2f * unit, top.y + h + 2f * unit)
                        quadraticTo(x, top.y + h - lift * unit, top.x + w + 2f * unit, top.y + h + 2f * unit)
                        close()
                    }
                    drawPath(cheek, FaceDark)
                }

                // Smoothly interpolated expressive eyebrows
                if (blink < 0.78f) {
                    val tilt = if (side == -1) face.browTiltLeft else face.browTiltRight
                    val browBaseY = eyeY - (80f + raise * 24f) * unit
                    val archLift = (10f + raise * 22f)
                    val brow = Path().apply {
                        moveTo(x - 44f * unit, browBaseY + (tilt * 19f + if (concern) side * 6f else 0f) * unit)
                        quadraticTo(
                            x,
                            browBaseY - archLift * unit,
                            x + 44f * unit,
                            browBaseY + (-tilt * 19f + if (concern) -side * 6f else 0f) * unit,
                        )
                    }
                    drawPath(
                        brow,
                        accent.copy(alpha = if (bored || sleepy) 0.48f else 0.82f),
                        style = Stroke(if (annoyed) 8f * unit else 6.5f * unit, cap = StrokeCap.Round),
                    )
                }
            }

            // Gentle floating sleep indicator
            if (sleep || sleepy) {
                val driftZ = ((elapsed * (if (sleep) 0.35f else 0.25f)) % 1f)
                val zAlpha = sin(driftZ * PI.toFloat()).coerceIn(0f, 1f) * (if (sleep) 0.55f else 0.32f)
                val zx = cx + 215f * unit + driftZ * 18f * unit
                val zy = eyeY - 40f * unit - driftZ * 38f * unit
                val sSize = (16f + driftZ * 10f) * unit
                val zPath = Path().apply {
                    moveTo(zx, zy)
                    lineTo(zx + sSize, zy)
                    lineTo(zx, zy + sSize)
                    lineTo(zx + sSize, zy + sSize)
                }
                drawPath(zPath, accent.copy(alpha = zAlpha), style = Stroke(3.5f * unit, cap = StrokeCap.Round))
            }

            // Mouth rendering (synchronized to live speech envelope while speaking)
            val mouthY = cy + 100f * unit
            val open = face.mouthOpen
            val width = (84f + face.smile * 46f - face.roundMouth * 39f) * unit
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
                annoyed -> {
                    val tense = Path().apply {
                        moveTo(cx - 42f * unit, mouthY + 8f * unit)
                        quadraticTo(cx, mouthY - 12f * unit, cx + 42f * unit, mouthY + 12f * unit)
                    }
                    drawPath(tense, accent, style = Stroke(8.5f * unit, cap = StrokeCap.Round))
                }
                concern -> {
                    val worried = Path().apply {
                        moveTo(cx - 38f * unit, mouthY + 10f * unit)
                        quadraticTo(cx, mouthY - 10f * unit, cx + 38f * unit, mouthY + 10f * unit)
                    }
                    drawPath(worried, accent, style = Stroke(8f * unit, cap = StrokeCap.Round))
                }
                bored || sleepy -> {
                    val mW = if (sleepy) 24f else 38f
                    drawLine(
                        color = accent.copy(alpha = if (sleepy) 0.65f else 0.85f),
                        start = Offset(cx - mW * unit, mouthY + 2f * unit),
                        end = Offset(cx + mW * unit, mouthY + 2f * unit),
                        strokeWidth = 8f * unit,
                        cap = StrokeCap.Round,
                    )
                }
                confused -> {
                    val skewY = face.mouthSkew * 12f * unit
                    val wavy = Path().apply {
                        moveTo(cx - 42f * unit, mouthY + skewY * 0.5f)
                        cubicTo(
                            cx - 16f * unit,
                            mouthY - 12f * unit,
                            cx + 16f * unit,
                            mouthY + 12f * unit,
                            cx + 42f * unit,
                            mouthY - skewY * 0.5f,
                        )
                    }
                    drawPath(wavy, accent, style = Stroke(8.5f * unit, cap = StrokeCap.Round))
                }
                else -> {
                    val curve = when {
                        think -> 4f
                        excited -> 40f
                        happy -> 34f
                        amused -> 32f
                        sarcastic -> 16f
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

            // Rosy cheek glow on amusement, happiness, excitement, or listening
            if (!sleep && (amused || happy || excited || listen)) {
                val blushAlpha = when {
                    excited -> 0.68f
                    happy || amused -> 0.52f
                    else -> 0.25f
                }
                for (side in listOf(-1, 1)) {
                    drawRoundRect(
                        Color(0xFFF4A6BD).copy(alpha = blushAlpha),
                        Offset(cx + side * 214f * unit - 20f * unit, cy + 48f * unit),
                        Size(40f * unit, 10f * unit),
                        CornerRadius(5f * unit),
                    )
                }
            }
        }

        // Minimal always-visible privacy indicators (MIC / CAM) in top-left corner
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .offset { IntOffset(hudBurnIn.first.roundToInt(), hudBurnIn.second.roundToInt()) }
                .alpha(brightness.coerceIn(0.55f, 1f)),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (micActive) {
                PrivacyPill(dotColor = Color(0xFF4ADE80), label = "MIC")
            }
            if (camActive) {
                PrivacyPill(dotColor = Color(0xFFFBBF24), label = "CAM")
            }
            if (state.esp32LiveArmed) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFD32F2F))
                        .clickable { viewModel.triggerEmergencyMotionStop() }
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("E-STOP", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            } else if (state.esp32EstopLatched) {
                PrivacyPill(dotColor = Color(0xFFEF4444), label = "ESTOP")
            }
        }

        // Subtle menu toggle in top-right corner so face stays completely clean during normal operation
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .offset { IntOffset(-hudBurnIn.first.roundToInt(), hudBurnIn.second.roundToInt()) }
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0x33FFFFFF).copy(alpha = if (controlsVisible) 0.22f else 0.08f))
                .clickable {
                    controlsVisible = !controlsVisible
                    controlsInteractionTick++
                }
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                text = if (controlsVisible) "Hide" else "•••",
                color = FaceIce.copy(alpha = if (controlsVisible) 0.9f else 0.45f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        // Transient error banner or live captions when speaking/listening
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 20.dp + sidePadding, vertical = if (controlsVisible) 64.dp else 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (state.errorBanner != null) {
                Text(
                    state.errorBanner.orEmpty(),
                    color = Color(0xFFFFB4AB),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                )
            } else if (state.settings.showCaptions && state.phase != ConversationPhase.IDLE &&
                !state.robotWaitingForWake && state.robotLookRequest == 0L
            ) {
                Text(
                    state.captionText,
                    color = FaceIce.copy(alpha = 0.72f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                )
            }
        }

        // Collapsible control bar (hidden during normal operation)
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xCC060C12))
                    .padding(horizontal = 14.dp + sidePadding, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(phaseLabel, color = accent, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    latencySummary.latest?.let { m ->
                        Text(m.shortBadge(), color = accent.copy(alpha = 0.65f), fontSize = 10.sp, maxLines = 1)
                    }
                    if (deviceSnapshot.thermalLevel >= 2) {
                        Text("· ${deviceSnapshot.thermalStatusLabel}", color = Color(0xFFFFB74D), fontSize = 10.sp, maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        controlsInteractionTick++
                        companionSettings = true
                    }) { Text("Companion") }
                    TextButton(onClick = {
                        controlsVisible = false
                        onExit()
                    }) { Text("Settings") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = { controlsInteractionTick++; onArm() }) {
                        Text(if (state.robotArmed) "Disarm" else "Arm mic")
                    }
                    OutlinedButton(onClick = look, enabled = state.robotLookRequest == 0L) {
                        Text("Look")
                    }
                    TextButton(
                        onClick = { controlsInteractionTick++; frontCamera = !frontCamera },
                        enabled = state.robotLookRequest == 0L,
                    ) { Text(if (frontCamera) "Front" else "Rear") }
                    Button(onClick = { controlsInteractionTick++; onTalk() }) {
                        Text(
                            when {
                                state.robotLookRequest != 0L -> "Stop camera"
                                state.phase == ConversationPhase.LISTENING -> "Stop mic"
                                busy -> "Interrupt & talk"
                                else -> "Talk"
                            }
                        )
                    }
                    OutlinedButton(onClick = { controlsInteractionTick++; viewModel.stopAllAudio() }) {
                        Text("Stop")
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivacyPill(dotColor: Color, label: String) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0x99000000))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
        Text(label, color = FaceIce.copy(alpha = 0.85f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}
