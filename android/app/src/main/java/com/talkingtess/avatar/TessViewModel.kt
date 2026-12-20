package com.talkingtess.avatar

import android.app.Application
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
import com.talkingtess.avatar.speech.TessSpeechController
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
)

class TessViewModel(application: Application) : AndroidViewModel(application) {
    val memoryStore = SqliteTessMemoryStore(application)
    val lipSync = LipSyncEngine()
    val animationController = FacialAnimationController(lipSync)
    val resourceMonitor = DeviceResourceMonitor(application)
    val downloadManager = ModelDownloadManager(application)
    val localLlmService = OnDeviceLlmService(application, downloadManager, resourceMonitor)
    private val brain = TessBrain(memoryStore, localLlm = localLlmService)

    private val _uiState = MutableStateFlow(CallUiState())
    val uiState: StateFlow<CallUiState> = _uiState.asStateFlow()

    val modelDownloadStates: StateFlow<Map<String, ModelDownloadState>> = downloadManager.states
    val llmStats: StateFlow<LlmPerformanceStats> = localLlmService.stats

    @Volatile
    private var liveMicLevel: Float = 0f

    private var activeReplyJob: Job? = null

    val speechController = TessSpeechController(
        context = application,
        lipSync = lipSync,
        onListeningRms = { rms ->
            liveMicLevel = rms
            _uiState.update { it.copy(micLevel = rms) }
        },
        onPartialTranscript = { partial ->
            _uiState.update {
                it.copy(
                    partialTranscript = partial,
                    captionSpeaker = "You",
                    captionText = partial,
                )
            }
            val hint = EmotionClassifier.inferEmotion(partial)
            if (hint == Emotion.EMPATHETIC || hint == Emotion.LAUGHING || hint == Emotion.CURIOUS) {
                animationController.setEmotionState(hint, 0.7f)
                _uiState.update { it.copy(emotion = hint) }
            }
        },
        onFinalTranscript = { transcript ->
            liveMicLevel = 0f
            _uiState.update { it.copy(partialTranscript = "", micLevel = 0f) }
            sendMessage(transcript)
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
            if (_uiState.value.settings.handsFreeLoop) {
                startListening()
            }
        },
        onAudioWarning = { warning ->
            _uiState.update { it.copy(errorBanner = warning) }
        },
    )

    init {
        TessDiagnostics.init(application)
        val loadedSettings = memoryStore.loadSettings()
        animationController.reducedMotion = loadedSettings.reducedMotion
        localLlmService.syncCatalogStatus(loadedSettings.selectedModelId)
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

    fun startOrResumeModelDownload(modelId: String) {
        downloadManager.startOrResumeDownload(modelId)
    }

    fun pauseModelDownload(modelId: String) {
        downloadManager.pauseDownload(modelId)
    }

    fun deleteLocalModel(modelId: String) {
        downloadManager.deleteModel(modelId) {
            localLlmService.unloadModelIfMatches(modelId)
        }
        val current = _uiState.value.settings
        localLlmService.syncCatalogStatus(current.selectedModelId)
        _uiState.update { it.copy(sourceLabel = resolveSourceLabel(current)) }
    }

    fun unloadLocalModel() {
        localLlmService.unloadModel()
    }

    fun onAppForegrounded() {
        localLlmService.onAppForegrounded()
    }

    fun onAppBackgrounded() {
        activeReplyJob?.cancel()
        localLlmService.onAppBackgrounded()
        speechController.stopSpeaking()
    }

    fun onTrimMemory(level: Int) {
        localLlmService.onTrimMemory(level)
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
        localLlmService.cancelGeneration()
        activeReplyJob?.cancel()
        speechController.stopSpeaking()
        animationController.phase = ConversationPhase.LISTENING
        animationController.setEmotionState(Emotion.WARM, 0.9f)
        _uiState.update {
            it.copy(
                phase = ConversationPhase.LISTENING,
                emotion = Emotion.WARM,
                statusText = "Listening…",
                errorBanner = null,
            )
        }
        speechController.startListening()
    }

    fun stopAllAudio() {
        localLlmService.cancelGeneration()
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
        localLlmService.cancelGeneration()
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
        _uiState.update {
            it.copy(
                settings = updated,
                sourceLabel = resolveSourceLabel(updated),
            )
        }
    }

    fun testVoice() {
        val sample = "Hi! Can you hear me clearly? My voice and lip sync are working together."
        animationController.setEmotionState(Emotion.HAPPY, 0.9f)
        _uiState.update {
            it.copy(
                emotion = Emotion.HAPPY,
                captionSpeaker = "Tess",
                captionText = sample,
                errorBanner = null,
            )
        }
        speechController.speak(sample)
    }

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
        activeReplyJob?.cancel()
        downloadManager.shutdown()
        localLlmService.release()
        speechController.release()
    }
}
