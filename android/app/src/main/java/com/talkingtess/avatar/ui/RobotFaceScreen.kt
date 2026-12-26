package com.talkingtess.avatar.ui

import android.Manifest
import android.content.pm.PackageManager
import android.view.Surface
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.talkingtess.avatar.robot.RobotVision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.talkingtess.avatar.TessViewModel
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.animation.RobotFacePose
import kotlin.math.sin
import kotlinx.coroutines.isActive

private val FaceCyan = Color(0xFF64F2DE)
private val FaceIce = Color(0xFFC7FFF6)
private val FaceDark = Color(0xFF071019)

/** Mini Tess's lightweight screen; vision runs only on explicit request. */
@Composable
fun RobotFaceScreen(
    viewModel: TessViewModel,
    onTalk: () -> Unit,
    onArm: () -> Unit,
    onExit: () -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val latestPhase by rememberUpdatedState(state.phase)
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var frontCamera by remember { mutableStateOf(true) }
    var companionSettings by remember { mutableStateOf(false) }
    val cameraGranted = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Request permission separately from capture so backgrounding the permission dialog never silently captures.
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
    var elapsed by remember { mutableStateOf(0f) }

    // Frame-clock driven; no busy loop and no renderer when the screen leaves composition.
    // Reuse the existing audio-driven rig, sampled at about 30 FPS.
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
                    face = RobotFacePose.from(viewModel.stepAnimationFrame(dt), latestPhase)
                }
            }
        }
    }

    val busy = state.phase == ConversationPhase.SPEAKING || state.phase == ConversationPhase.THINKING
    val phaseLabel = when {
        state.robotLookRequest != 0L -> "Camera on · looking"
        state.robotArmed && state.robotWaitingForWake && state.phase == ConversationPhase.LISTENING -> "Mic on · Hey Tess"
        else -> when (state.phase) {
        ConversationPhase.IDLE -> if (state.statusText.startsWith("Wake session ended")) "Tap Arm to resume" else if (state.robotArmed) "Armed" else "Ready"
        ConversationPhase.LISTENING -> "Listening"
        ConversationPhase.THINKING -> "Thinking"
        ConversationPhase.SPEAKING -> "Speaking"
        }
    }
    if (companionSettings) {
        AlertDialog(
            onDismissRequest = { companionSettings = false },
            title = { Text("Companion behavior") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Arm the mic first. These choices last only for the current 10-minute session.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Spontaneous banter", modifier = Modifier.weight(1f))
                        Switch(checked = state.robotCompanion, enabled = state.robotArmed,
                            onCheckedChange = viewModel::setRobotCompanion)
                    }
                    Text("May make a playful remark after hearing Alexa or after a few quiet minutes. No room speech sent to the brain for these remarks.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Camera presence checks", modifier = Modifier.weight(1f))
                        Switch(checked = state.robotPresence, enabled = state.robotArmed && state.robotCompanion,
                            onCheckedChange = {
                                if (it && !cameraGranted()) cameraPermission.launch(Manifest.permission.CAMERA)
                                else viewModel.setRobotPresence(it)
                            })
                    }
                    Text("Optional local snapshot about every 90 seconds when idle. No pictures saved or uploaded. Grant camera permission first, then re-arm and enable. Unsolicited remarks and scans are quiet from 10 PM to 7 AM.")
                }
            },
            confirmButton = { TextButton(onClick = { companionSettings = false }) { Text("Done") } }
        )
    }
    val accent = when (state.phase) {
        ConversationPhase.LISTENING -> Color(0xFFA8FDC2)
        ConversationPhase.THINKING -> Color(0xFFB3ADFF)
        else -> FaceCyan
    }

    Column(
        modifier = Modifier.fillMaxSize().background(FaceDark)
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("T E S S", color = FaceIce, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            TextButton(onClick = { companionSettings = true }) {
                Text(if (state.robotCompanion) "Companion on" else "Companion")
            }
            Spacer(Modifier.weight(1f))
            Text(phaseLabel, color = accent, fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onExit) { Text("Exit robot") }
        }

        Canvas(
            modifier = Modifier.weight(1f).fillMaxWidth()
                .semantics { contentDescription = "Tess robot face. Tap to talk." }
                .clickable(onClick = onTalk),
        ) {
            val unit = minOf(size.width / 720f, size.height / 300f)
            val motion = if (state.settings.reducedMotion) 0f else 1f
            // Very small pose translation also varies OLED pixel placement over time.
            val cx = size.width / 2f + sin(elapsed * 0.11f) * 6f * unit * motion
            val cy = size.height / 2f + sin(elapsed * 1.3f) * 3f * unit * motion
            val eyeY = cy - 35f * unit
            val happy = state.emotion == Emotion.HAPPY || state.emotion == Emotion.LAUGHING
            val empathy = state.emotion == Emotion.EMPATHETIC
            val surprised = state.emotion == Emotion.SURPRISED
            val think = state.phase == ConversationPhase.THINKING
            val listen = state.phase == ConversationPhase.LISTENING
            val playful = state.emotion == Emotion.PLAYFUL
            val idleSideEye = playful && !think && !listen
            val gaze = if (idleSideEye) 0.8f else if (think) 0.55f + face.gazeX * 0.22f else face.gazeX * 0.6f

            for (side in listOf(-1, 1)) {
                val x = cx + side * 138f * unit + gaze * 14f * unit * motion
                val y = eyeY + face.gazeY * -9f * unit * motion
                val blink = if (side == -1) face.blinkLeft else face.blinkRight
                val baseHeight = when {
                    surprised || listen -> 119f
                    playful -> if (side == -1) 58f else 96f
                    happy -> 83f
                    empathy -> 91f
                    else -> 104f
                }
                val w = 112f * unit
                val h = (baseHeight * (1f - blink * 0.94f)).coerceAtLeast(6f) * unit
                val top = Offset(x - w / 2f, y - h / 2f)
                drawRoundRect(accent.copy(alpha = 0.08f), top - Offset(12f * unit, 12f * unit),
                    Size(w + 24f * unit, h + 24f * unit), CornerRadius(42f * unit))
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(FaceIce, accent), y - h / 2f, y + h / 2f),
                    topLeft = top, size = Size(w, h), cornerRadius = CornerRadius(minOf(h / 2f, 34f * unit)),
                )
                if (blink < 0.75f) {
                    val browY = eyeY - 80f * unit
                    val brow = Path().apply {
                        moveTo(x - 42f * unit, browY + if (empathy) side * 5f * unit else 0f)
                        quadraticBezierTo(x, browY - (if (playful && side == 1) 36f else if (surprised || think) 21f else 10f) * unit,
                            x + 42f * unit, browY + if (empathy) -side * 5f * unit else 0f)
                    }
                    drawPath(brow, accent.copy(alpha = 0.65f), style = Stroke(6f * unit, cap = StrokeCap.Round))
                }
            }

            val mouthY = cy + 100f * unit
            val open = face.mouthOpen
            val width = (84f + face.smile * 44f - face.roundMouth * 39f) * unit
            if (state.phase == ConversationPhase.SPEAKING && open > 0.06f) {
                val h = (12f + open * 71f) * unit
                drawRoundRect(
                    accent, Offset(cx - width / 2f, mouthY - h / 2f),
                    Size(width, h), CornerRadius(minOf(width, h) / 2f),
                )
            } else {
                val curve = if (think) 4f else 12f + face.smile * 24f
                val smile = Path().apply {
                    moveTo(cx - width / 2f, mouthY + if (playful) 8f * unit else 0f)
                    quadraticBezierTo(cx, mouthY + curve * unit, cx + width / 2f, mouthY - if (playful) 9f * unit else 0f)
                }
                drawPath(smile, accent, style = Stroke(9f * unit, cap = StrokeCap.Round))
            }

            if (happy || listen) {
                for (side in listOf(-1, 1)) {
                    drawRoundRect(
                        Color(0xFFF4A6BD).copy(alpha = if (happy) 0.58f else 0.29f),
                        Offset(cx + side * 214f * unit - 20f * unit, cy + 48f * unit),
                        Size(40f * unit, 10f * unit), CornerRadius(5f * unit),
                    )
                }
            }
        }

        if (state.errorBanner != null) {
            Text(state.errorBanner.orEmpty(), color = Color(0xFFFFB4AB), maxLines = 1,
                overflow = TextOverflow.Ellipsis, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
        } else if (state.settings.showCaptions && state.phase != ConversationPhase.IDLE && !state.robotWaitingForWake && state.robotLookRequest == 0L) {
            Text(state.captionText, color = FaceIce.copy(alpha = 0.72f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onArm) { Text(if (state.robotArmed) "Disarm" else "Arm mic") }
            OutlinedButton(onClick = look, enabled = state.robotLookRequest == 0L) { Text("Look") }
            TextButton(onClick = { frontCamera = !frontCamera }, enabled = state.robotLookRequest == 0L) { Text(if (frontCamera) "Front" else "Rear") }

            Button(onClick = onTalk) {
                Text(when {
                    state.robotLookRequest != 0L -> "Stop camera"
                    state.phase == ConversationPhase.LISTENING -> "Stop mic"
                    busy -> "Interrupt & talk"
                    else -> "Talk"
                })
            }
            OutlinedButton(onClick = {
                viewModel.stopAllAudio()
            }) { Text("Stop") }
        }
    }
}
