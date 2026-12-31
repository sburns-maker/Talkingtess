package com.talkingtess.avatar

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.talkingtess.avatar.ai.BackendHealth
import com.talkingtess.avatar.ai.CloudUsageSnapshot
import com.talkingtess.avatar.ai.CloudUsageTracker
import com.talkingtess.avatar.ai.EmotionClassifier
import com.talkingtess.avatar.ai.ResponseTierCoordinator
import com.talkingtess.avatar.ai.SharedPrefsUsageStore
import com.talkingtess.avatar.ai.TessBrain
import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.DeskDisplayPolicy
import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.animation.FacialAnimationController
import com.talkingtess.avatar.diagnostics.LatencySummary
import com.talkingtess.avatar.diagnostics.LatencyTracker
import com.talkingtess.avatar.diagnostics.ResponseTier
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.hardware.ActuatorConnectionState
import com.talkingtess.avatar.hardware.AndroidBleHeadActuatorTransport
import com.talkingtess.avatar.hardware.BleDeviceCandidate
import com.talkingtess.avatar.hardware.DeviceProfile
import com.talkingtess.avatar.hardware.DeviceProfileTier
import com.talkingtess.avatar.hardware.HeadActuatorBridge
import com.talkingtess.avatar.hardware.HeadGesture
import com.talkingtess.avatar.hardware.HeadMotionController
import com.talkingtess.avatar.hardware.ServoCalibrationConfig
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
import com.talkingtess.avatar.memory.MemoryRecall
import com.talkingtess.avatar.memory.SqliteTessMemoryStore
import com.talkingtess.avatar.news.InternetLookupService
import com.talkingtess.avatar.news.NewsMatch
import com.talkingtess.avatar.news.NewsMatchRules
import com.talkingtess.avatar.news.NewsRadar
import com.talkingtess.avatar.robot.AutonomyAction
import com.talkingtess.avatar.robot.AutonomyScheduler
import com.talkingtess.avatar.robot.ReflexEntry
import com.talkingtess.avatar.robot.ReflexSelector
import com.talkingtess.avatar.robot.RobotCommands
import com.talkingtess.avatar.robot.RobotExpression
import com.talkingtess.avatar.robot.RobotInitiative
import com.talkingtess.avatar.security.AndroidKeystoreCredentialVault
import com.talkingtess.avatar.speech.EchoAndLoopGuard
import com.talkingtess.avatar.speech.KokoroTtsService
import com.talkingtess.avatar.speech.KokoroVoiceCatalog
import com.talkingtess.avatar.speech.NeuralTtsStats
import com.talkingtess.avatar.speech.ReflexAudioCache
import com.talkingtess.avatar.speech.ReflexCacheProgress
import com.talkingtess.avatar.speech.TessSpeechController
import com.talkingtess.avatar.speech.VoiceDownloadState
import com.talkingtess.avatar.speech.VoiceEngineMode
import com.talkingtess.avatar.speech.VoiceModelDownloadManager
import com.talkingtess.avatar.speech.VoicePlaybackConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File
import java.util.Calendar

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
    val robotExpression: RobotExpression = RobotExpression.NEUTRAL,
    val cloudKeyMasked: String = "Not configured",
    val newsStatus: String = "News radar off",
    val newsFirstLink: String = "",
    val newsSecondLink: String = "",
    val newsLinks: List<Pair<String, String>> = emptyList(),
    // v2.9.1 ESP32 enclosure & autonomy state
    val esp32Status: String = "Hardware disabled (software-only)",
    val esp32Connected: Boolean = false,
    val esp32LiveArmed: Boolean = false,
    val esp32EstopLatched: Boolean = false,
    val esp32SimulatedYaw: Float = 0f,
    val esp32SimulatedPitch: Float = 0f,
    val esp32DiscoveredDevices: List<BleDeviceCandidate> = emptyList(),
    val autonomyStatus: String = "Autonomy off",
)

class TessViewModel(application: Application) : AndroidViewModel(application) {
    val memoryStore = SqliteTessMemoryStore(application)
    val lipSync = LipSyncEngine()
    val animationController = FacialAnimationController(lipSync)
    val resourceMonitor = DeviceResourceMonitor(application)
    val cpuCoordinator = CpuWorkloadCoordinator()
    val latencyTracker = LatencyTracker()

    // Secure optional cloud credential vault & monthly budget tracker
    val credentialVault = AndroidKeystoreCredentialVault(application)
    val cloudUsageTracker = CloudUsageTracker(SharedPrefsUsageStore(application))

    // Hardware profile & isolated ESP32 pan/tilt controller (simulated mode default, live motion locked until calibrated)
    val deviceProfile: DeviceProfileTier = DeviceProfile.detect(
        totalRamMb = resourceMonitor.snapshot().totalRamMb,
        cpuCores = resourceMonitor.snapshot().cpuCores,
    )
    val headActuator = HeadActuatorBridge()
    val bleActuator = AndroidBleHeadActuatorTransport(
        context = application,
        onUnexpectedDisconnect = {
            _uiState.update {
                it.copy(
                    esp32Connected = false,
                    esp32LiveArmed = false,
                    esp32Status = "BLE connection lost — reconnecting…",
                )
            }
        },
    )
    val headMotionController = HeadMotionController(bleTransport = bleActuator)
    private val autonomyScheduler = AutonomyScheduler()

    // On-device LLM (Qwen3 via llama.cpp)
    val downloadManager = ModelDownloadManager(application)
    val localLlmService = OnDeviceLlmService(application, downloadManager, resourceMonitor, cpuCoordinator)
    private val brain = TessBrain(
        memory = memoryStore,
        localLlm = localLlmService,
        credentialStore = credentialVault,
        usageTracker = cloudUsageTracker,
        latencyTracker = latencyTracker,
    )

    // On-device neural TTS (Kokoro 82M via sherpa-onnx) + Reflex PCM cache
    val voiceDownloadManager = VoiceModelDownloadManager(application)
    val kokoroTtsService = KokoroTtsService(application, voiceDownloadManager, resourceMonitor, cpuCoordinator)
    private val reflexSelector = ReflexSelector()
    private val tierCoordinator = ResponseTierCoordinator(reflexSelector)
    private val echoGuard = EchoAndLoopGuard()
    val reflexAudioCache = ReflexAudioCache(
        cacheRootDir = File(application.filesDir, "reflex_cache"),
        neuralTts = kokoroTtsService,
        cpuCoordinator = cpuCoordinator,
        resourceMonitor = resourceMonitor,
        isLiveSpeechBusy = { _uiState.value.phase != ConversationPhase.IDLE || speechController.isSpeakingNow() },
    )

    private val _uiState = MutableStateFlow(CallUiState())
    val uiState: StateFlow<CallUiState> = _uiState.asStateFlow()

    val modelDownloadStates: StateFlow<Map<String, ModelDownloadState>> = downloadManager.states
    val llmStats: StateFlow<LlmPerformanceStats> = localLlmService.stats
    val voiceDownloadStates: StateFlow<Map<String, VoiceDownloadState>> = voiceDownloadManager.states
    val neuralTtsStats: StateFlow<NeuralTtsStats> = kokoroTtsService.stats
    val latencySummary: StateFlow<LatencySummary> = latencyTracker.summary
    val reflexCacheProgress: StateFlow<ReflexCacheProgress> = reflexAudioCache.progress
    val cloudUsage: StateFlow<CloudUsageSnapshot> = cloudUsageTracker.usage

    @Volatile
    private var liveMicLevel: Float = 0f

    private var activeReplyJob: Job? = null
    private var robotMode = false
    private var appResumed = false
    private var newsPaused = false
    private var newsJob: Job? = null
    private val newsRadar = NewsRadar()
    private val lookupService = InternetLookupService()
    private val newsPrefs = application.getSharedPreferences("mini_tess_news", android.content.Context.MODE_PRIVATE)
    private var nextNewsCheck = 0L
    private var pendingNews: NewsMatch? = null
    private var pendingNewsAt = 0L
    private var lastAnnouncedHeadline: String? = null
    private var newsOpenerCounter = 0

    fun onAppResumed() {
        appResumed = true
        newsPaused = false
        startNewsLoop()
    }

    fun onAppPaused() {
        appResumed = false
        stopAllAudio()
    }

    private fun canAnnounceNews(): Boolean {
        val state = _uiState.value
        val s = state.settings
        val snap = resourceMonitor.snapshot()
        return appResumed && robotMode && !newsPaused && s.proactiveNewsEnabled &&
            s.speakReplies && s.spontaneityLevel > 0f &&
            !DeskDisplayPolicy.shouldDeferBackgroundWork(snap.thermalLevel, snap.lowMemory) &&
            !initiative.quiet(localHour(), s.quietHoursEnabled, s.quietHoursStart, s.quietHoursEnd) &&
            state.phase == ConversationPhase.IDLE && state.robotLookRequest == 0L &&
            !speechController.isSpeakingNow() && (activeReplyJob?.isActive != true) &&
            initiative.idleDurationMs(SystemClock.elapsedRealtime()) >= 60_000L
    }

    private fun loadSeenNewsQueue(): MutableList<String> {
        val raw = newsPrefs.getString("seen_ordered", null)
        if (!raw.isNullOrBlank()) {
            val out = mutableListOf<String>()
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotEmpty()) out.add(v)
                }
            }
            return out
        }
        // Migrate legacy StringSet from earlier v2.9 builds without dropping seen keys.
        return newsPrefs.getStringSet("seen", emptySet()).orEmpty().toMutableList()
    }

    private fun seenNews(match: NewsMatch): Boolean =
        loadSeenNewsQueue().contains(match.key)

    private fun recordNews(match: NewsMatch) {
        val queue = loadSeenNewsQueue()
        queue.remove(match.key)
        queue.add(match.key)
        while (queue.size > 200) queue.removeAt(0)
        val arr = JSONArray()
        queue.forEach { arr.put(it) }
        newsPrefs.edit()
            .putString("seen_ordered", arr.toString())
            .remove("seen")
            .apply()
    }

    private fun announcePendingNews(): Boolean {
        val match = pendingNews ?: return false
        if (SystemClock.elapsedRealtime() - pendingNewsAt > 20 * 60_000L || seenNews(match)) {
            pendingNews = null
            return false
        }
        if (!canAnnounceNews()) return false
        pendingNews = null
        recordNews(match)
        lastAnnouncedHeadline = match.first.title
        initiative.activity(SystemClock.elapsedRealtime())
        _uiState.update {
            it.copy(
                newsStatus = match.attribution,
                newsFirstLink = match.first.link,
                newsSecondLink = match.second.link,
                newsLinks = match.links,
            )
        }
        val line = match.spokenLine(_uiState.value.settings.familyFriendly, openerVariant = newsOpenerCounter++, localHour = localHour())
        echoGuard.recordTessSpeech(line, SystemClock.elapsedRealtime())
        headMotionController.triggerGesture(HeadGesture.GREETING_PERK)
        speakRobotLine(line, Emotion.SURPRISED, unsolicited = true, expression = RobotExpression.SURPRISE)
        return true
    }

    private fun startNewsLoop() {
        if (newsJob?.isActive == true) return
        newsJob = viewModelScope.launch {
            while (appResumed && robotMode && !newsPaused &&
                (_uiState.value.settings.proactiveNewsEnabled ||
                    _uiState.value.settings.deskBanterEnabled ||
                    _uiState.value.settings.autonomyEnabled)
            ) {
                val s = _uiState.value.settings
                val now = SystemClock.elapsedRealtime()
                val wallNow = System.currentTimeMillis()
                val snap = resourceMonitor.snapshot()
                val deferBg = DeskDisplayPolicy.shouldDeferBackgroundWork(snap.thermalLevel, snap.lowMemory)
                val pollIntervalMs = s.newsPollIntervalMinutes.coerceIn(10, 120) * 60_000L

                if (!deferBg && s.proactiveNewsEnabled &&
                    !autonomyScheduler.isQuietHour(localHour(), s.quietHoursEnabled, s.quietHoursStart, s.quietHoursEnd) &&
                    now >= nextNewsCheck && (_uiState.value.phase == ConversationPhase.IDLE ||
                        _uiState.value.robotWaitingForWake)
                ) {
                    nextNewsCheck = now + pollIntervalMs
                    val cacheSnap = newsRadar.findWithCache(nowMs = wallNow, cacheTtlMs = minOf(pollIntervalMs / 2, 5 * 60_000L))
                    val found = cacheSnap.matches.firstOrNull {
                        !seenNews(it) && it.significanceScore >= NewsMatchRules.MIN_PROACTIVE_SIGNIFICANCE
                    }
                    if (appResumed && robotMode && !newsPaused && _uiState.value.settings.proactiveNewsEnabled) {
                        pendingNews = found
                        pendingNewsAt = SystemClock.elapsedRealtime()
                        val cacheTag = if (cacheSnap.fromFallbackCache) " (cached)" else ""
                        _uiState.update {
                            it.copy(
                                newsStatus = when {
                                    found != null -> "Breaking alert ready · ${found.attributionWithTimestamp(wallNow)}$cacheTag"
                                    cacheSnap.matches.isEmpty() -> "No new corroborated headline (CNN/BBC/Guardian)$cacheTag"
                                    else -> "No major new breaking story$cacheTag"
                                },
                            )
                        }
                    }
                }

                val state = _uiState.value
                val action = autonomyScheduler.evaluateTick(
                    nowMs = SystemClock.elapsedRealtime(),
                    localHour = localHour(),
                    phase = state.phase,
                    isSpeakingNow = speechController.isSpeakingNow() || activeReplyJob?.isActive == true,
                    isCameraBusy = state.robotLookRequest != 0L,
                    thermalLevel = snap.thermalLevel,
                    lowMemory = snap.lowMemory,
                    settings = s,
                    notes = state.notes,
                    recentHistory = state.history,
                    pendingNews = if (!state.robotArmed) pendingNews else null,
                    lastNewsHeadline = lastAnnouncedHeadline,
                )
                when (action) {
                    is AutonomyAction.SpeakNews -> announcePendingNews()
                    is AutonomyAction.SpeakSpontaneous -> {
                        headMotionController.triggerGesture(action.gesture)
                        speakRobotLine(action.line, Emotion.PLAYFUL, unsolicited = true, expression = action.expression)
                    }
                    is AutonomyAction.UpdateExpression -> {
                        if (_uiState.value.phase == ConversationPhase.IDLE && !state.robotArmed) {
                            _uiState.update { it.copy(robotExpression = action.expression) }
                        }
                    }
                    AutonomyAction.None -> Unit
                }
                delay(15_000L)
            }
        }
    }

    fun checkNewsNow() {
        if (!appResumed || !robotMode) return
        localLlmService.cancelGeneration()
        kokoroTtsService.cancelSynthesis()
        activeReplyJob?.cancel()
        robotRetryJob?.cancel()
        speechController.stopListening()
        speechController.stopSpeaking()
        animationController.phase = ConversationPhase.THINKING
        _uiState.update {
            it.copy(
                phase = ConversationPhase.THINKING,
                robotWaitingForWake = false,
                statusText = "Checking CNN, BBC & Guardian…",
                newsStatus = "Checking CNN, BBC News & The Guardian…",
            )
        }
        activeReplyJob = viewModelScope.launch {
            val wallNow = System.currentTimeMillis()
            val cacheSnap = newsRadar.findWithCache(nowMs = wallNow, forceRefresh = true)
            val best = cacheSnap.matches.firstOrNull()
            if (!appResumed || !robotMode) return@launch
            val line = best?.spokenLine(_uiState.value.settings.familyFriendly, openerVariant = newsOpenerCounter++, localHour = localHour())
                ?: "I couldn't confirm a fresh matching headline across at least two of CNN, BBC News, and The Guardian. Not going to make anything up."
            if (best != null) {
                recordNews(best)
                lastAnnouncedHeadline = best.first.title
            }
            val cacheTag = if (cacheSnap.fromFallbackCache) " (cached offline)" else ""
            _uiState.update {
                it.copy(
                    newsStatus = (best?.attributionWithTimestamp(wallNow) ?: "No corroborated headline available") + cacheTag,
                    newsFirstLink = best?.first?.link.orEmpty(),
                    newsSecondLink = best?.second?.link.orEmpty(),
                    newsLinks = best?.links.orEmpty(),
                )
            }
            speakRobotLine(line, Emotion.THOUGHTFUL)
        }
    }

    private fun handleInternetLookup(
        userText: String,
        lookupQuery: String,
        weatherCity: String?,
        isWeather: Boolean,
    ) {
        val currentSettings = _uiState.value.settings
        animationController.phase = ConversationPhase.THINKING
        _uiState.update {
            it.copy(
                phase = ConversationPhase.THINKING,
                robotWaitingForWake = false,
                robotExpression = RobotExpression.THINKING,
                statusText = if (isWeather) "Checking weather…" else "Searching the web…",
            )
        }
        activeReplyJob = viewModelScope.launch {
            val result = if (isWeather) {
                lookupService.lookupWeather(weatherCity, currentSettings.familyFriendly)
            } else {
                lookupService.searchWeb(lookupQuery, currentSettings.familyFriendly)
            }
            memoryStore.appendTurn(userText, result.spokenLine)
            _uiState.update {
                it.copy(
                    history = memoryStore.recentHistory(30),
                    sourceLabel = result.attribution,
                    newsStatus = result.attribution,
                    newsFirstLink = result.sourceUrl,
                    newsSecondLink = "",
                    newsLinks = if (result.sourceUrl.isNotBlank()) listOf(result.attribution to result.sourceUrl) else emptyList(),
                )
            }
            if (robotMode) {
                speakRobotLine(result.spokenLine, Emotion.CURIOUS, expression = RobotExpression.SPEAKING)
            } else {
                lastSpokenText = result.spokenLine
                animationController.setEmotionState(Emotion.CURIOUS, 0.8f)
                animationController.phase = if (currentSettings.speakReplies) ConversationPhase.SPEAKING else ConversationPhase.IDLE
                _uiState.update {
                    it.copy(
                        captionSpeaker = "Tess",
                        captionText = result.spokenLine,
                        phase = animationController.phase,
                        statusText = result.attribution,
                    )
                }
                if (currentSettings.speakReplies) {
                    echoGuard.recordTessSpeech(result.spokenLine, SystemClock.elapsedRealtime())
                    speechController.speak(result.spokenLine)
                }
            }
        }
    }

    private var robotArmedUntil = 0L
    private var robotFollowUpUntil = 0L
    private var robotRetryJob: Job? = null
    private var robotExpiryJob: Job? = null
    private var nextLookId = 0L
    private val initiative = RobotInitiative()
    private var robotUnsolicitedSpeech = false
    private var lastSpokenText = ""
    private var lastSpokenEndedMs = 0L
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
            if (!robotMode || !_uiState.value.robotArmed) {
                if (hint == Emotion.EMPATHETIC || hint == Emotion.LAUGHING || hint == Emotion.CURIOUS) {
                    animationController.setEmotionState(hint, 0.7f)
                    _uiState.update { it.copy(emotion = hint) }
                }
            }
        },
        onFinalTranscript = { transcript ->
            liveMicLevel = 0f
            _uiState.update { it.copy(partialTranscript = "", micLevel = 0f) }
            val nowMs = SystemClock.elapsedRealtime()
            // Reject Tess's own speaker output leaking into the microphone.
            if (echoGuard.isSelfEcho(transcript, nowMs)) {
                TessDiagnostics.record("ECHO", "Rejected suspected self-echo len=${transcript.length}")
                if (robotMode && _uiState.value.robotArmed) {
                    animationController.phase = ConversationPhase.IDLE
                    _uiState.update { it.copy(phase = ConversationPhase.IDLE, statusText = "Live · Ready") }
                    scheduleRobotListen()
                } else {
                    animationController.phase = ConversationPhase.IDLE
                    _uiState.update { it.copy(phase = ConversationPhase.IDLE, statusText = "Live · Ready") }
                }
                return@TessSpeechController
            }
            if (robotMode) {
                if (_uiState.value.phase == ConversationPhase.LISTENING) handleRobotTranscript(transcript)
            } else {
                sendMessage(transcript)
            }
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
                    robotExpression = if (robotMode) idleRobotExpr() else it.robotExpression,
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
            lastSpokenEndedMs = SystemClock.elapsedRealtime()
            if (lastSpokenText.isNotEmpty()) {
                echoGuard.recordTessSpeech(lastSpokenText, lastSpokenEndedMs)
            }
            animationController.phase = ConversationPhase.IDLE
            _uiState.update {
                it.copy(
                    phase = ConversationPhase.IDLE,
                    statusText = "Live · Ready",
                )
            }
            if (robotMode) {
                if (_uiState.value.robotArmed) {
                    if (!robotUnsolicitedSpeech) robotFollowUpUntil = lastSpokenEndedMs + 45_000L
                    else robotFollowUpUntil = 0L
                    robotUnsolicitedSpeech = false
                    initiative.activity(lastSpokenEndedMs)
                    scheduleRobotListen()
                } else {
                    // Gently settle back to neutral after speech when unarmed
                    _uiState.update { it.copy(robotExpression = RobotExpression.NEUTRAL) }
                }
            } else if (_uiState.value.settings.handsFreeLoop) {
                val reopenDelay = echoGuard.recommendedMicReopenDelayMs(lastSpokenEndedMs, 420L)
                viewModelScope.launch {
                    delay(reopenDelay)
                    if (!robotMode && _uiState.value.settings.handsFreeLoop && _uiState.value.phase == ConversationPhase.IDLE) {
                        startListening()
                    }
                }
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
        latencyTracker = latencyTracker,
    )

    init {
        TessDiagnostics.init(application)
        val loadedSettings = memoryStore.loadSettings()
        animationController.reducedMotion = loadedSettings.reducedMotion
        headActuator.enabled = loadedSettings.esp32HeadEnabled
        syncHeadControllerFromSettings(loadedSettings)
        viewModelScope.launch {
            bleActuator.discoveredDevices.collect { devices ->
                _uiState.update { it.copy(esp32DiscoveredDevices = devices) }
            }
        }
        viewModelScope.launch {
            bleActuator.stateFlow.collect { connState ->
                if (!_uiState.value.settings.esp32SimulatedMode) {
                    _uiState.update {
                        it.copy(
                            esp32Connected = connState == ActuatorConnectionState.CONNECTED,
                            esp32Status = headMotionController.statusText,
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            bleActuator.statusFlow.collect { text ->
                if (!_uiState.value.settings.esp32SimulatedMode && !headMotionController.estopLatched) {
                    _uiState.update { it.copy(esp32Status = text) }
                }
            }
        }
        localLlmService.syncCatalogStatus(loadedSettings.selectedModelId)
        kokoroTtsService.syncCatalogStatus(loadedSettings.selectedVoicePackId, loadedSettings.selectedVoiceId)
        reflexAudioCache.refreshProgress(
            loadedSettings.selectedVoicePackId,
            loadedSettings.selectedVoiceId,
            loadedSettings.speechSpeed,
        )
        _uiState.update {
            it.copy(
                settings = loadedSettings,
                notes = memoryStore.listNotes(),
                history = memoryStore.recentHistory(30),
                sourceLabel = resolveSourceLabel(loadedSettings),
                cloudKeyMasked = credentialVault.maskedSummary(),
                newsStatus = if (loadedSettings.proactiveNewsEnabled) "News radar enabled" else "News radar off",
            )
        }
        TessDiagnostics.record(
            "HW",
            "DeviceProfile=${deviceProfile.displayName} robotThreads=${deviceProfile.recommendedRobotLlmThreads} ctx=${deviceProfile.recommendedContextSize}",
        )
    }

    private fun idleRobotExpr(): RobotExpression {
        val s = _uiState.value.settings
        return initiative.idleExpression(
            now = SystemClock.elapsedRealtime(),
            hour = localHour(),
            quietEnabled = s.quietHoursEnabled,
            quietStart = s.quietHoursStart,
            quietEnd = s.quietHoursEnd,
        )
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
            BackendMode.CLOUD_ACCELERATED ->
                if (credentialVault.hasCloudApiKey()) {
                    "Cloud (${settings.cloudModelName})"
                } else {
                    "Cloud (Key not set)"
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

    // Cloud credential & budget actions
    fun saveCloudApiKey(apiKey: String) {
        credentialVault.setCloudApiKey(apiKey)
        val current = _uiState.value.settings
        _uiState.update {
            it.copy(
                cloudKeyMasked = credentialVault.maskedSummary(),
                sourceLabel = resolveSourceLabel(current),
            )
        }
    }

    fun clearCloudApiKey() {
        credentialVault.clearCloudApiKey()
        val current = _uiState.value.settings
        _uiState.update {
            it.copy(
                cloudKeyMasked = credentialVault.maskedSummary(),
                sourceLabel = resolveSourceLabel(current),
            )
        }
    }

    fun resetCloudUsage() {
        cloudUsageTracker.resetUsage()
    }

    // Reflex cache warmup
    fun warmReflexCacheNow() {
        val s = _uiState.value.settings
        if (!kokoroTtsService.isPackReady(s.selectedVoicePackId)) {
            _uiState.update { it.copy(errorBanner = "Download a Kokoro voice pack first to pre-generate Reflex audio.") }
            return
        }
        reflexAudioCache.startBackgroundWarmup(s.selectedVoicePackId, s.selectedVoiceId, s.speechSpeed)
    }

    private fun syncHeadControllerFromSettings(s: CompanionSettings) {
        headMotionController.enabled = s.esp32HeadEnabled
        headMotionController.setSimulatedMode(s.esp32SimulatedMode)
        headMotionController.calibration = ServoCalibrationConfig(
            panPin = s.esp32PanPin,
            tiltPin = s.esp32TiltPin,
            panMinDeg = s.esp32PanMinDeg,
            panMaxDeg = s.esp32PanMaxDeg,
            tiltMinDeg = s.esp32TiltMinDeg,
            tiltMaxDeg = s.esp32TiltMaxDeg,
            panCenterOffsetDeg = s.esp32PanNeutralOffsetDeg,
            tiltCenterOffsetDeg = s.esp32TiltNeutralOffsetDeg,
            invertPan = s.esp32InvertPan,
            invertTilt = s.esp32InvertTilt,
            maxSpeedDegPerSec = s.esp32MaxSpeedDps,
            isCalibrated = s.esp32Calibrated,
            liveMovementArmed = s.esp32LiveArmed && !headMotionController.estopLatched,
        )
    }

    private fun refreshEsp32UiState() {
        _uiState.update {
            it.copy(
                esp32Status = headMotionController.statusText,
                esp32Connected = headMotionController.connectionState == ActuatorConnectionState.CONNECTED,
                esp32LiveArmed = headMotionController.isLiveMovementPermitted,
                esp32EstopLatched = headMotionController.estopLatched,
                esp32SimulatedYaw = headMotionController.simulator.simulatedYawDeg,
                esp32SimulatedPitch = headMotionController.simulator.simulatedPitchDeg,
            )
        }
    }

    // Isolated ESP32 pan/tilt enclosure hooks (safe no-op when disabled or disconnected)
    fun pushActuatorPose(pose: AvatarPose, expression: RobotExpression) {
        val state = _uiState.value
        val frame = headMotionController.stepAndMaybeSend(
            pose = pose,
            expression = expression,
            phase = state.phase,
            dtSec = 1f / 30f,
            thermalLevel = resourceMonitor.snapshot().thermalLevel,
        )
        if (frame != null && headMotionController.simulatedMode) {
            _uiState.update {
                it.copy(
                    esp32SimulatedYaw = headMotionController.simulator.simulatedYawDeg,
                    esp32SimulatedPitch = headMotionController.simulator.simulatedPitchDeg,
                )
            }
        }
    }

    fun testActuatorCenter() = centerEsp32()

    fun startBleScan() {
        bleActuator.startScan()
        refreshEsp32UiState()
    }

    fun stopBleScan() {
        bleActuator.stopScan()
        refreshEsp32UiState()
    }

    fun connectEsp32(address: String = "") {
        val s = _uiState.value.settings
        val target = if (s.esp32SimulatedMode) "SIMULATED" else address.ifBlank { s.esp32DeviceAddress }
        if (!s.esp32HeadEnabled) {
            updateSettings(s.copy(esp32HeadEnabled = true, esp32DeviceAddress = if (!s.esp32SimulatedMode) target else s.esp32DeviceAddress))
        } else if (!s.esp32SimulatedMode && target.isNotBlank() && target != s.esp32DeviceAddress) {
            updateSettings(s.copy(esp32DeviceAddress = target))
        }
        val ok = headMotionController.connect(target)
        refreshEsp32UiState()
        if (!ok) {
            _uiState.update { it.copy(errorBanner = headMotionController.statusText) }
        }
    }

    fun disconnectEsp32() {
        headMotionController.disconnect()
        updateSettings(_uiState.value.settings.copy(esp32LiveArmed = false))
        refreshEsp32UiState()
    }

    fun centerEsp32() {
        val ok = headMotionController.center()
        refreshEsp32UiState()
        if (!ok) _uiState.update { it.copy(errorBanner = headMotionController.statusText) }
    }

    fun jogEsp32(deltaYawDeg: Float, deltaPitchDeg: Float) {
        val ok = headMotionController.jog(deltaYawDeg, deltaPitchDeg)
        refreshEsp32UiState()
        if (!ok) _uiState.update { it.copy(errorBanner = headMotionController.statusText) }
    }

    fun triggerHeadGesture(gesture: HeadGesture, forCalibration: Boolean = false) {
        headMotionController.triggerGesture(gesture, forceForCalibration = forCalibration)
        refreshEsp32UiState()
    }

    fun setEsp32CalibratedAndArmed(calibrated: Boolean, armed: Boolean) {
        val updated = _uiState.value.settings.copy(
            esp32Calibrated = calibrated,
            esp32LiveArmed = armed && calibrated && !headMotionController.estopLatched,
        )
        updateSettings(updated)
        refreshEsp32UiState()
    }

    fun triggerEmergencyMotionStop() {
        headMotionController.emergencyStop()
        updateSettings(_uiState.value.settings.copy(esp32LiveArmed = false))
        TessDiagnostics.record("ESP32-ESTOP", "Emergency motion stop triggered by user")
        refreshEsp32UiState()
    }

    fun clearEmergencyMotionStop() {
        headMotionController.clearEmergencyStop(rearmLive = false)
        TessDiagnostics.record("ESP32-ESTOP", "Emergency motion stop cleared (live motion remains disarmed)")
        refreshEsp32UiState()
    }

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
        lastSpokenText = phrase
        speechController.previewVoice(s.selectedVoicePackId, voice.id, s.speechSpeed, phrase)
    }

    // Lifecycle hooks
    fun onAppForegrounded() {
        localLlmService.onAppForegrounded()
        kokoroTtsService.onAppForegrounded()
        if (robotMode) {
            prewarmForRobotMode()
        }
    }

    fun onAppBackgrounded() {
        reflexAudioCache.pauseWarmup()
        stopAllAudio()
        localLlmService.onAppBackgrounded()
        kokoroTtsService.onAppBackgrounded()
        speechController.stopSpeaking()
    }

    fun onTrimMemory(level: Int) {
        reflexAudioCache.pauseWarmup()
        localLlmService.onTrimMemory(level)
        kokoroTtsService.onTrimMemory(level)
    }

    /** Called on the Choreographer 60 FPS loop by TessFilamentRenderer or 30 FPS by RobotFaceScreen. */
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
        cpuCoordinator.setRobotHeadlessMode(enabled)
        if (enabled) {
            initiative.reset(SystemClock.elapsedRealtime())
            _uiState.update { it.copy(robotExpression = idleRobotExpr()) }
            prewarmForRobotMode()
            newsPaused = false
            startNewsLoop()
        } else {
            reflexAudioCache.pauseWarmup()
            _uiState.update { it.copy(robotExpression = RobotExpression.NEUTRAL) }
        }
    }

    private fun prewarmForRobotMode() {
        val s = _uiState.value.settings
        if (!deviceProfile.supportsAggressivePrewarm) return
        if (localLlmService.isModelReady(s.selectedModelId)) {
            localLlmService.prewarmModel(s.selectedModelId, s.contextSize)
        }
        if (kokoroTtsService.isPackReady(s.selectedVoicePackId)) {
            kokoroTtsService.prewarmPack(s.selectedVoicePackId, s.selectedVoiceId)
            if (s.reflexModeEnabled) {
                reflexAudioCache.startBackgroundWarmup(s.selectedVoicePackId, s.selectedVoiceId, s.speechSpeed)
            }
        }
    }

    private fun disarmRobot() {
        robotRetryJob?.cancel()
        robotRetryJob = null
        robotExpiryJob?.cancel()
        robotExpiryJob = null
        robotArmedUntil = 0L
        robotFollowUpUntil = 0L
        robotUnsolicitedSpeech = false
        _uiState.update {
            it.copy(
                robotArmed = false,
                robotWaitingForWake = false,
                robotCompanion = false,
                robotPresence = false,
            )
        }
    }

    fun toggleRobotArm() {
        if (!robotMode) return
        if (_uiState.value.robotArmed) {
            stopAllAudio()
            return
        }
        stopAllAudio()
        newsPaused = false
        startNewsLoop()
        initiative.reset(SystemClock.elapsedRealtime())
        echoGuard.reset()
        robotArmedUntil = SystemClock.elapsedRealtime() + 10 * 60_000L
        robotExpiryJob = viewModelScope.launch {
            delay(10 * 60_000L)
            robotExpiryJob = null
            if (robotMode && _uiState.value.robotArmed) {
                stopAllAudio()
                _uiState.update { it.copy(statusText = "Wake session ended · tap Arm") }
            }
        }
        _uiState.update { it.copy(robotArmed = true, robotWaitingForWake = true, robotExpression = RobotExpression.LISTENING) }
        startListening()
    }

    private fun scheduleRobotListen() {
        robotRetryJob?.cancel()
        if (!robotMode || !_uiState.value.robotArmed) return
        val now = SystemClock.elapsedRealtime()
        val delayMs = echoGuard.recommendedMicReopenDelayMs(now, baseDelayMs = 620L)
        robotRetryJob = viewModelScope.launch {
            delay(delayMs)
            if (!robotMode || !_uiState.value.robotArmed ||
                _uiState.value.phase != ConversationPhase.IDLE || _uiState.value.robotLookRequest != 0L
            ) return@launch
            robotRetryJob = null
            val tickNow = SystemClock.elapsedRealtime()
            if (tickNow >= robotArmedUntil) {
                disarmRobot()
                _uiState.update { it.copy(statusText = "Wake session ended · tap Arm") }
            } else {
                if (announcePendingNews()) return@launch
                val state = _uiState.value
                val s = state.settings
                if (tickNow >= robotFollowUpUntil && state.robotCompanion && s.speakReplies && s.spontaneityLevel > 0f) {
                    if (state.robotPresence && initiative.shouldScan(tickNow, localHour(), s.quietHoursEnabled, s.quietHoursStart, s.quietHoursEnd)) {
                        requestRobotLook(ambient = true)
                        return@launch
                    }
                    val remark = initiative.idleWithContext(
                        now = tickNow,
                        hour = localHour(),
                        quietEnabled = s.quietHoursEnabled,
                        quietStart = s.quietHoursStart,
                        quietEnd = s.quietHoursEnd,
                        spontaneityLevel = s.spontaneityLevel,
                        familyFriendly = s.familyFriendly,
                        notes = state.notes,
                        recentHistory = state.history,
                        lastNewsHeadline = lastAnnouncedHeadline,
                    )
                    if (remark != null) {
                        val boreExpr = RobotExpression.BOREDOM
                        speakRobotLine(remark, Emotion.PLAYFUL, unsolicited = true, expression = boreExpr)
                        return@launch
                    }
                }
                val idleExpr = idleRobotExpr()
                _uiState.update { it.copy(robotExpression = idleExpr) }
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
            initiative.activity(SystemClock.elapsedRealtime())
            _uiState.update { it.copy(robotExpression = RobotExpression.LISTENING) }
            startListening()
        }
    }

    private fun handleRobotTranscript(transcript: String) {
        val armed = _uiState.value.robotArmed
        val now = SystemClock.elapsedRealtime()
        if (armed && now >= robotArmedUntil) {
            stopAllAudio()
            return
        }
        initiative.activity(now)
        val s = _uiState.value.settings
        // A leading Alexa wake word belongs to that device, not our conversation.
        if (armed && _uiState.value.robotCompanion && RobotCommands.isRivalAddress(transcript)) {
            robotFollowUpUntil = 0L
            val canReact = echoGuard.allowRivalReaction(now)
            val quipEntry = if (canReact) reflexSelector.pickRivalQuip(s.familyFriendly) else null
            val remark = if (canReact) {
                initiative.rivalry(
                    transcript,
                    now,
                    localHour(),
                    s.quietHoursEnabled,
                    s.quietHoursStart,
                    s.quietHoursEnd,
                    familyFriendly = s.familyFriendly,
                )?.let { quipEntry?.text ?: it }
            } else {
                null
            }
            if (remark != null && s.speakReplies) {
                speakReflexOrLine(quipEntry, remark, unsolicited = true)
            } else {
                animationController.phase = ConversationPhase.IDLE
                _uiState.update { it.copy(phase = ConversationPhase.IDLE, robotWaitingForWake = true, robotExpression = RobotExpression.EYE_ROLL) }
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
            val wake = reflexSelector.select(com.talkingtess.avatar.robot.ReflexCategory.WAKE_ACK, s)
            speakReflexOrLine(wake, wake.text, unsolicited = false)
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
        _uiState.update {
            it.copy(
                robotLookRequest = id,
                robotAmbientLook = ambient,
                phase = ConversationPhase.THINKING,
                statusText = "Camera on · looking",
                emotion = Emotion.CURIOUS,
                robotExpression = RobotExpression.THINKING,
                errorBanner = null,
                micLevel = 0f,
            )
        }
    }

    fun completeRobotLook(id: Long, message: String) {
        if (!robotMode || _uiState.value.robotLookRequest != id || id == 0L) return
        if (_uiState.value.robotAmbientLook) return
        _uiState.update { it.copy(robotLookRequest = 0L, robotAmbientLook = false) }
        speakRobotLine(message, Emotion.CURIOUS, expression = RobotExpression.SURPRISE)
    }

    fun completeRobotPresence(id: Long, labels: List<String>?) {
        val state = _uiState.value
        val s = state.settings
        if (!robotMode || id == 0L || id != state.robotLookRequest || !state.robotAmbientLook) return
        animationController.phase = ConversationPhase.IDLE
        _uiState.update {
            it.copy(
                robotLookRequest = 0L,
                robotAmbientLook = false,
                phase = ConversationPhase.IDLE,
                statusText = "Live · Ready",
                robotPresence = labels != null && it.robotPresence,
                errorBanner = if (labels == null) "Presence checks paused · check camera permission" else it.errorBanner,
            )
        }
        val remark = if (labels != null && state.robotArmed && state.robotCompanion && state.robotPresence)
            initiative.presence(labels, SystemClock.elapsedRealtime(), localHour(), s.quietHoursEnabled, s.quietHoursStart, s.quietHoursEnd) else null
        if (remark != null) speakRobotLine(remark, Emotion.SURPRISED, unsolicited = true, expression = RobotExpression.SURPRISE)
        else scheduleRobotListen()
    }

    private fun speakReflexOrLine(entry: ReflexEntry?, text: String, unsolicited: Boolean) {
        val turnId = latencyTracker.beginTurn(ResponseTier.REFLEX, sourceLabel = "Reflex Cache")
        val s = _uiState.value.settings
        val expr = entry?.expression ?: RobotExpression.AMUSEMENT
        val emo = entry?.emotion ?: Emotion.PLAYFUL
        robotRetryJob?.cancel()
        robotRetryJob = null
        speechController.stopListening()
        robotUnsolicitedSpeech = unsolicited
        animationController.setEmotionState(emo, 1f)
        animationController.phase = if (s.speakReplies) ConversationPhase.SPEAKING else ConversationPhase.IDLE
        latencyTracker.markFacialReaction(turnId)
        lastSpokenText = text
        _uiState.update {
            it.copy(
                emotion = emo,
                robotExpression = expr,
                phase = if (s.speakReplies) ConversationPhase.THINKING else ConversationPhase.IDLE,
                robotWaitingForWake = false,
                captionSpeaker = "Tess",
                captionText = text,
                statusText = if (s.speakReplies) "Speaking…" else "Live · Ready",
            )
        }
        if (!s.speakReplies) {
            robotFollowUpUntil = if (unsolicited) 0L else SystemClock.elapsedRealtime() + 45_000L
            robotUnsolicitedSpeech = false
            scheduleRobotListen()
            return
        }
        val cached = entry?.let {
            reflexAudioCache.load(s.selectedVoicePackId, s.selectedVoiceId, s.speechSpeed, it)
        }
        if (cached != null) {
            latencyTracker.updateTurnRouting(turnId, ResponseTier.REFLEX, "Reflex Cache", cacheHit = true)
            speechController.playSynthesizedDirect(cached, turnId)
        } else {
            latencyTracker.updateTurnRouting(turnId, ResponseTier.REFLEX, "Reflex Live TTS", cacheHit = false)
            speechController.speak(text)
        }
    }

    private fun speakRobotLine(
        text: String,
        emotion: Emotion,
        unsolicited: Boolean = false,
        expression: RobotExpression = RobotExpression.SPEAKING,
    ) {
        robotRetryJob?.cancel()
        robotRetryJob = null
        speechController.stopListening()
        robotUnsolicitedSpeech = unsolicited
        lastSpokenText = text
        val audible = _uiState.value.settings.speakReplies
        val phase = if (audible) ConversationPhase.THINKING else ConversationPhase.IDLE
        animationController.setEmotionState(emotion, 1f)
        animationController.phase = phase
        _uiState.update {
            it.copy(
                emotion = emotion,
                robotExpression = expression,
                phase = phase,
                robotWaitingForWake = false,
                captionSpeaker = "Tess",
                captionText = text,
                statusText = if (audible) "Preparing voice…" else "Live · Ready",
            )
        }
        if (audible) {
            echoGuard.recordTessSpeech(text, SystemClock.elapsedRealtime())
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
                robotExpression = RobotExpression.LISTENING,
                statusText = "Listening…",
                robotWaitingForWake = robotMode && it.robotArmed && SystemClock.elapsedRealtime() >= robotFollowUpUntil,
                errorBanner = null,
            )
        }
        speechController.startListening(localOnly = robotMode && _uiState.value.robotArmed)
    }

    fun stopAllAudio() {
        newsPaused = true
        newsJob?.cancel()
        newsJob = null
        pendingNews = null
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
                robotExpression = if (robotMode) idleRobotExpr() else RobotExpression.NEUTRAL,
            )
        }
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
        if (robotMode && NewsRadar.isNewsRequest(text)) {
            checkNewsNow()
            return
        }
        robotUnsolicitedSpeech = false
        initiative.activity(SystemClock.elapsedRealtime())
        localLlmService.cancelGeneration()
        kokoroTtsService.cancelSynthesis()
        activeReplyJob?.cancel()
        speechController.stopListening()
        speechController.stopSpeaking()

        val currentSettings = _uiState.value.settings
        val weatherQuery = InternetLookupService.parseWeatherQuery(
            text,
            defaultCity = currentSettings.defaultWeatherCity.ifBlank {
                MemoryRecall.extractSavedCity(memoryStore.listNotes()).orEmpty()
            },
        )
        if (weatherQuery != null) {
            handleInternetLookup(userText = text, lookupQuery = text, weatherCity = weatherQuery.city, isWeather = true)
            return
        }
        val searchQuery = InternetLookupService.parseWebSearchQuery(text)
        if (searchQuery != null) {
            handleInternetLookup(userText = text, lookupQuery = searchQuery, weatherCity = null, isWeather = false)
            return
        }

        val decision = tierCoordinator.route(text, currentSettings)
        val turnId = latencyTracker.beginTurn(decision.tier)

        // Immediate facial reaction independent of LLM completion!
        animationController.phase = ConversationPhase.THINKING
        val initialEmotion = decision.reflexEntry?.emotion ?: when (decision.immediateExpression) {
            RobotExpression.AMUSEMENT -> Emotion.HAPPY
            RobotExpression.SURPRISE -> Emotion.SURPRISED
            RobotExpression.CONFUSION -> Emotion.CURIOUS
            RobotExpression.SKEPTICISM, RobotExpression.EYE_ROLL, RobotExpression.BOREDOM -> Emotion.PLAYFUL
            else -> Emotion.THOUGHTFUL
        }
        animationController.setEmotionState(initialEmotion, 0.95f)
        if (robotMode) {
            _uiState.update { it.copy(robotExpression = decision.immediateExpression) }
        }
        latencyTracker.markFacialReaction(turnId)

        // Tier 1: Reflex fast path (cached PCM -> 200-500 ms target E2E)
        val reflex = decision.reflexEntry
        if (decision.tier == ResponseTier.REFLEX && reflex != null) {
            memoryStore.appendTurn(text, reflex.text)
            lastSpokenText = reflex.text
            val cached = reflexAudioCache.load(
                currentSettings.selectedVoicePackId,
                currentSettings.selectedVoiceId,
                currentSettings.speechSpeed,
                reflex,
            )
            _uiState.update {
                it.copy(
                    phase = if (currentSettings.speakReplies) ConversationPhase.THINKING else ConversationPhase.IDLE,
                    emotion = reflex.emotion,
                    robotExpression = reflex.expression,
                    captionSpeaker = "Tess",
                    captionText = reflex.text,
                    sourceLabel = if (cached != null) "Reflex Cache" else "Reflex",
                    history = memoryStore.recentHistory(30),
                    errorBanner = null,
                )
            }
            if (!currentSettings.speakReplies) {
                if (robotMode && _uiState.value.robotArmed) {
                    robotFollowUpUntil = SystemClock.elapsedRealtime() + 45_000L
                    scheduleRobotListen()
                }
                return
            }
            if (cached != null) {
                latencyTracker.updateTurnRouting(turnId, ResponseTier.REFLEX, "Reflex Cache", cacheHit = true)
                speechController.playSynthesizedDirect(cached, turnId)
            } else {
                latencyTracker.updateTurnRouting(turnId, ResponseTier.REFLEX, "Reflex Live TTS", cacheHit = false)
                speechController.speak(reflex.text)
            }
            return
        }

        _uiState.update {
            it.copy(
                phase = ConversationPhase.THINKING,
                emotion = initialEmotion,
                robotExpression = decision.immediateExpression,
                statusText = if (decision.tier == ResponseTier.DEEP_THINKING) "Thinking deeply…" else "Thinking…",
                captionSpeaker = "You",
                captionText = text,
                errorBanner = null,
            )
        }

        val useStreamingSpeech = currentSettings.speakReplies &&
            !(currentSettings.preferBackendVoice &&
                (currentSettings.backendMode == BackendMode.TALKINGTESS_GATEWAY ||
                    (currentSettings.backendMode == BackendMode.AUTO_SMART && !localLlmService.isModelReady(currentSettings.selectedModelId))))

        if (useStreamingSpeech) {
            speechController.beginStreamSpeech(turnId)
            // Tier 3: Optional cached verbal acknowledgment while deep reasoning runs
            decision.thinkingFiller?.let { filler ->
                val cachedFiller = reflexAudioCache.load(
                    currentSettings.selectedVoicePackId,
                    currentSettings.selectedVoiceId,
                    currentSettings.speechSpeed,
                    filler,
                )
                if (cachedFiller != null) {
                    speechController.enqueuePreSynthesizedSpeech(cachedFiller, turnId)
                }
            }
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
                    maxTokensOverride = decision.maxTokens,
                    historyLimitOverride = decision.historyLimit,
                    eagerFirstClause = decision.eagerFirstClause,
                    turnId = turnId,
                )
            }.onSuccess { reply ->
                lastSpokenText = reply.text
                if (reply.shouldLaugh) {
                    animationController.triggerLaugh(2.2f)
                } else {
                    animationController.setEmotionState(reply.emotion, 1.0f)
                }
                val finalRobotExpr = when (reply.emotion) {
                    Emotion.LAUGHING -> RobotExpression.AMUSEMENT
                    Emotion.HAPPY -> RobotExpression.HAPPINESS
                    Emotion.SURPRISED -> RobotExpression.EXCITEMENT
                    Emotion.PLAYFUL -> RobotExpression.SARCASM
                    Emotion.EMPATHETIC -> RobotExpression.CONCERN
                    Emotion.CURIOUS -> RobotExpression.CONFUSION
                    Emotion.THOUGHTFUL -> RobotExpression.THINKING
                    else -> RobotExpression.SPEAKING
                }
                val replyGesture = when (finalRobotExpr) {
                    RobotExpression.HAPPINESS, RobotExpression.AMUSEMENT -> HeadGesture.NOD
                    RobotExpression.SARCASM, RobotExpression.ANNOYANCE -> HeadGesture.SHAKE
                    RobotExpression.CONFUSION, RobotExpression.CONCERN -> HeadGesture.CURIOUS_TILT
                    RobotExpression.EXCITEMENT -> HeadGesture.GREETING_PERK
                    else -> HeadGesture.NONE
                }
                if (replyGesture != HeadGesture.NONE) {
                    headMotionController.triggerGesture(replyGesture)
                }
                _uiState.update {
                    it.copy(
                        emotion = reply.emotion,
                        robotExpression = if (robotMode) finalRobotExpr else it.robotExpression,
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
                        robotExpression = if (robotMode) RobotExpression.SKEPTICISM else it.robotExpression,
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
        lastSpokenText = sample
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
        val oldNews = _uiState.value.settings.proactiveNewsEnabled
        val oldBanter = _uiState.value.settings.deskBanterEnabled
        val oldAutonomy = _uiState.value.settings.autonomyEnabled
        brain.clearReachabilityCache()
        memoryStore.saveSettings(updated)
        animationController.reducedMotion = updated.reducedMotion
        headActuator.enabled = updated.esp32HeadEnabled
        syncHeadControllerFromSettings(updated)
        localLlmService.syncCatalogStatus(updated.selectedModelId)
        kokoroTtsService.syncCatalogStatus(updated.selectedVoicePackId, updated.selectedVoiceId)
        reflexAudioCache.refreshProgress(
            updated.selectedVoicePackId,
            updated.selectedVoiceId,
            updated.speechSpeed,
        )
        _uiState.update {
            it.copy(
                settings = updated,
                sourceLabel = resolveSourceLabel(updated),
                newsStatus = if (!updated.proactiveNewsEnabled) "News radar off" else if (!oldNews) "News radar enabled" else it.newsStatus,
                autonomyStatus = if (updated.autonomyEnabled) "Autonomy on (${updated.autonomyCooldownMinutes}m cooldown)" else "Autonomy off",
                esp32Status = headMotionController.statusText,
                esp32Connected = headMotionController.connectionState == ActuatorConnectionState.CONNECTED,
                esp32LiveArmed = headMotionController.isLiveMovementPermitted,
                esp32EstopLatched = headMotionController.estopLatched,
            )
        }
        if (!updated.proactiveNewsEnabled) pendingNews = null
        if (!updated.proactiveNewsEnabled && !updated.deskBanterEnabled && !updated.autonomyEnabled) {
            newsJob?.cancel()
            newsJob = null
        } else if ((!oldNews && updated.proactiveNewsEnabled) ||
            (!oldBanter && updated.deskBanterEnabled) ||
            (!oldAutonomy && updated.autonomyEnabled)
        ) {
            newsPaused = false
            nextNewsCheck = 0L
            startNewsLoop()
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
        reflexAudioCache.pauseWarmup()
        headMotionController.disconnect()
        bleActuator.release()
        headActuator.disconnect()
        speechController.release()
        localLlmService.release()
        kokoroTtsService.release()
    }
}
