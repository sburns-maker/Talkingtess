package com.talkingtess.avatar.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.talkingtess.avatar.CallUiState
import com.talkingtess.avatar.R
import com.talkingtess.avatar.TessViewModel
import com.talkingtess.avatar.ai.CloudUsageSnapshot
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.diagnostics.LatencySummary
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.llm.LlmPerformanceStats
import com.talkingtess.avatar.llm.LocalModelCatalog
import com.talkingtess.avatar.llm.ModelDownloadState
import com.talkingtess.avatar.llm.ModelDownloadStatus
import com.talkingtess.avatar.memory.BackendMode
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.GraphicsQuality
import com.talkingtess.avatar.memory.PersonalityPreset
import com.talkingtess.avatar.renderer.AvatarSessionGuard
import com.talkingtess.avatar.renderer.TessFilamentRenderer
import com.talkingtess.avatar.speech.KokoroVoiceCatalog
import com.talkingtess.avatar.speech.NeuralTtsStats
import com.talkingtess.avatar.speech.ReflexCacheProgress
import com.talkingtess.avatar.speech.VoiceDownloadState
import com.talkingtess.avatar.speech.VoiceDownloadStatus
import java.util.Locale
import kotlin.math.roundToInt

private val GlassDark = Color(0xA6101720)
private val GlassBorder = Color(0x38FFFFFF)
private val AccentTeal = Color(0xFF8BC4C9)
private val AccentRose = Color(0xFFE07A82)
private val AccentAmber = Color(0xFFE6C27A)
private val TextPrimary = Color(0xFFF3F6F9)
private val TextSecondary = Color(0xFFB5C2CE)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoCallScreen(
    viewModel: TessViewModel,
    onRequestMicPermissionAndTalk: () -> Unit,
    onOpenRobotMode: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val modelStates by viewModel.modelDownloadStates.collectAsState()
    val llmStats by viewModel.llmStats.collectAsState()
    val voiceStates by viewModel.voiceDownloadStates.collectAsState()
    val voiceStats by viewModel.neuralTtsStats.collectAsState()
    val latencySummary by viewModel.latencySummary.collectAsState()
    val reflexProgress by viewModel.reflexCacheProgress.collectAsState()
    val cloudUsage by viewModel.cloudUsage.collectAsState()
    val context = LocalContext.current

    var showTextComposer by remember { mutableStateOf(false) }
    var showExpressionTray by remember { mutableStateOf(false) }
    var showMemorySheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showModelManagerSheet by remember { mutableStateOf(false) }
    var showVoiceManagerSheet by remember { mutableStateOf(false) }
    var draftMessage by remember { mutableStateOf("") }

    // Always open in the safe portrait mode. A native GPU abort cannot be handled
    // by Kotlin, so never create a renderer or retry one automatically on launch.
    val avatarGuard = remember(context) {
        val prefs = context.getSharedPreferences("tess_avatar_session", Context.MODE_PRIVATE)
        AvatarSessionGuard(
            readPending = { prefs.getBoolean("pending", false) },
            writePending = { pending ->
                runCatching { prefs.edit().putBoolean("pending", pending).commit() }.getOrDefault(false)
            },
        )
    }
    var diagnosticMode by remember { mutableStateOf("OpenGL model") }
    var avatarEnabled by remember { mutableStateOf(false) }
    var avatarReady by remember { mutableStateOf(false) }
    var avatarMessage by remember {
        mutableStateOf(
            if (avatarGuard.wasInterrupted) {
                "Previous 3D session interrupted. Last checkpoint: ${TessDiagnostics.lastStage()}"
            } else {
                null
            }
        )
    }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Gentle alive breathing/speaking motion for Portrait fallback mode
    val portraitTransition = rememberInfiniteTransition(label = "portraitLife")
    val portraitBreath by portraitTransition.animateFloat(
        initialValue = 1.000f,
        targetValue = 1.012f,
        animationSpec = infiniteRepeatable(tween(3800, easing = LinearEasing), RepeatMode.Reverse),
        label = "portraitBreath",
    )
    val portraitTalk by portraitTransition.animateFloat(
        initialValue = 1.000f,
        targetValue = if (uiState.phase == ConversationPhase.SPEAKING) 1.010f else 1.000f,
        animationSpec = infiniteRepeatable(tween(240, easing = LinearEasing), RepeatMode.Reverse),
        label = "portraitTalk",
    )
    val portraitSway by portraitTransition.animateFloat(
        initialValue = -0.35f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(6400, easing = LinearEasing), RepeatMode.Reverse),
        label = "portraitSway",
    )

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF10151C))) {
        // 1. Realistic Sunlit Home-Study Bokeh Video-Call Backdrop
        Image(
            painter = painterResource(id = R.drawable.studio_backdrop),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )

        // Subtle warm studio depth gradient behind Tess
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color(0x450B1016),
                        0.30f to Color(0x0A0B1016),
                        0.68f to Color(0x180B1016),
                        1.0f to Color(0xC20A0F15),
                    )
                )
        )

        // Canonical Google-Flow-quality fallback portrait, kept visible until the 3D surface renders its first frame.
        if (!avatarReady) {
            val motionFactor = if (uiState.settings.reducedMotion) 0f else 1f
            Image(
                painter = painterResource(R.drawable.tess_safe_portrait),
                contentDescription = "Tess portrait",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val s = 1f + ((portraitBreath * portraitTalk) - 1f) * motionFactor
                        scaleX = s
                        scaleY = s
                        rotationZ = portraitSway * motionFactor
                    },
            )
        }
        if (avatarEnabled) {
            val filamentRenderer = remember(context, diagnosticMode) {
                TessFilamentRenderer(
                    context = context,
                    diagnosticMode = diagnosticMode,
                    initialGraphicsQuality = uiState.settings.graphicsQuality,
                    onPoseProvider = { dt -> viewModel.stepAnimationFrame(dt) },
                    onFpsSample = { fps -> viewModel.updateFps(fps) },
                    onFirstFrame = { avatarReady = true },
                    onSurfaceLost = { avatarReady = false },
                    onFailure = { message ->
                        avatarMessage = message
                        avatarReady = false
                        avatarEnabled = false
                    },
                )
            }
            LaunchedEffect(filamentRenderer, uiState.settings.graphicsQuality) {
                filamentRenderer.setGraphicsQuality(uiState.settings.graphicsQuality)
            }
            DisposableEffect(filamentRenderer, lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_STOP -> {
                            filamentRenderer.onAppBackgrounded()
                            avatarGuard.suspendForBackground()
                        }
                        Lifecycle.Event.ON_START -> {
                            if (avatarGuard.resumeFromBackground()) {
                                filamentRenderer.onAppForegrounded()
                            } else {
                                avatarMessage = "Portrait recovery active — tap Enable 3D avatar to resume."
                                avatarReady = false
                                avatarEnabled = false
                            }
                        }
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                    avatarGuard.finish(filamentRenderer.detach())
                }
            }
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { filamentRenderer.attachTo(it) }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 3. Minimalist Translucent Top Video-Call HUD Bar
        TopCallBar(
            state = uiState,
            avatarReady = avatarReady,
            showExpressions = showExpressionTray,
            onToggleExpressions = { showExpressionTray = !showExpressionTray },
            onOpenMemory = { showMemorySheet = true },
            onOpenSettings = { showSettingsSheet = true },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        )

        // 4. Bottom Overlay Stack (Avatar Mode Pill + Error Banner + Expression Tray + Live Captions + Text Composer + Call Controls)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // A GPU failure must never take away the chat/voice controls.
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(GlassDark)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (avatarEnabled && !avatarReady) "Starting 3D…" else if (avatarReady) "3D avatar" else "Portrait mode",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(end = 8.dp),
                )
                OutlinedButton(onClick = {
                    if (avatarEnabled) {
                        avatarReady = false
                        avatarEnabled = false
                    } else if (avatarGuard.begin()) {
                        TessDiagnostics.checkpoint("Requested $diagnosticMode")
                        avatarMessage = null
                        avatarReady = false
                        avatarEnabled = true
                    } else {
                        avatarMessage = "Could not start a protected 3D session. Portrait mode remains available."
                    }
                }) {
                    Text(if (avatarEnabled) "Use portrait" else "Enable 3D avatar", color = TextPrimary)
                }
            }
            avatarMessage?.let { message ->
                Text(
                    text = message,
                    color = TextPrimary,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassDark)
                        .padding(10.dp),
                )
            }

            // Optional dismissible error pill
            AnimatedVisibility(visible = uiState.errorBanner != null, enter = fadeIn(), exit = fadeOut()) {
                uiState.errorBanner?.let { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xD9451F24))
                            .border(1.dp, AccentRose.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = msg,
                            color = Color(0xFFFFE5E8),
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { viewModel.dismissError() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss", tint = TextPrimary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Optional Expression & Motion Showcase Tray
            AnimatedVisibility(
                visible = showExpressionTray,
                enter = fadeIn() + slideInVertically { it / 2 },
                exit = fadeOut() + slideOutVertically { it / 2 },
            ) {
                ExpressionQuickBar(
                    activeEmotion = uiState.emotion,
                    onSelectEmotion = { viewModel.previewEmotion(it) },
                    onBlink = { viewModel.animationController.triggerBlink() },
                    onNod = { viewModel.animationController.triggerNod() },
                    onSpeakSample = { viewModel.triggerQuickDemoSpeech() },
                )
            }

            // Live Translucent Video-Call Captions Card
            AnimatedVisibility(
                visible = uiState.settings.showCaptions && uiState.captionText.isNotBlank(),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(GlassDark)
                        .border(1.dp, GlassBorder, RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = uiState.captionSpeaker.uppercase(),
                            color = if (uiState.captionSpeaker == "Tess") AccentTeal else AccentAmber,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.sp,
                        )
                        Text(
                            text = uiState.captionText,
                            color = TextPrimary,
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Optional Inline Text Composer
            AnimatedVisibility(
                visible = showTextComposer,
                enter = fadeIn() + slideInVertically { it / 2 },
                exit = fadeOut() + slideOutVertically { it / 2 },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(GlassDark)
                        .border(1.dp, GlassBorder, RoundedCornerShape(22.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = draftMessage,
                        onValueChange = { draftMessage = it },
                        placeholder = { Text("Message Tess…", color = TextSecondary, fontSize = 14.sp) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                            cursorColor = AccentTeal,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            val t = draftMessage.trim()
                            if (t.isNotEmpty()) {
                                draftMessage = ""
                                viewModel.sendMessage(t)
                            }
                        },
                        enabled = draftMessage.isNotBlank(),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Send",
                            tint = if (draftMessage.isNotBlank()) AccentTeal else TextSecondary,
                        )
                    }
                }
            }

            // Floating Frosted-Glass Video-Call Action Dock
            CallControlDock(
                phase = uiState.phase,
                micLevel = uiState.micLevel,
                handsFree = uiState.settings.handsFreeLoop,
                textOpen = showTextComposer,
                onToggleText = { showTextComposer = !showTextComposer },
                onPrimaryMicTap = onRequestMicPermissionAndTalk,
                onStopAudio = { viewModel.stopAllAudio() },
                onToggleHandsFree = {
                    val next = !uiState.settings.handsFreeLoop
                    viewModel.updateSettings(uiState.settings.copy(handsFreeLoop = next))
                },
            )
        }
    }

    // Memory & Transcript Bottom Sheet
    if (showMemorySheet) {
        ModalBottomSheet(
            onDismissRequest = { showMemorySheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF161E29),
            contentColor = TextPrimary,
        ) {
            MemoryAndHistorySheet(
                state = uiState,
                onAddNote = { viewModel.addMemoryNote(it) },
                onRemoveNote = { viewModel.removeMemoryNote(it) },
                onClearHistory = { viewModel.clearHistory() },
            )
        }
    }

    // Settings & Self-Hosted AI Backend Sheet
    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF161E29),
            contentColor = TextPrimary,
        ) {
            SettingsSheet(
                state = uiState,
                modelStates = modelStates,
                llmStats = llmStats,
                voiceStates = voiceStates,
                voiceStats = voiceStats,
                latencySummary = latencySummary,
                reflexProgress = reflexProgress,
                cloudUsage = cloudUsage,
                deviceProfileLabel = viewModel.deviceProfile.displayName,
                deviceModelHint = viewModel.deviceProfile.recommendedModelHint,
                actuatorStatus = viewModel.headActuator.statusText,
                deviceSnapshot = viewModel.deviceSnapshot(),
                diagnosticMode = diagnosticMode,
                avatarEnabled = avatarEnabled,
                ttsStatus = viewModel.ttsStatusSummary(),
                onOpenRobotMode = onOpenRobotMode,
                onOpenModelManager = { showModelManagerSheet = true },
                onOpenVoiceManager = { showVoiceManagerSheet = true },
                onUnloadLocalModel = { viewModel.unloadLocalModel() },
                onUnloadVoiceModel = { viewModel.unloadVoiceModel() },
                onWarmReflexCache = { viewModel.warmReflexCacheNow() },
                onSaveCloudApiKey = { viewModel.saveCloudApiKey(it) },
                onClearCloudApiKey = { viewModel.clearCloudApiKey() },
                onResetCloudUsage = { viewModel.resetCloudUsage() },
                onTestActuatorCenter = { viewModel.testActuatorCenter() },
                onSelectDiagnosticMode = { diagnosticMode = it },
                onSaveSettings = { viewModel.updateSettings(it) },
                onTestConnection = { viewModel.testBackendConnection() },
                onTestVoice = { viewModel.testVoice() },
            )
        }
    }

    // On-Device Qwen3 Model Manager Sheet
    if (showModelManagerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showModelManagerSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF161E29),
            contentColor = TextPrimary,
        ) {
            ModelManagerSheet(
                selectedModelId = uiState.settings.selectedModelId,
                downloadStates = modelStates,
                totalStorageBytes = viewModel.modelStorageUsedBytes(),
                deviceSnapshot = viewModel.deviceSnapshot(),
                onSelectModel = { viewModel.selectLocalModel(it) },
                onStartOrResume = { viewModel.startOrResumeModelDownload(it) },
                onPause = { viewModel.pauseModelDownload(it) },
                onDelete = { viewModel.deleteLocalModel(it) },
            )
        }
    }

    // On-Device Kokoro 82M Natural Voice Manager Sheet
    if (showVoiceManagerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showVoiceManagerSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF161E29),
            contentColor = TextPrimary,
        ) {
            VoiceManagerSheet(
                engineMode = uiState.settings.voiceEngineMode,
                selectedPackId = uiState.settings.selectedVoicePackId,
                selectedVoiceId = uiState.settings.selectedVoiceId,
                speechSpeed = uiState.settings.speechSpeed,
                downloadStates = voiceStates,
                totalStorageBytes = viewModel.voiceStorageUsedBytes(),
                deviceSnapshot = viewModel.deviceSnapshot(),
                onSelectEngineMode = { viewModel.selectVoiceEngineMode(it) },
                onSelectPack = { viewModel.selectVoicePack(it) },
                onSelectVoice = { viewModel.selectVoicePreset(it) },
                onSpeedChange = { viewModel.setSpeechSpeed(it) },
                onPreviewVoice = { viewModel.previewVoice(it) },
                onStartOrResume = { viewModel.startOrResumeVoiceDownload(it) },
                onPause = { viewModel.pauseVoiceDownload(it) },
                onDelete = { viewModel.deleteVoicePack(it) },
            )
        }
    }
}

@Composable
private fun TopCallBar(
    state: CallUiState,
    avatarReady: Boolean,
    showExpressions: Boolean,
    onToggleExpressions: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dotColor = when (state.phase) {
        ConversationPhase.LISTENING -> AccentRose
        ConversationPhase.THINKING -> AccentAmber
        ConversationPhase.SPEAKING -> AccentTeal
        ConversationPhase.IDLE -> Color(0xFF6EDB9B)
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Tess identity + live status pill
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(GlassDark)
                .border(1.dp, GlassBorder, RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(dotColor))
            Column {
                Text(
                    text = "Tess",
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (avatarReady) "${state.statusText} · ${state.fps} FPS" else state.statusText,
                    color = TextSecondary,
                    fontSize = 10.sp,
                )
            }
        }

        // Right action buttons
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassIconButton(
                icon = Icons.Rounded.Face,
                contentDescription = "Expressions",
                active = showExpressions,
                onClick = onToggleExpressions,
            )
            GlassIconButton(
                icon = Icons.Rounded.BookmarkBorder,
                contentDescription = "Memory",
                active = false,
                onClick = onOpenMemory,
            )
            GlassIconButton(
                icon = Icons.Rounded.Settings,
                contentDescription = "Settings",
                active = false,
                onClick = onOpenSettings,
            )
        }
    }
}

@Composable
private fun GlassIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(if (active) AccentTeal.copy(alpha = 0.28f) else GlassDark)
            .border(1.dp, if (active) AccentTeal else GlassBorder, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = if (active) AccentTeal else TextPrimary, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ExpressionQuickBar(
    activeEmotion: Emotion,
    onSelectEmotion: (Emotion) -> Unit,
    onBlink: () -> Unit,
    onNod: () -> Unit,
    onSpeakSample: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(GlassDark)
            .border(1.dp, GlassBorder, RoundedCornerShape(18.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(
                Emotion.WARM to "Warm",
                Emotion.HAPPY to "Smile",
                Emotion.LAUGHING to "Laugh",
                Emotion.CURIOUS to "Curious",
                Emotion.EMPATHETIC to "Empathetic",
                Emotion.THOUGHTFUL to "Thinking",
                Emotion.SURPRISED to "Surprised",
                Emotion.PLAYFUL to "Playful",
            ).forEach { (emo, label) ->
                FilterChip(
                    selected = activeEmotion == emo,
                    onClick = { onSelectEmotion(emo) },
                    label = { Text(label, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AccentTeal.copy(alpha = 0.28f),
                        selectedLabelColor = AccentTeal,
                        labelColor = TextPrimary,
                    ),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = onBlink, modifier = Modifier.weight(1f)) {
                Text("Blink", fontSize = 12.sp, color = TextPrimary)
            }
            OutlinedButton(onClick = onNod, modifier = Modifier.weight(1f)) {
                Text("Nod", fontSize = 12.sp, color = TextPrimary)
            }
            Button(
                onClick = onSpeakSample,
                colors = ButtonDefaults.buttonColors(containerColor = AccentTeal, contentColor = Color(0xFF0E1D21)),
                modifier = Modifier.weight(1.6f),
            ) {
                Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Lip-Sync Demo", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun CallControlDock(
    phase: ConversationPhase,
    micLevel: Float,
    handsFree: Boolean,
    textOpen: Boolean,
    onToggleText: () -> Unit,
    onPrimaryMicTap: () -> Unit,
    onStopAudio: () -> Unit,
    onToggleHandsFree: () -> Unit,
) {
    val isListening = phase == ConversationPhase.LISTENING
    val isBusy = phase == ConversationPhase.SPEAKING || phase == ConversationPhase.THINKING
    val pulseScale by animateFloatAsState(
        targetValue = if (isListening) 1.0f + (micLevel * 0.28f) else 1.0f,
        animationSpec = tween(durationMillis = 90),
        label = "micPulse",
    )

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(36.dp))
            .background(GlassDark)
            .border(1.dp, GlassBorder, RoundedCornerShape(36.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Keyboard / Type Message
        GlassIconButton(
            icon = Icons.Rounded.Keyboard,
            contentDescription = "Type message",
            active = textOpen,
            onClick = onToggleText,
        )

        // Hands-free loop toggle
        GlassIconButton(
            icon = Icons.Rounded.AutoAwesome,
            contentDescription = "Hands-free call mode",
            active = handsFree,
            onClick = onToggleHandsFree,
        )

        // Primary Talk / Listening Mic Button with live voice RMS halo
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(66.dp)) {
            if (isListening) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .scale(pulseScale)
                        .clip(CircleShape)
                        .background(AccentRose.copy(alpha = 0.28f))
                )
            }
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(if (isListening) AccentRose else AccentTeal)
                    .clickable(onClick = onPrimaryMicTap),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isListening) Icons.Rounded.GraphicEq else Icons.Rounded.Mic,
                    contentDescription = if (isListening) "Listening" else "Talk to Tess",
                    tint = Color(0xFF0E181E),
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        // Stop Speaking / Interrupt
        GlassIconButton(
            icon = if (isBusy) Icons.Rounded.Stop else Icons.Rounded.MicOff,
            contentDescription = "Stop audio",
            active = isBusy,
            onClick = onStopAudio,
        )
    }
}

@Composable
private fun MemoryAndHistorySheet(
    state: CallUiState,
    onAddNote: (String) -> Unit,
    onRemoveNote: (Long) -> Unit,
    onClearHistory: () -> Unit,
) {
    var noteDraft by remember { mutableStateOf("") }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Memory & Conversation", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        Text(
            "Durable notes (${state.notes.size}/40) are stored locally in SQLite and shared with your local AI as user-approved reference data.",
            fontSize = 12.sp,
            color = TextSecondary,
        )

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = noteDraft,
                onValueChange = { noteDraft = it.take(500) },
                placeholder = { Text("Add a memory note…", color = TextSecondary) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    if (noteDraft.isNotBlank()) {
                        onAddNote(noteDraft)
                        noteDraft = ""
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentTeal, contentColor = Color(0xFF0E1D21)),
            ) {
                Text("Save")
            }
        }

        LazyColumn(modifier = Modifier.fillMaxWidth().height(150.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state.notes.isEmpty()) {
                item {
                    Text("No saved memory notes yet.", color = TextSecondary, fontSize = 13.sp)
                }
            }
            items(state.notes, key = { it.id }) { note ->
                Surface(color = Color(0xFF212D3C), shape = RoundedCornerShape(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(note.text, color = TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        IconButton(onClick = { onRemoveNote(note.id) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Forget", tint = AccentRose, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = GlassBorder)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Recent Transcript (${state.history.size})", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
            OutlinedButton(onClick = onClearHistory) {
                Text("Clear History", fontSize = 12.sp, color = AccentRose)
            }
        }

        LazyColumn(modifier = Modifier.fillMaxWidth().height(180.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(state.history.reversed()) { msg ->
                Surface(
                    color = if (msg.role == "user") Color(0xFF214245) else Color(0xFF243040),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        text = "${if (msg.role == "user") "You" else "Tess"}: ${msg.content}",
                        color = TextPrimary,
                        fontSize = 13.sp,
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SettingsSheet(
    state: CallUiState,
    modelStates: Map<String, ModelDownloadState>,
    llmStats: LlmPerformanceStats,
    voiceStates: Map<String, VoiceDownloadState>,
    voiceStats: NeuralTtsStats,
    latencySummary: LatencySummary,
    reflexProgress: ReflexCacheProgress,
    cloudUsage: CloudUsageSnapshot,
    deviceProfileLabel: String,
    deviceModelHint: String,
    actuatorStatus: String,
    deviceSnapshot: com.talkingtess.avatar.llm.DeviceResourceSnapshot,
    diagnosticMode: String,
    avatarEnabled: Boolean,
    ttsStatus: String,
    onOpenRobotMode: () -> Unit,
    onOpenModelManager: () -> Unit,
    onOpenVoiceManager: () -> Unit,
    onUnloadLocalModel: () -> Unit,
    onUnloadVoiceModel: () -> Unit,
    onWarmReflexCache: () -> Unit,
    onSaveCloudApiKey: (String) -> Unit,
    onClearCloudApiKey: () -> Unit,
    onResetCloudUsage: () -> Unit,
    onTestActuatorCenter: () -> Unit,
    onSelectDiagnosticMode: (String) -> Unit,
    onSaveSettings: (CompanionSettings) -> Unit,
    onTestConnection: () -> Unit,
    onTestVoice: () -> Unit,
) {
    var draft by remember(state.settings) { mutableStateOf(state.settings) }
    var cloudKeyDraft by remember { mutableStateOf("") }
    var cloudLimitDraft by remember(state.settings.cloudMonthlyLimitUsd) {
        mutableStateOf(String.format(Locale.US, "%.2f", state.settings.cloudMonthlyLimitUsd))
    }
    val diagLogs by TessDiagnostics.logFlow.collectAsState()
    var copiedNotice by remember { mutableStateOf(false) }

    val selectedSpec = LocalModelCatalog.findById(draft.selectedModelId)
    val selectedState = modelStates[selectedSpec.id]
    val selectedStatusBadge = when (selectedState?.status) {
        ModelDownloadStatus.READY -> "Ready · SHA-256 verified"
        ModelDownloadStatus.DOWNLOADING -> "Downloading ${(selectedState.progress * 100f).toInt()}%"
        ModelDownloadStatus.PAUSED -> "Paused (${(selectedState.progress * 100f).toInt()}%)"
        ModelDownloadStatus.VERIFYING -> "Verifying checksum…"
        ModelDownloadStatus.FAILED -> "Download failed — tap to retry"
        else -> "Not downloaded yet"
    }

    val selectedVoice = KokoroVoiceCatalog.findVoiceById(draft.selectedVoiceId)
    val selectedVoicePack = KokoroVoiceCatalog.findPackById(draft.selectedVoicePackId)
    val selectedVoiceState = voiceStates[selectedVoicePack.id]
    val selectedVoiceBadge = when (selectedVoiceState?.status) {
        VoiceDownloadStatus.READY -> "Ready · ${String.format(Locale.US, "%.2fx", draft.speechSpeed)}"
        VoiceDownloadStatus.DOWNLOADING -> "Downloading ${(selectedVoiceState.progress * 100f).toInt()}%"
        VoiceDownloadStatus.PAUSED -> "Paused (${(selectedVoiceState.progress * 100f).toInt()}%)"
        VoiceDownloadStatus.VERIFYING -> "Verifying checksum…"
        VoiceDownloadStatus.EXTRACTING -> "Extracting…"
        VoiceDownloadStatus.FAILED -> "Download failed — tap to retry"
        else -> "Android TTS fallback active"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(onClick = onOpenRobotMode, modifier = Modifier.fillMaxWidth()) {
            Text("Open Mini Tess · Robot face")
        }
        Text("AI Backend & Call Settings", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        Text(
            "Zero mandatory paid APIs. Run Qwen3 directly on-device via llama.cpp, automatically prefer local AI, connect a LAN backend, or use basic offline fallback.",
            fontSize = 12.sp,
            color = TextSecondary,
        )

        // Prominent On-Device Model Manager Entry
        Surface(
            color = Color(0xFF1F2A38),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, AccentTeal.copy(alpha = 0.45f), RoundedCornerShape(14.dp)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Model Manager", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                    Text("${selectedSpec.displayName} · $selectedStatusBadge", fontSize = 11.sp, color = AccentTeal)
                }
                Button(
                    onClick = onOpenModelManager,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentTeal, contentColor = Color(0xFF0E1D21)),
                ) {
                    Text("Manage", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Prominent Natural Voice Manager (Kokoro 82M) Entry
        Surface(
            color = Color(0xFF1F2A38),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, AccentTeal.copy(alpha = 0.45f), RoundedCornerShape(14.dp)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Natural Voice (Kokoro 82M)", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                    Text("${selectedVoice.displayName} (${selectedVoice.accent.label}) · $selectedVoiceBadge", fontSize = 11.sp, color = AccentTeal)
                }
                Button(
                    onClick = onOpenVoiceManager,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentTeal, contentColor = Color(0xFF0E1D21)),
                ) {
                    Text("Voices", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Backend mode chips
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BackendMode.entries.forEach { mode ->
                FilterChip(
                    selected = draft.backendMode == mode,
                    onClick = {
                        draft = draft.copy(backendMode = mode)
                        onSaveSettings(draft)
                    },
                    label = { Text(mode.label, fontSize = 13.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AccentTeal.copy(alpha = 0.25f),
                        selectedLabelColor = AccentTeal,
                        labelColor = TextPrimary,
                    ),
                )
            }
        }

        val showCloudFields = draft.backendMode == BackendMode.CLOUD_ACCELERATED
        if (showCloudFields) {
            Surface(
                color = Color(0xFF1F2A38),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AccentTeal.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Cloud Acceleration (Optional · Streaming)", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                    Text(
                        "Encrypted API key in Android Keystore. Offline & local AI remain fully functional. Camera images are never uploaded.",
                        fontSize = 11.sp,
                        color = TextSecondary,
                    )
                    OutlinedTextField(
                        value = draft.cloudBaseUrl,
                        onValueChange = { draft = draft.copy(cloudBaseUrl = it) },
                        label = { Text("Endpoint URL (OpenAI-compatible)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = draft.cloudModelName,
                        onValueChange = { draft = draft.copy(cloudModelName = it) },
                        label = { Text("Model name (e.g. gpt-4o-mini)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = cloudKeyDraft,
                        onValueChange = { cloudKeyDraft = it },
                        label = { Text("API Key (${state.cloudKeyMasked})") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                if (cloudKeyDraft.isNotBlank()) {
                                    onSaveCloudApiKey(cloudKeyDraft)
                                    cloudKeyDraft = ""
                                }
                                val limit = cloudLimitDraft.toFloatOrNull() ?: draft.cloudMonthlyLimitUsd
                                draft = draft.copy(cloudMonthlyLimitUsd = limit.coerceIn(0f, 500f))
                                onSaveSettings(draft)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AccentTeal, contentColor = Color(0xFF0E1D21)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Save Cloud")
                        }
                        OutlinedButton(onClick = onClearCloudApiKey) {
                            Text("Clear Key", color = AccentRose)
                        }
                    }
                    OutlinedTextField(
                        value = cloudLimitDraft,
                        onValueChange = { cloudLimitDraft = it },
                        label = { Text("Monthly spending limit (USD, 0 = unlimited)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "Usage: ${cloudUsage.summaryLine(draft.cloudMonthlyLimitUsd)}",
                        fontSize = 11.sp,
                        color = AccentAmber,
                        fontFamily = FontFamily.Monospace,
                    )
                    OutlinedButton(onClick = onResetCloudUsage, modifier = Modifier.fillMaxWidth()) {
                        Text("Reset Monthly Usage Counter", color = TextPrimary, fontSize = 12.sp)
                    }
                }
            }
        }

        val showLanFields = draft.backendMode != BackendMode.OFFLINE_ONLY &&
            draft.backendMode != BackendMode.ON_DEVICE_LOCAL &&
            draft.backendMode != BackendMode.CLOUD_ACCELERATED
        if (showLanFields) {
            OutlinedTextField(
                value = draft.serverUrl,
                onValueChange = { draft = draft.copy(serverUrl = it) },
                label = { Text("LAN Server URL (e.g. http://192.168.1.100:11434 or :8765)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = draft.modelName,
                onValueChange = { draft = draft.copy(modelName = it) },
                label = { Text("LAN model name (e.g. qwen2.5:7b)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { onSaveSettings(draft) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentTeal, contentColor = Color(0xFF0E1D21)),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save Server")
                }
                OutlinedButton(
                    onClick = {
                        onSaveSettings(draft)
                        onTestConnection()
                    },
                    enabled = !state.isTestingConnection,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (state.isTestingConnection) "Testing…" else "Test Connection", color = TextPrimary)
                }
            }
            state.healthResult?.let { h ->
                Text(
                    text = h.detail,
                    color = if (h.reachable) Color(0xFF7BE0A3) else AccentAmber,
                    fontSize = 12.sp,
                )
            }
        }

        HorizontalDivider(color = GlassBorder)
        Text("Personality & Reflex Behavior", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PersonalityPreset.entries.forEach { preset ->
                FilterChip(
                    selected = draft.personalityPreset == preset,
                    onClick = {
                        draft = draft.copy(personalityPreset = preset)
                        onSaveSettings(draft)
                    },
                    label = { Text(preset.label, fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AccentTeal.copy(alpha = 0.25f),
                        selectedLabelColor = AccentTeal,
                        labelColor = TextPrimary,
                    ),
                )
            }
        }
        Text("Sarcasm: ${(draft.sarcasmLevel * 100f).roundToInt()}%", fontSize = 12.sp, color = TextSecondary)
        Slider(
            value = draft.sarcasmLevel,
            onValueChange = { draft = draft.copy(sarcasmLevel = it) },
            onValueChangeFinished = { onSaveSettings(draft) },
            valueRange = 0f..1f,
        )
        Text("Spontaneity: ${(draft.spontaneityLevel * 100f).roundToInt()}%", fontSize = 12.sp, color = TextSecondary)
        Slider(
            value = draft.spontaneityLevel,
            onValueChange = { draft = draft.copy(spontaneityLevel = it) },
            onValueChangeFinished = { onSaveSettings(draft) },
            valueRange = 0f..1f,
        )
        SettingSwitchRow("Family-friendly personality", draft.familyFriendly) {
            draft = draft.copy(familyFriendly = it); onSaveSettings(draft)
        }
        SettingSwitchRow("Quiet hours (${draft.quietHoursStart}:00–${draft.quietHoursEnd}:00)", draft.quietHoursEnabled) {
            draft = draft.copy(quietHoursEnabled = it); onSaveSettings(draft)
        }
        SettingSwitchRow("Instant Reflex mode (cached natural clips)", draft.reflexModeEnabled) {
            draft = draft.copy(reflexModeEnabled = it); onSaveSettings(draft)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Reflex cache: ${reflexProgress.cachedCount} / ${reflexProgress.totalCount}",
                fontSize = 12.sp,
                color = AccentTeal,
            )
            OutlinedButton(onClick = onWarmReflexCache, enabled = !reflexProgress.isGenerating) {
                Text(if (reflexProgress.isGenerating) "Warming…" else "Warm Cache", color = TextPrimary, fontSize = 12.sp)
            }
        }

        HorizontalDivider(color = GlassBorder)
        Text("Hardware & ESP32 Head (Preview)", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
        Text(
            text = "Profile: $deviceProfileLabel · Recommended: $deviceModelHint",
            fontSize = 12.sp,
            color = AccentTeal,
        )
        SettingSwitchRow("Enable ESP32 BLE pan/tilt head interface", draft.esp32HeadEnabled) {
            draft = draft.copy(esp32HeadEnabled = it); onSaveSettings(draft)
        }
        if (draft.esp32HeadEnabled) {
            OutlinedTextField(
                value = draft.esp32DeviceAddress,
                onValueChange = { draft = draft.copy(esp32DeviceAddress = it) },
                label = { Text("ESP32 BLE Address (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { onSaveSettings(draft) }, modifier = Modifier.weight(1f)) {
                    Text("Save Address", color = TextPrimary, fontSize = 12.sp)
                }
                OutlinedButton(onClick = onTestActuatorCenter, modifier = Modifier.weight(1f)) {
                    Text("Center Head", color = TextPrimary, fontSize = 12.sp)
                }
            }
            Text("Status: $actuatorStatus", fontSize = 11.sp, color = TextSecondary)
        }

        PerformanceDiagnosticsSection(
            stats = llmStats,
            deviceSnapshot = deviceSnapshot,
            onUnloadModel = onUnloadLocalModel,
            voiceStats = voiceStats,
            onUnloadVoiceModel = onUnloadVoiceModel,
            latencySummary = latencySummary,
        )

        HorizontalDivider(color = GlassBorder)
        val context = LocalContext.current
        Text("Voice & Speech Diagnostics", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
        Text("TTS status: $ttsStatus", fontSize = 12.sp, color = TextSecondary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = onTestVoice,
                colors = ButtonDefaults.buttonColors(containerColor = AccentTeal, contentColor = Color(0xFF0E1D21)),
                modifier = Modifier.weight(1f),
            ) {
                Text("Test Voice")
            }
            OutlinedButton(
                onClick = {
                    runCatching { context.startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS")) }
                },
                modifier = Modifier.weight(1.2f),
            ) {
                Text("Voice Settings", color = TextPrimary)
            }
        }

        SettingSwitchRow("Speak replies aloud", draft.speakReplies) {
            draft = draft.copy(speakReplies = it); onSaveSettings(draft)
        }
        SettingSwitchRow("Use TalkingTess PC /speak voice when connected", draft.preferBackendVoice) {
            draft = draft.copy(preferBackendVoice = it); onSaveSettings(draft)
        }
        SettingSwitchRow("Hands-free continuous conversation", draft.handsFreeLoop) {
            draft = draft.copy(handsFreeLoop = it); onSaveSettings(draft)
        }
        SettingSwitchRow("Show live captions", draft.showCaptions) {
            draft = draft.copy(showCaptions = it); onSaveSettings(draft)
        }
        SettingSwitchRow("Reduced head & posture motion", draft.reducedMotion) {
            draft = draft.copy(reducedMotion = it); onSaveSettings(draft)
        }

        HorizontalDivider(color = GlassBorder)
        Text("3D Renderer & Diagnostics", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
        Text("Graphics quality", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            GraphicsQuality.entries.forEach { preset ->
                FilterChip(
                    selected = draft.graphicsQuality == preset,
                    onClick = {
                        draft = draft.copy(graphicsQuality = preset)
                        onSaveSettings(draft)
                    },
                    label = { Text(preset.label, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AccentTeal.copy(alpha = 0.25f),
                        selectedLabelColor = AccentTeal,
                        labelColor = TextPrimary,
                    ),
                )
            }
        }
        Text(
            text = "${draft.graphicsQuality.detail}${if (state.fps > 0) " · Live: ${state.fps} FPS" else ""}",
            fontSize = 11.sp,
            color = AccentTeal,
        )
        Text("Last 3D checkpoint: ${TessDiagnostics.lastStage()}", fontSize = 12.sp, color = TextSecondary)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf("OpenGL model", "Vulkan model", "OpenGL empty", "Vulkan empty").forEach { mode ->
                FilterChip(
                    selected = diagnosticMode == mode,
                    enabled = !avatarEnabled,
                    onClick = { onSelectDiagnosticMode(mode) },
                    label = { Text(mode, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AccentTeal.copy(alpha = 0.25f),
                        selectedLabelColor = AccentTeal,
                        labelColor = TextPrimary,
                    ),
                )
            }
        }
        if (avatarEnabled) {
            Text("Switch to Portrait mode to change renderer backend.", fontSize = 11.sp, color = TextSecondary)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 180.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF0E141C))
                .border(1.dp, GlassBorder, RoundedCornerShape(10.dp))
                .padding(8.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = if (diagLogs.isEmpty()) "No diagnostic events yet." else diagLogs.takeLast(30).joinToString("\n"),
                color = TextSecondary,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("TalkingTess Diagnostics", TessDiagnostics.formattedText()))
                    copiedNotice = true
                },
                modifier = Modifier.weight(1f),
            ) {
                Text(if (copiedNotice) "Copied!" else "Copy Diagnostics", color = TextPrimary, fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = { TessDiagnostics.clear(); copiedNotice = false },
                modifier = Modifier.weight(0.7f),
            ) {
                Text("Clear", color = AccentRose, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun SettingSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
