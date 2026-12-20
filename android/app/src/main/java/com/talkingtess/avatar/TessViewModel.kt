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
import com.talkingtess.avatar.lipsync.LipSyncEngine
import com.talkingtess.avatar.memory.BackendMode
import com.talkingtess.avatar.memory.ChatMessage
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.MemoryNote
import com.talkingtess.avatar.memory.SqliteTessMemoryStore
import com.talkingtess.avatar.speech.TessSpeechController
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
    private val brain = TessBrain(memoryStore)

    private val _uiState = MutableStateFlow(CallUiState())
    val uiState: StateFlow<CallUiState> = _uiState.asStateFlow()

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
            // React subtly with empathetic or curious expression while user is talking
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
        com.talkingtess.avatar.diagnostics.TessDiagnostics.init(application)
        val loadedSettings = memoryStore.loadSettings()
        animationController.reducedMotion = loadedSettings.reducedMotion
        _uiState.update {
            it.copy(
                settings = loadedSettings,
                notes = memoryStore.listNotes(),
                history = memoryStore.recentHistory(30),
                sourceLabel = when (loadedSettings.backendMode) {
                    BackendMode.OFFLINE_ONLY -> "Standalone Offline"
                    BackendMode.TALKINGTESS_GATEWAY -> "TalkingTess Gateway"
                    BackendMode.OLLAMA_DIRECT -> "Ollama (${loadedSettings.modelName})"
                    BackendMode.OPENAI_COMPATIBLE -> "Self-Hosted API"
                    BackendMode.AUTO_SMART -> "Auto Local + Offline"
                },
            )
        }
    }

    /**
     * Called on the Choreographer 60 FPS loop by TessFilamentRenderer.
     */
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
        activeReplyJob = viewModelScope.launch {
            runCatching {
                brain.generateReply(text, currentSettings)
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

                if (currentSettings.speakReplies) {
                    val gatewayWav = if (currentSettings.preferBackendVoice &&
                        (currentSettings.backendMode == BackendMode.TALKINGTESS_GATEWAY ||
                            currentSettings.backendMode == BackendMode.AUTO_SMART)
                    ) {
                        brain.fetchGatewaySpeechWav(reply.text, currentSettings)
                    } else null
                    speechController.speak(reply.text, gatewayWav)
                } else {
                    animationController.phase = ConversationPhase.IDLE
                    _uiState.update { it.copy(phase = ConversationPhase.IDLE, statusText = "Live · Ready") }
                }
            }.onFailure { err ->
                animationController.phase = ConversationPhase.IDLE
                animationController.setEmotionState(Emotion.EMPATHETIC, 0.8f)
                _uiState.update {
                    it.copy(
                        phase = ConversationPhase.IDLE,
                        emotion = Emotion.EMPATHETIC,
                        statusText = "Live · Ready",
                        errorBanner = err.message ?: "Could not reach backend server",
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
        _uiState.update {
            it.copy(
                settings = updated,
                sourceLabel = when (updated.backendMode) {
                    BackendMode.OFFLINE_ONLY -> "Standalone Offline"
                    BackendMode.TALKINGTESS_GATEWAY -> "TalkingTess Gateway"
                    BackendMode.OLLAMA_DIRECT -> "Ollama (${updated.modelName})"
                    BackendMode.OPENAI_COMPATIBLE -> "Self-Hosted API"
                    BackendMode.AUTO_SMART -> "Auto Local + Offline"
                },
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
        speechController.release()
    }
}
