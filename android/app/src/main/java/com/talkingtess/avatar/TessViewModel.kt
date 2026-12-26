package com.talkingtess.avatar

import android.app.Application
import android.os.SystemClock
import com.talkingtess.avatar.robot.RobotCommands
import com.talkingtess.avatar.robot.RobotInitiative
import java.util.Calendar
import kotlinx.coroutines.delay
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.talkingtess.avatar.ai.BackendHealth
import com.talkingtess.avatar.ai.EmotionClassifier
import com.talkingtess.avatar.ai.TessBrain
import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.animation.FacialAnimationController
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.lipsync.LipSyncEngine
import com.talkingtess.avatar.llm.CpuWorkloadCoordinator
import com.talkingtess.avatar.llm.DeviceResourceMonitor
import com.talkingtess.avatar.llm.DeviceResourceSnapshot
import com.talkingtess.avatar.llm.LlmPerformanceStats
import com.talkingtess.avatar.llm.LocalModelCatalog
import com.talkingtess.avatar.llm.ModelDownloadManager
import com.talkingtess.avatar.llm.ModelDownloadState
import com.talkingtess.avatar.llm.OnDeviceLlmService
import com.talkingtess.avatar.memory.BackendMode
import com.talkingtess.avatar.memory.ChatMessage
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.MemoryNote
import com.talkingtess.avatar.memory.SqliteTessMemoryStore
import com.talkingtess.avatar.speech.KokoroTtsService
import com.talkingtess.avatar.speech.KokoroVoiceCatalog
import com.talkingtess.avatar.speech.NeuralTtsStats
import com.talkingtess.avatar.speech.TessSpeechController
import com.talkingtess.avatar.speech.VoiceDownloadState
import com.talkingtess.avatar.speech.VoiceEngineMode
import com.talkingtess.avatar.speech.VoiceModelDownloadManager
import com.talkingtess.avatar.speech.VoicePlaybackConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CallUiState(
    val phase: ConversationPhase = ConversationPhase.IDLE,
    val emotion: Emotion = Emotion.WARM,
    val statusText: String = "Live · Ready",
    val captionSpeaker: String = "Tess",
    val captionText: String = "Hey — tap the mic or type a message whenever you're ready to talk.",
    val partialTranscript: String = "",
    val micLevel: Float = 0f,
    val fps: Int = 0,
    val sourceLabel: String = "Standalone Offline",
    val notes: List<MemoryNote> = emptyList(),
    val history: List<ChatMessage> = emptyList(),
    val settings: CompanionSettings = CompanionSettings(),
    val healthResult: BackendHealth? = null,
    val isTestingConnection: Boolean = false,
    val errorBanner: String? = null,
    val robotArmed: Boolean = false,
    val robotWaitingForWake: Boolean = false,
    val robotLookRequest: Long = 0L,
    val robotCompanion: Boolean = false,
    val robotPresence: Boolean = false,
    val robotAmbientLook: Boolean = false,
)

class TessViewModel(application: Application) : AndroidViewModel(application) {
    val memoryStore = SqliteTessMemoryStore(application)
    val lipSync = LipSyncEngine()
    val animationController = FacialAnimationController(lipSync)
    val resourceMonitor = DeviceResourceMonitor(application)
    val cpuCoordinator = CpuWorkloadCoordinator()

    // On-device LLM (Qwen3 via llama.cpp)
    val downloadManager = ModelDownloadManager(application)
    val localLlmService = OnDeviceLlmService(application, downloadManager, resourceMonitor, cpuCoordinator)
    private val brain = TessBrain(memoryStore, localLlm = localLlmService)

    // On-device neural TTS (Kokoro 82M via sherpa-onnx)
    val voiceDownloadManager = VoiceModelDownloadManager(application)
    val kokoroTtsService = KokoroTtsService(application, voiceDownloadManager, resourceMonitor, cpuCoordinator)

    private val _uiState = MutableStateFlow(CallUiState())
    val uiState: StateFlow<CallUiState> = _uiState.asStateFlow()

    val modelDownloadStates: StateFlow<Map<String, ModelDownloadState>> = downloadManager.states
    val llmStats: StateFlow<LlmPerformanceStats> = localLlmService.stats
    val voiceDownloadStates: StateFlow<Map<String, VoiceDownloadState>> = voiceDownloadManager.states
    val neuralTtsStats: StateFlow<NeuralTtsStats> = kokoroTtsService.stats

    @Volatile
    private var liveMicLevel: Float = 0f

    private var activeReplyJob: Job? = null
    private var robotMode = false
    private var robotArmedUntil = 0L
    private var robotFollowUpUntil = 0L
    private var robotRetryJob: Job? = null
    private var robotExpiryJob: Job? = null
    private var nextLookId = 0L
    private val initiative = RobotInitiative()
    private var robotUnsolicitedSpeech = false
    private fun localHour() = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

    val speechController = TessSpeechController(
        context = application,
        lipSync = lipSync,
        onListeningRms = { rms ->
            liveMicLevel = rms
            _uiState.update { it.copy(micLevel = rms) }
        },
        onPartialTranscript = { partial ->
            if (!robotMode || !_uiState.value.robotArmed) _uiState.update {
                it.copy(
                    partialTranscript = partial,
                    captionSpeaker = "You",
                    captionText = partial,
                )
            }
            val hint = EmotionClassifier.inferEmotion(partial)
            if ((!robotMode || !_uiState.value.robotArmed) && (hint == Emotion.EMPATHETIC || hint == Emotion.LAUGHING || hint == Emotion.CURIOUS)) {
                animationController.setEmotionState(hint, 0.7f)
                _uiState.update { it.copy(emotion = hint) }
            }
        },
        onFinalTranscript = { transcript ->
            liveMicLevel = 0f
            _uiState.update { it.copy(partialTranscript = "", micLevel = 0f) }
            if (robotMode) {
                if (_uiState.value.phase == ConversationPhase.LISTENING) handleRobotTranscript(transcript)
            } else sendMessage(transcript)
        },
        onListeningStopped = { errorMsg ->
            liveMicLevel = 0f
            animationController.phase = ConversationPhase.IDLE
            _uiState.update {
                it.copy(
                    phase = ConversationPhase.IDLE,
                    micLevel = 0f,
                    statusText = "Live · Ready",
                    errorBanner = errorMsg,
                )
            }
            if (robotMode && _uiState.value.robotArmed) {
                if (errorMsg == null) scheduleRobotListen() else disarmRobot()
            }
        },
        onSpeakingStarted = {
            animationController.phase = ConversationPhase.SPEAKING
            _uiState.update {
                it.copy(
                    phase = ConversationPhase.SPEAKING,
                    statusText = "Speaking",
                )
            }
        },
        onSpeakingFinished = {
            animationController.phase = ConversationPhase.IDLE
            _uiState.update {
                it.copy(
                    phase = ConversationPhase.IDLE,
                    statusText = "Live · Ready",
                )
            }
            if (robotMode) {
                if (_uiState.value.robotArmed) {
                    if (!robotUnsolicitedSpeech) robotFollowUpUntil = SystemClock.elapsedRealtime() + 45_000L
                    else robotFollowUpUntil = 0L
                    robotUnsolicitedSpeech = false
                    initiative.activity(SystemClock.elapsedRealtime())
                    scheduleRobotListen()
                }
            } else if (_uiState.value.settings.handsFreeLoop) {
                startListening()
            }
        },
        onAudioWarning = { warning ->
            _uiState.update { it.copy(errorBanner = warning) }
        },
        neuralTts = kokoroTtsService,
        voiceConfigProvider = {
            val s = _uiState.value.settings
            VoicePlaybackConfig(
                engineMode = s.voiceEngineMode,
                packId = s.selectedVoicePackId,
                voiceId = s.selectedVoiceId,
                speed = s.speechSpeed,
            )
        },
    )

    init {
        TessDiagnostics.init(application)
        val loadedSettings = memoryStore.loadSettings()
        animationController.reducedMotion = loadedSettings.reducedMotion
        localLlmService.syncCatalogStatus(loadedSettings.selectedModelId)
        kokoroTtsService.syncCatalogStatus(loadedSettings.selectedVoicePackId, loadedSettings.selectedVoiceId)
        _uiState.update {
            it.copy(
                settings = loadedSettings,
                notes = memoryStore.listNotes(),
                history = memoryStore.recentHistory(30),
                sourceLabel = resolveSourceLabel(loadedSettings),
            )
        }
    }

    private fun resolveSourceLabel(settings: CompanionSettings): String {
        val modelSpec = LocalModelCatalog.findById(settings.selectedModelId)
        return when (settings.backendMode) {
            BackendMode.ON_DEVICE_LOCAL ->
                if (localLlmService.isModelReady(settings.selectedModelId)) {
                    "On-Device (${modelSpec.displayName})"
                } else {
                    "On-Device (No model)"
                }
            BackendMode.OFFLINE_ONLY -> "Basic Offline"
            BackendMode.TALKINGTESS_GATEWAY -> "TalkingTess Gateway"
            BackendMode.OLLAMA_DIRECT -> "Ollama (${settings.modelName})"
            BackendMode.OPENAI_COMPATIBLE -> "Self-Hosted API"
            BackendMode.AUTO_SMART ->
                if (localLlmService.isModelReady(settings.selectedModelId)) {
                    "Auto · ${modelSpec.displayName}"
                } else {
                    "Auto · LAN / Offline"
                }
        }
    }

    fun deviceSnapshot(): DeviceResourceSnapshot = resourceMonitor.snapshot()
    fun modelStorageUsedBytes(): Long = downloadManager.totalStorageUsedBytes()
    fun voiceStorageUsedBytes(): Long = voiceDownloadManager.totalStorageUsedBytes()

    // LLM Model Manager actions
    fun selectLocalModel(modelId: String) {
        val spec = LocalModelCatalog.findById(modelId)
        val check = resourceMonitor.checkModelMemoryFit(spec)
        val updated = _uiState.value.settings.copy(selectedModelId = spec.id)
        updateSettings(updated)
        localLlmService.syncCatalogStatus(spec.id)
        if (!check.fitsComfortably && check.warning != null) {
            _uiState.update { it.copy(errorBanner = check.warning) }
        }
    }

    fun startOrResumeModelDownload(modelId: String) = downloadManager.startOrResumeDownload(modelId)
    fun pauseModelDownload(modelId: String) = downloadManager.pauseDownload(modelId)

    fun deleteLocalModel(modelId: String) {
        downloadManager.deleteModel(modelId) {
            localLlmService.unloadModelIfMatches(modelId)
        }
        val current = _uiState.value.settings
        localLlmService.syncCatalogStatus(current.selectedModelId)
        _uiState.update { it.copy(sourceLabel = resolveSourceLabel(current)) }
    }

    fun unloadLocalModel() = localLlmService.unloadModel()

    // Voice Manager (Kokoro 82M) actions
    fun selectVoiceEngineMode(mode: VoiceEngineMode) {
        updateSettings(_uiState.value.settings.copy(voiceEngineMode = mode))
    }

    fun selectVoicePack(packId: String) {
        val spec = KokoroVoiceCatalog.findPackById(packId)
        val updated = _uiState.value.settings.copy(selectedVoicePackId = spec.id)
        updateSettings(updated)
        kokoroTtsService.syncCatalogStatus(spec.id, updated.selectedVoiceId)
    }

    fun selectVoicePreset(voiceId: String) {
        val voice = KokoroVoiceCatalog.findVoiceById(voiceId)
        val updated = _uiState.value.settings.copy(selectedVoiceId = voice.id)
        updateSettings(updated)
        kokoroTtsService.syncCatalogStatus(updated.selectedVoicePackId, voice.id)
    }

    fun setSpeechSpeed(speed: Float) {
        val clamped = KokoroVoiceCatalog.clampSpeed(speed)
        updateSettings(_uiState.value.settings.copy(speechSpeed = clamped))
    }

    fun startOrResumeVoiceDownload(packId: String) = voiceDownloadManager.startOrResumeDownload(packId)
    fun pauseVoiceDownload(packId: String) = voiceDownloadManager.pauseDownload(packId)

    fun deleteVoicePack(packId: String) {
        voiceDownloadManager.deletePack(packId) {
            kokoroTtsService.unloadModelIfMatches(packId)
        }
        val current = _uiState.value.settings
        kokoroTtsService.syncCatalogStatus(current.selectedVoicePackId, current.selectedVoiceId)
    }

    fun unloadVoiceModel() = kokoroTtsService.unloadModel()

    fun previewVoice(voiceId: String = _uiState.value.settings.selectedVoiceId) {
        val s = _uiState.value.settings
        val voice = KokoroVoiceCatalog.findVoiceById(voiceId)
        val phrase = KokoroVoiceCatalog.PREVIEW_PHRASE
        animationController.setEmotionState(Emotion.HAPPY, 0.9f)
        _uiState.update {
            it.copy(
                emotion = Emotion.HAPPY,
                captionSpeaker = "Tess (${voice.displayName})",
                captionText = phrase,
                errorBanner = null,
            )
        }
        speechController.previewVoice(s.selectedVoicePackId, voice.id, s.speechSpeed, phrase)
    }

    // Lifecycle hooks
    fun onAppForegrounded() {
        localLlmService.onAppForegrounded()
        kokoroTtsService.onAppForegrounded()
    }

    fun onAppBackgrounded() {
        stopAllAudio()
        localLlmService.onAppBackgrounded()
        kokoroTtsService.onAppBackgrounded()
        speechController.stopSpeaking()
    }

    fun onTrimMemory(level: Int) {
        localLlmService.onTrimMemory(level)
        kokoroTtsService.onTrimMemory(level)
    }

    /** Called on the Choreographer 60 FPS loop by TessFilamentRenderer. */
    fun stepAnimationFrame(dtSec: Float): AvatarPose {
        val playbackSec = speechController.currentPlaybackTimeSec()
        return animationController.update(
            dtSec = dtSec,
            speechPlaybackSec = playbackSec,
            userMicLevel = liveMicLevel,
        )
    }

    fun updateFps(fps: Int) {
        _uiState.update { it.copy(fps = fps) }
    }

    fun setRobotMode(enabled: Boolean) {
        if (robotMode == enabled) return
        stopAllAudio()
        robotMode = enabled
    }

    private fun disarmRobot() {
        robotRetryJob?.cancel()
        robotRetryJob = null
        robotExpiryJob?.cancel()
        robotExpiryJob = null
        robotArmedUntil = 0L
        robotFollowUpUntil = 0L
        robotUnsolicitedSpeech = false
        _uiState.update { it.copy(robotArmed = false, robotWaitingForWake = false,
            robotCompanion = false, robotPresence = false) }
    }

    fun toggleRobotArm() {
        if (!robotMode) return
        if (_uiState.value.robotArmed) {
            stopAllAudio()
            return
        }
        stopAllAudio()
        initiative.reset(SystemClock.elapsedRealtime())
        robotArmedUntil = SystemClock.elapsedRealtime() + 10 * 60_000L
        robotExpiryJob = viewModelScope.launch {
            delay(10 * 60_000L)
            robotExpiryJob = null
            if (robotMode && _uiState.value.robotArmed) {
                stopAllAudio()
                _uiState.update { it.copy(statusText = "Wake session ended · tap Arm") }
            }
        }
        _uiState.update { it.copy(robotArmed = true, robotWaitingForWake = true) }
        startListening()
    }

    private fun scheduleRobotListen() {
        robotRetryJob?.cancel()
        if (!robotMode || !_uiState.value.robotArmed) return
        robotRetryJob = viewModelScope.launch {
            delay(850L)
            if (!robotMode || !_uiState.value.robotArmed ||
                _uiState.value.phase != ConversationPhase.IDLE || _uiState.value.robotLookRequest != 0L) return@launch
            robotRetryJob = null
            if (SystemClock.elapsedRealtime() >= robotArmedUntil) {
                disarmRobot()
                _uiState.update { it.copy(statusText = "Wake session ended · tap Arm") }
            } else {
                val now = SystemClock.elapsedRealtime()
                val state = _uiState.value
                if (now >= robotFollowUpUntil && state.robotCompanion && state.settings.speakReplies) {
                    if (state.robotPresence && initiative.shouldScan(now, localHour())) {
                        requestRobotLook(ambient = true)
                        return@launch
                    }
                    val remark = initiative.idle(now, localHour())
                    if (remark != null) {
                        speakRobotLine(remark, Emotion.PLAYFUL, unsolicited = true)
                        return@launch
                    }
                }
                startListening()
            }
        }
    }

    fun setRobotCompanion(enabled: Boolean) {
        if (!robotMode || !_uiState.value.robotArmed) return
        if (!enabled && _uiState.value.robotAmbientLook) {
            _uiState.update { it.copy(robotLookRequest = 0L, robotAmbientLook = false, phase = ConversationPhase.IDLE) }
            animationController.phase = ConversationPhase.IDLE
            scheduleRobotListen()
        }
        if (!enabled && robotUnsolicitedSpeech) {
            speechController.stopSpeaking()
            animationController.phase = ConversationPhase.IDLE
            _uiState.update { it.copy(phase = ConversationPhase.IDLE) }
            robotUnsolicitedSpeech = false
            scheduleRobotListen()
        }
        if (enabled) initiative.reset(SystemClock.elapsedRealtime())
        _uiState.update { it.copy(robotCompanion = enabled, robotPresence = enabled && it.robotPresence) }
    }

    fun setRobotPresence(enabled: Boolean) {
        if (!robotMode || !_uiState.value.robotArmed || !_uiState.value.robotCompanion) return
        if (!enabled && _uiState.value.robotAmbientLook) {
            _uiState.update { it.copy(robotLookRequest = 0L, robotAmbientLook = false, phase = ConversationPhase.IDLE) }
            animationController.phase = ConversationPhase.IDLE
            scheduleRobotListen()
        }
        _uiState.update { it.copy(robotPresence = enabled) }
    }

    fun robotTalk() {
        if (_uiState.value.phase == ConversationPhase.LISTENING || _uiState.value.robotLookRequest != 0L) {
            stopAllAudio()
        } else {
            robotFollowUpUntil = SystemClock.elapsedRealtime() + 45_000L
            startListening()
        }
    }

    private fun handleRobotTranscript(transcript: String) {
        val armed = _uiState.value.robotArmed
        if (armed && SystemClock.elapsedRealtime() >= robotArmedUntil) {
            stopAllAudio()
            return
        }
        val now = SystemClock.elapsedRealtime()
        initiative.activity(now)
        // A leading Alexa wake word belongs to that device, not our conversation.
        if (armed && _uiState.value.robotCompanion && RobotCommands.isRivalAddress(transcript)) {
            robotFollowUpUntil = 0L
            val remark = initiative.rivalry(transcript, now, localHour())
            if (remark != null && _uiState.value.settings.speakReplies) {
                speakRobotLine(remark, Emotion.PLAYFUL, unsolicited = true)
            } else {
                animationController.phase = ConversationPhase.IDLE
                _uiState.update { it.copy(phase = ConversationPhase.IDLE, robotWaitingForWake = true) }
                scheduleRobotListen()
            }
            return
        }
        val addressed = RobotCommands.addressed(transcript, !armed || now < robotFollowUpUntil)
        if (addressed == null) {
            animationController.phase = ConversationPhase.IDLE
            _uiState.update { it.copy(phase = ConversationPhase.IDLE, partialTranscript = "", robotWaitingForWake = true) }
            scheduleRobotListen()
            return
        }
        _uiState.update { it.copy(robotWaitingForWake = false) }
        if (RobotCommands.isStop(addressed)) {
            stopAllAudio()
            return
        }
        if (addressed.isEmpty()) {
            speakRobotLine("Yep? I'm listening.", Emotion.PLAYFUL)
            return
        }
        if (RobotCommands.isLook(addressed)) {
            requestRobotLook()
            return
        }
        sendMessage(addressed)
    }

    fun requestRobotLook(ambient: Boolean = false) {
        if (!robotMode || _uiState.value.robotLookRequest != 0L) return
        if (ambient && (!_uiState.value.robotArmed || !_uiState.value.robotCompanion || !_uiState.value.robotPresence)) return
        robotUnsolicitedSpeech = false
        robotRetryJob?.cancel()
        robotRetryJob = null
        activeReplyJob?.cancel()
        localLlmService.cancelGeneration()
        kokoroTtsService.cancelSynthesis()
        speechController.stopListening()
        speechController.stopSpeaking()
        animationController.phase = ConversationPhase.THINKING
        animationController.setEmotionState(Emotion.CURIOUS, 1f)
        val id = ++nextLookId
        _uiState.update { it.copy(robotLookRequest = id, robotAmbientLook = ambient, phase = ConversationPhase.THINKING,
            statusText = "Camera on · looking", emotion = Emotion.CURIOUS, errorBanner = null, micLevel = 0f) }
    }

    fun completeRobotLook(id: Long, message: String) {
        if (!robotMode || _uiState.value.robotLookRequest != id || id == 0L) return
        if (_uiState.value.robotAmbientLook) return
        _uiState.update { it.copy(robotLookRequest = 0L, robotAmbientLook = false) }
        speakRobotLine(message, Emotion.CURIOUS)
    }

    fun completeRobotPresence(id: Long, labels: List<String>?) {
        val state = _uiState.value
        if (!robotMode || id == 0L || id != state.robotLookRequest || !state.robotAmbientLook) return
        animationController.phase = ConversationPhase.IDLE
        _uiState.update { it.copy(robotLookRequest = 0L, robotAmbientLook = false,
            phase = ConversationPhase.IDLE, statusText = "Live · Ready",
            robotPresence = labels != null && it.robotPresence,
            errorBanner = if (labels == null) "Presence checks paused · check camera permission" else it.errorBanner) }
        val remark = if (labels != null && state.robotArmed && state.robotCompanion && state.robotPresence)
            initiative.presence(labels, SystemClock.elapsedRealtime(), localHour()) else null
        if (remark != null) speakRobotLine(remark, Emotion.SURPRISED, unsolicited = true)
        else scheduleRobotListen()
    }

    private fun speakRobotLine(text: String, emotion: Emotion, unsolicited: Boolean = false) {
        robotRetryJob?.cancel()
        robotRetryJob = null
        speechController.stopListening()
        robotUnsolicitedSpeech = unsolicited
        val audible = _uiState.value.settings.speakReplies
        val phase = if (audible) ConversationPhase.THINKING else ConversationPhase.IDLE
        animationController.setEmotionState(emotion, 1f)
        animationController.phase = phase
        _uiState.update { it.copy(emotion = emotion, phase = phase, robotWaitingForWake = false,
            captionSpeaker = "Tess", captionText = text, statusText = if (audible) "Preparing voice…" else "Live · Ready") }
        if (audible) {
            speechController.speak(text)
        } else {
            robotFollowUpUntil = if (unsolicited) 0L else SystemClock.elapsedRealtime() + 45_000L
            robotUnsolicitedSpeech = false
            scheduleRobotListen()
        }
    }

    fun toggleListening() {
        if (_uiState.value.phase == ConversationPhase.LISTENING) {
            speechController.stopListening()
            animationController.phase = ConversationPhase.IDLE
            _uiState.update { it.copy(phase = ConversationPhase.IDLE, statusText = "Live · Ready") }
        } else {
            startListening()
        }
    }

    fun startListening() {
        robotUnsolicitedSpeech = false
        robotRetryJob?.cancel()
        robotRetryJob = null
        if (robotMode && _uiState.value.robotArmed && SystemClock.elapsedRealtime() >= robotArmedUntil) {
            disarmRobot()
            return
        }
        localLlmService.cancelGeneration()
        kokoroTtsService.cancelSynthesis()
        activeReplyJob?.cancel()
        speechController.stopSpeaking()
        animationController.phase = ConversationPhase.LISTENING
        animationController.setEmotionState(Emotion.WARM, 0.9f)
        _uiState.update {
            it.copy(
                phase = ConversationPhase.LISTENING,
                emotion = Emotion.WARM,
                statusText = "Listening…",
                robotWaitingForWake = robotMode && it.robotArmed && SystemClock.elapsedRealtime() >= robotFollowUpUntil,
                errorBanner = null,
            )
        }
        speechController.startListening(localOnly = robotMode && _uiState.value.robotArmed)
    }

    fun stopAllAudio() {
        disarmRobot()
        _uiState.update { it.copy(robotLookRequest = 0L, robotAmbientLook = false) }
        localLlmService.cancelGeneration()
        kokoroTtsService.cancelSynthesis()
        activeReplyJob?.cancel()
        speechController.stopListening()
        speechController.stopSpeaking()
        animationController.phase = ConversationPhase.IDLE
        _uiState.update {
            it.copy(
                phase = ConversationPhase.IDLE,
                statusText = "Live · Ready",
                micLevel = 0f,
            )
        }
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        robotUnsolicitedSpeech = false
        initiative.activity(SystemClock.elapsedRealtime())
        localLlmService.cancelGeneration()
        kokoroTtsService.cancelSynthesis()
        activeReplyJob?.cancel()
        speechController.stopListening()
        speechController.stopSpeaking()

        animationController.phase = ConversationPhase.THINKING
        animationController.setEmotionState(Emotion.THOUGHTFUL, 0.9f)
        _uiState.update {
            it.copy(
                phase = ConversationPhase.THINKING,
                emotion = Emotion.THOUGHTFUL,
                statusText = "Thinking…",
                captionSpeaker = "You",
                captionText = text,
                errorBanner = null,
            )
        }

        val currentSettings = _uiState.value.settings
        val useStreamingSpeech = currentSettings.speakReplies &&
            !(currentSettings.preferBackendVoice &&
                (currentSettings.backendMode == BackendMode.TALKINGTESS_GATEWAY ||
                    (currentSettings.backendMode == BackendMode.AUTO_SMART && !localLlmService.isModelReady(currentSettings.selectedModelId))))

        if (useStreamingSpeech) {
            speechController.beginStreamSpeech()
        }

        activeReplyJob = viewModelScope.launch {
            runCatching {
                brain.generateReplyStream(
                    userText = text,
                    settings = currentSettings,
                    onVisibleTextUpdate = { partial ->
                        val clean = partial.trim()
                        if (clean.isNotEmpty()) {
                            _uiState.update {
                                it.copy(
                                    captionSpeaker = "Tess",
                                    captionText = clean,
                                )
                            }
                        }
                    },
                    onSentenceReady = { sentence ->
                        if (useStreamingSpeech) {
                            speechController.enqueueSpeechSentence(sentence)
                        }
                    },
                )
            }.onSuccess { reply ->
                if (reply.shouldLaugh) {
                    animationController.triggerLaugh(2.2f)
                } else {
                    animationController.setEmotionState(reply.emotion, 1.0f)
                }
                _uiState.update {
                    it.copy(
                        emotion = reply.emotion,
                        captionSpeaker = "Tess",
                        captionText = reply.text,
                        sourceLabel = reply.sourceLabel,
                        notes = memoryStore.listNotes(),
                        history = memoryStore.recentHistory(30),
                    )
                }

                if (useStreamingSpeech) {
                    speechController.endStreamSpeech()
                } else if (currentSettings.speakReplies) {
                    val gatewayWav = brain.fetchGatewaySpeechWav(reply.text, currentSettings)
                    speechController.speak(reply.text, gatewayWav)
                } else {
                    animationController.phase = ConversationPhase.IDLE
                    _uiState.update { it.copy(phase = ConversationPhase.IDLE, statusText = "Live · Ready") }
                    if (robotMode && _uiState.value.robotArmed) {
                        robotFollowUpUntil = SystemClock.elapsedRealtime() + 45_000L
                        scheduleRobotListen()
                    }
                }
            }.onFailure { err ->
                speechController.stopSpeaking()
                if (err is CancellationException) {
                    return@onFailure
                }
                animationController.phase = ConversationPhase.IDLE
                animationController.setEmotionState(Emotion.EMPATHETIC, 0.8f)
                _uiState.update {
                    it.copy(
                        phase = ConversationPhase.IDLE,
                        emotion = Emotion.EMPATHETIC,
                        statusText = "Live · Ready",
                        errorBanner = err.message ?: "Could not generate response",
                    )
                }
                if (robotMode) disarmRobot()
            }
        }
    }

    fun previewEmotion(emotion: Emotion) {
        if (emotion == Emotion.LAUGHING) {
            animationController.triggerLaugh(2.4f)
        } else {
            animationController.setEmotionState(emotion, 1.0f)
        }
        _uiState.update { it.copy(emotion = emotion) }
    }

    fun triggerQuickDemoSpeech() {
        val sample = "Hey! It's so nice to actually talk face to face like this. I'm right here listening whenever you want to chat."
        animationController.setEmotionState(Emotion.HAPPY, 0.95f)
        _uiState.update {
            it.copy(
                emotion = Emotion.HAPPY,
                captionSpeaker = "Tess",
                captionText = sample,
            )
        }
        speechController.speak(sample)
    }

    fun addMemoryNote(text: String) {
        runCatching { memoryStore.addNote(text) }
            .onSuccess {
                _uiState.update { it.copy(notes = memoryStore.listNotes(), errorBanner = null) }
            }
            .onFailure { err ->
                _uiState.update { it.copy(errorBanner = err.message) }
            }
    }

    fun removeMemoryNote(id: Long) {
        runCatching { memoryStore.removeNote(id) }
        _uiState.update { it.copy(notes = memoryStore.listNotes()) }
    }

    fun clearHistory() {
        memoryStore.clearHistory()
        _uiState.update {
            it.copy(
                history = emptyList(),
                captionSpeaker = "Tess",
                captionText = "Conversation history cleared — fresh start!",
            )
        }
    }

    fun updateSettings(updated: CompanionSettings) {
        brain.clearReachabilityCache()
        memoryStore.saveSettings(updated)
        animationController.reducedMotion = updated.reducedMotion
        localLlmService.syncCatalogStatus(updated.selectedModelId)
        kokoroTtsService.syncCatalogStatus(updated.selectedVoicePackId, updated.selectedVoiceId)
        _uiState.update {
            it.copy(
                settings = updated,
                sourceLabel = resolveSourceLabel(updated),
            )
        }
    }

    fun testVoice() = previewVoice()

    fun ttsStatusSummary(): String = speechController.getTtsStatusSummary()

    fun testBackendConnection() {
        val s = _uiState.value.settings
        _uiState.update { it.copy(isTestingConnection = true, healthResult = null) }
        viewModelScope.launch {
            val health = brain.testConnection(s)
            _uiState.update { it.copy(isTestingConnection = false, healthResult = health) }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorBanner = null) }
    }

    override fun onCleared() {
        super.onCleared()
        robotRetryJob?.cancel()
        robotExpiryJob?.cancel()
        activeReplyJob?.cancel()
        downloadManager.shutdown()
        voiceDownloadManager.shutdown()
        localLlmService.release()
        kokoroTtsService.release()
        speechController.release()
    }
}
