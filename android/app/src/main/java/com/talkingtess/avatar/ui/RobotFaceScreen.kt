package com.talkingtess.avatar.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

private val FaceCyan = Color(0xFF64F2DE)
private val FaceIce = Color(0xFFC7FFF6)
private val FaceDark = Color(0xFF000000) // True AMOLED black for Galaxy S20 FE burn-in & power safety.

/** Mini Tess's lightweight vector robot screen; optimized for Galaxy S20 FE (SM-G781) and Galaxy Z Fold 6. */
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

    val cameraGranted = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.dismissError()
    }
    val look: () -> Unit = {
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

                    val alpha = (1f - kotlin.math.exp(-dt * 11f)).coerceIn(0.12f, 1f)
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
                    Text("Checks ~every 20 min and requires 2+ independent sources before speaking. No camera or mic required. Quiet hours apply. External feeds are treated as untrusted data.", fontSize = 11.sp)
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
        face.expression == RobotExpression.CONFUSION -> Color(0xFF93E5D8)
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
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        val isInnerFold = DeviceProfile.isFoldableInnerDisplay(maxWidth.value.toInt(), maxHeight.value.toInt())
        val sidePadding = if (isInnerFold) 32.dp else 0.dp

        Column(modifier = Modifier.fillMaxSize().padding(horizontal = sidePadding)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(hudBurnIn.first.roundToInt(), hudBurnIn.second.roundToInt()) }
                    .alpha(brightness.coerceIn(0.45f, 1f)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("T E S S", color = FaceIce, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = { companionSettings = true }) {
                    Text(if (state.robotCompanion) "Companion on" else "Companion")
                }
                latencySummary.latest?.let { m ->
                    Text(
                        text = m.shortBadge(),
                        color = accent.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                if (deviceSnapshot.thermalLevel >= 2) {
                    Text(
                        text = " · ${deviceSnapshot.thermalStatusLabel}",
                        color = Color(0xFFFFB74D).copy(alpha = 0.85f),
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(phaseLabel, color = accent, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onExit) { Text("Settings") }
            }

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .alpha(brightness)
                    .semantics { contentDescription = "Tess robot face. Tap to talk." }
                    .clickable(onClick = onTalk),
            ) {
                val unit = minOf(size.width / (if (isInnerFold) 620f else 720f), size.height / 300f)
                val motion = if (state.settings.reducedMotion) 0f else 1f
                val driftRate = if (face.sleeping) 0.14f else 1.3f
                val cx = size.width / 2f + burnInOffset.first + sin(elapsed * 0.11f) * 5f * unit * motion
                val cy = size.height / 2f + burnInOffset.second + sin(elapsed * driftRate) * (if (face.sleeping) 5f else 3f) * unit * motion
                val eyeY = cy - 35f * unit

                val expr = face.expression
                val amused = expr == RobotExpression.AMUSEMENT || state.emotion == Emotion.HAPPY || state.emotion == Emotion.LAUGHING
                val empathy = state.emotion == Emotion.EMPATHETIC
                val surprised = expr == RobotExpression.SURPRISE || state.emotion == Emotion.SURPRISED
                val think = expr == RobotExpression.THINKING || state.phase == ConversationPhase.THINKING
                val listen = expr == RobotExpression.LISTENING || state.phase == ConversationPhase.LISTENING
                val bored = expr == RobotExpression.BOREDOM
                val confused = expr == RobotExpression.CONFUSION
                val eyeRoll = expr == RobotExpression.EYE_ROLL
                val sleep = face.sleeping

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
                        listen -> 118f
                        confused && side == 1 -> 116f
                        confused && side == -1 -> 92f
                        amused -> 86f
                        bored -> 94f
                        empathy -> 91f
                        else -> 104f
                    }
                    val openFactor = ((1f - blink * 0.94f) * (1f - droop * 0.60f)).coerceIn(0.08f, 1f)
                    val w = 112f * unit
                    val h = (baseHeight * openFactor).coerceAtLeast(8f) * unit
                    val top = Offset(x - w / 2f, y - h / 2f)

                    // Subtle halo (reacts slightly to live mic RMS while listening)
                    val haloExtra = if (listen) state.micLevel * 12f * unit else 0f
                    drawRoundRect(
                        accent.copy(alpha = if (bored) 0.05f else 0.09f),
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

                    // Expressive specular catchlight tracking gaze direction
                    if (h > 22f * unit && blink < 0.55f) {
                        val shineX = x + face.gazeX * 14f * unit * motion - 20f * unit
                        val shineY = y - face.gazeY * 10f * unit * motion - h * 0.19f
                        drawCircle(
                            color = Color.White.copy(alpha = if (bored) 0.35f else 0.68f),
                            radius = (if (surprised) 12f else 9.5f) * unit,
                            center = Offset(shineX, shineY),
                        )
                        drawCircle(
                            color = Color.White.copy(alpha = 0.35f),
                            radius = 4.5f * unit,
                            center = Offset(shineX + 14f * unit, shineY + 12f * unit),
                        )
                    }

                    // Dark upper eyelid mask for skepticism / eye roll / confusion / boredom
                    if (droop > 0.14f) {
                        val lidHeight = (h * (droop * 0.58f)).coerceAtMost(h * 0.64f)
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

                    // Happy crescent lower-lid cutout during amusement / laughter
                    if (amused && blink < 0.45f && h > 30f * unit) {
                        val cheek = Path().apply {
                            moveTo(top.x - 2f * unit, top.y + h + 2f * unit)
                            quadraticTo(x, top.y + h - 24f * unit, top.x + w + 2f * unit, top.y + h + 2f * unit)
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
                            moveTo(x - 44f * unit, browBaseY + (tilt * 18f + if (empathy) side * 5f else 0f) * unit)
                            quadraticTo(
                                x,
                                browBaseY - archLift * unit,
                                x + 44f * unit,
                                browBaseY + (-tilt * 18f + if (empathy) -side * 5f else 0f) * unit,
                            )
                        }
                        drawPath(
                            brow,
                            accent.copy(alpha = if (bored) 0.50f else 0.78f),
                            style = Stroke(6.5f * unit, cap = StrokeCap.Round),
                        )
                    }
                }

                // Gentle floating sleep indicator
                if (sleep) {
                    val driftZ = ((elapsed * 0.35f) % 1f)
                    val zAlpha = sin(driftZ * PI.toFloat()).coerceIn(0f, 1f) * 0.55f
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
                    confused -> {
                        // Wavy puzzled mouth for confusion expression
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

            if (state.errorBanner != null) {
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
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(-hudBurnIn.first.roundToInt(), -hudBurnIn.second.roundToInt()) }
                    .alpha(brightness.coerceIn(0.55f, 1f)),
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
