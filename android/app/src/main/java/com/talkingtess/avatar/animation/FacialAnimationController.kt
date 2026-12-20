package com.talkingtess.avatar.animation

import com.talkingtess.avatar.lipsync.LipSyncEngine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Full procedural + FACS-driven realistic human facial & upper-body animation controller.
 *
 * Drives:
 *  - Independent eyes (conversational eye contact, convergence, micro-saccades, thinking gaze breaks)
 *  - Independent eyelids (probabilistic single & double blinks, micro-asymmetry, gaze-coupled lid follow)
 *  - Independent eyebrows (emotional, curious asymmetry, speech emphasis, listening acknowledgment)
 *  - Independent cheeks, lips, nose, and jaw (Duchenne smiles, rhythmic laughing, lip-sync co-articulation)
 *  - Natural breathing, subtle head/neck posture drift, conversational emphasis, and listening micro-nods
 */
class FacialAnimationController(
    private val lipSync: LipSyncEngine,
    private val random: Random = Random(20261219),
) {
    var emotion: Emotion = Emotion.WARM
    var phase: ConversationPhase = ConversationPhase.IDLE
    var reducedMotion: Boolean = false

    private var elapsedSec: Float = 0f
    private var emotionIntensity: Float = 1.0f

    // 53 critically-damped blendshape springs
    private val morphSprings = Array(BlendshapeIndex.COUNT) { idx ->
        val freq = when (idx) {
            BlendshapeIndex.EYE_BLINK_L, BlendshapeIndex.EYE_BLINK_R -> 42f
            BlendshapeIndex.JAW_OPEN, BlendshapeIndex.MOUTH_CLOSE,
            BlendshapeIndex.MOUTH_FUNNEL, BlendshapeIndex.MOUTH_PUCKER -> 24f
            else -> 10f
        }
        SpringChannel(0f, freq)
    }

    // Skeletal posture springs
    private val headPitchSpring = SpringChannel(0f, 6.2f)
    private val headYawSpring = SpringChannel(0f, 5.8f)
    private val headRollSpring = SpringChannel(0f, 5.2f)
    private val eyePitchSpring = SpringChannel(0f, 28f)
    private val eyeYawSpring = SpringChannel(0f, 26f)

    // Blink scheduler state
    private var nextBlinkSec: Float = 2.6f
    private var blinkStartSec: Float = -10f
    private var doubleBlinkPending: Boolean = false
    private var blinkDurationSec: Float = 0.21f

    // Eye saccade / gaze state
    private var nextGazeShiftSec: Float = 1.8f
    private var targetGazeYaw: Float = 0f
    private var targetGazePitch: Float = 0f

    // Listening reactivity state
    private var micRmsSmoothed: Float = 0f
    private var lastNodTimeSec: Float = -10f
    private var nodPhaseSec: Float = -1f
    private var wasUserSpeaking: Boolean = false
    private var userSpeechBurstSec: Float = 0f

    // Laughing burst timer
    private var laughStartSec: Float = -10f
    private var laughDurationSec: Float = 0f

    // Reusable target buffer (zero GC pressure at 60 FPS)
    private val targetMorphs = FloatArray(BlendshapeIndex.COUNT)
    private val outMorphs = FloatArray(BlendshapeIndex.COUNT)

    fun setEmotionState(newEmotion: Emotion, intensity: Float = 1.0f) {
        emotion = newEmotion
        emotionIntensity = intensity.coerceIn(0f, 1.25f)
        if (newEmotion == Emotion.LAUGHING) {
            laughStartSec = elapsedSec
            laughDurationSec = 2.4f
        }
    }

    fun triggerLaugh(durationSec: Float = 2.2f) {
        emotion = Emotion.LAUGHING
        emotionIntensity = 1.0f
        laughStartSec = elapsedSec
        laughDurationSec = durationSec.coerceIn(0.8f, 4.0f)
    }

    fun triggerBlink() {
        blinkStartSec = elapsedSec
        blinkDurationSec = 0.19f + random.nextFloat() * 0.04f
    }

    fun triggerNod() {
        nodPhaseSec = 0f
        lastNodTimeSec = elapsedSec
    }

    /**
     * Advances the animation simulation by [dtSec] and returns the complete [AvatarPose]
     * for the current frame.
     *
     * @param dtSec Frame delta time in seconds
     * @param speechPlaybackSec Current audio playback timestamp when [phase] == [ConversationPhase.SPEAKING]
     * @param userMicLevel Normalized live microphone level (0..1) when [phase] == [ConversationPhase.LISTENING]
     */
    fun update(
        dtSec: Float,
        speechPlaybackSec: Float = 0f,
        userMicLevel: Float = 0f,
    ): AvatarPose {
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        elapsedSec += dt
        targetMorphs.fill(0f)

        val motionScale = if (reducedMotion) 0.25f else 1.0f

        // ------------------------------------------------------------------
        // 1. EMOTIONAL BASELINE (FACS-accurate organic presets)
        // ------------------------------------------------------------------
        applyEmotionBaseline(targetMorphs, emotion, emotionIntensity)

        // Active laughing diaphragm & Duchenne burst modulation
        var laughBounce = 0f
        if (emotion == Emotion.LAUGHING) {
            val lt = elapsedSec - laughStartSec
            if (lt in 0f..laughDurationSec) {
                val env = sin((lt / laughDurationSec) * PI.toFloat()).coerceAtLeast(0f)
                val pulse = (0.5f + 0.5f * sin(lt * 2f * PI.toFloat() * 4.1f)) * env
                laughBounce = pulse
                targetMorphs[BlendshapeIndex.JAW_OPEN] = max(targetMorphs[BlendshapeIndex.JAW_OPEN], 0.12f + 0.18f * pulse)
                targetMorphs[BlendshapeIndex.MOUTH_SMILE_L] = max(targetMorphs[BlendshapeIndex.MOUTH_SMILE_L], 0.62f + 0.10f * env)
                targetMorphs[BlendshapeIndex.MOUTH_SMILE_R] = max(targetMorphs[BlendshapeIndex.MOUTH_SMILE_R], 0.64f + 0.10f * env)
                targetMorphs[BlendshapeIndex.CHEEK_SQUINT_L] = max(targetMorphs[BlendshapeIndex.CHEEK_SQUINT_L], 0.46f + 0.14f * pulse)
                targetMorphs[BlendshapeIndex.CHEEK_SQUINT_R] = max(targetMorphs[BlendshapeIndex.CHEEK_SQUINT_R], 0.46f + 0.14f * pulse)
                targetMorphs[BlendshapeIndex.EYE_SQUINT_L] = max(targetMorphs[BlendshapeIndex.EYE_SQUINT_L], 0.34f + 0.12f * pulse)
                targetMorphs[BlendshapeIndex.EYE_SQUINT_R] = max(targetMorphs[BlendshapeIndex.EYE_SQUINT_R], 0.34f + 0.12f * pulse)
                targetMorphs[BlendshapeIndex.BROW_INNER_UP_L] = max(targetMorphs[BlendshapeIndex.BROW_INNER_UP_L], 0.14f * env)
                targetMorphs[BlendshapeIndex.BROW_INNER_UP_R] = max(targetMorphs[BlendshapeIndex.BROW_INNER_UP_R], 0.14f * env)
            } else if (lt > laughDurationSec) {
                emotion = Emotion.HAPPY
            }
        }

        // ------------------------------------------------------------------
        // 2. CONVERSATIONAL PHASE & LISTENING BEHAVIOR
        // ------------------------------------------------------------------
        micRmsSmoothed += (userMicLevel.coerceIn(0f, 1f) - micRmsSmoothed) * (1f - exp(-10f * dt))
        val userTalking = phase == ConversationPhase.LISTENING && micRmsSmoothed > 0.12f

        var phaseHeadPitch = 0f
        var phaseHeadYaw = 0f
        var phaseHeadRoll = 0f

        when (phase) {
            ConversationPhase.IDLE -> {
                // Relaxed warm living presence with soft resting eyelids (eliminates wide-eyed stare)
                targetMorphs[BlendshapeIndex.MOUTH_SMILE_L] = max(targetMorphs[BlendshapeIndex.MOUTH_SMILE_L], 0.14f)
                targetMorphs[BlendshapeIndex.MOUTH_SMILE_R] = max(targetMorphs[BlendshapeIndex.MOUTH_SMILE_R], 0.15f)
                targetMorphs[BlendshapeIndex.EYE_SQUINT_L] = max(targetMorphs[BlendshapeIndex.EYE_SQUINT_L], 0.07f)
                targetMorphs[BlendshapeIndex.EYE_SQUINT_R] = max(targetMorphs[BlendshapeIndex.EYE_SQUINT_R], 0.07f)
            }
            ConversationPhase.LISTENING -> {
                // Attentive head tilt + engaged brow & warm listening expression
                phaseHeadRoll = 0.055f * sin(elapsedSec * 0.45f) + 0.04f
                phaseHeadPitch = -0.025f // subtle attentive lean-in
                targetMorphs[BlendshapeIndex.MOUTH_SMILE_L] = max(targetMorphs[BlendshapeIndex.MOUTH_SMILE_L], 0.22f + 0.10f * micRmsSmoothed)
                targetMorphs[BlendshapeIndex.MOUTH_SMILE_R] = max(targetMorphs[BlendshapeIndex.MOUTH_SMILE_R], 0.23f + 0.10f * micRmsSmoothed)
                targetMorphs[BlendshapeIndex.BROW_INNER_UP_L] = max(targetMorphs[BlendshapeIndex.BROW_INNER_UP_L], 0.12f + 0.14f * micRmsSmoothed)
                targetMorphs[BlendshapeIndex.BROW_INNER_UP_R] = max(targetMorphs[BlendshapeIndex.BROW_INNER_UP_R], 0.12f + 0.14f * micRmsSmoothed)
                targetMorphs[BlendshapeIndex.BROW_OUTER_UP_L] = max(targetMorphs[BlendshapeIndex.BROW_OUTER_UP_L], 0.08f + 0.12f * micRmsSmoothed)
                targetMorphs[BlendshapeIndex.BROW_OUTER_UP_R] = max(targetMorphs[BlendshapeIndex.BROW_OUTER_UP_R], 0.08f + 0.12f * micRmsSmoothed)
                targetMorphs[BlendshapeIndex.EYE_SQUINT_L] = max(targetMorphs[BlendshapeIndex.EYE_SQUINT_L], 0.08f)
                targetMorphs[BlendshapeIndex.EYE_SQUINT_R] = max(targetMorphs[BlendshapeIndex.EYE_SQUINT_R], 0.08f)

                // Track user speech bursts -> trigger natural responsive acknowledgment micro-nod!
                if (userTalking) {
                    userSpeechBurstSec += dt
                    if (userSpeechBurstSec > 1.25f && (elapsedSec - lastNodTimeSec) > 2.8f) {
                        triggerNod()
                        userSpeechBurstSec = 0f
                    }
                } else {
                    if (wasUserSpeaking && userSpeechBurstSec > 0.35f && (elapsedSec - lastNodTimeSec) > 1.8f) {
                        triggerNod()
                    }
                    userSpeechBurstSec = max(0f, userSpeechBurstSec - dt * 1.5f)
                }
                wasUserSpeaking = userTalking
            }
            ConversationPhase.THINKING -> {
                // Contemplative slight upward-sideways tilt + subtle lip press & brow focus
                phaseHeadPitch = 0.045f
                phaseHeadYaw = 0.085f
                phaseHeadRoll = -0.06f
                targetMorphs[BlendshapeIndex.MOUTH_PRESS_L] = max(targetMorphs[BlendshapeIndex.MOUTH_PRESS_L], 0.16f)
                targetMorphs[BlendshapeIndex.MOUTH_PRESS_R] = max(targetMorphs[BlendshapeIndex.MOUTH_PRESS_R], 0.16f)
                targetMorphs[BlendshapeIndex.MOUTH_PUCKER] = max(targetMorphs[BlendshapeIndex.MOUTH_PUCKER], 0.10f)
                targetMorphs[BlendshapeIndex.BROW_INNER_UP_L] = max(targetMorphs[BlendshapeIndex.BROW_INNER_UP_L], 0.18f)
                targetMorphs[BlendshapeIndex.BROW_DOWN_R] = max(targetMorphs[BlendshapeIndex.BROW_DOWN_R], 0.12f)
            }
            ConversationPhase.SPEAKING -> {
                // Conversational lively engagement handled together with lipSync below
            }
        }

        // ------------------------------------------------------------------
        // 3. SPEECH LIP SYNCHRONIZATION & CONVERSATIONAL EMPHASIS
        // ------------------------------------------------------------------
        val (lipWeights, speechStress) = lipSync.sample(speechPlaybackSec, dt)
        if (phase == ConversationPhase.SPEAKING || lipSync.isActive()) {
            // Non-destructive blending: jaw/mouth articulators combine smoothly with emotional smile corners
            for (idx in lipWeights.indices) {
                val lw = lipWeights[idx]
                if (lw > 0.001f) {
                    targetMorphs[idx] = when (idx) {
                        BlendshapeIndex.MOUTH_SMILE_L, BlendshapeIndex.MOUTH_SMILE_R ->
                            (targetMorphs[idx] * 0.65f + lw * 0.55f).coerceIn(0f, 0.90f)
                        BlendshapeIndex.JAW_OPEN ->
                            max(targetMorphs[idx], lw)
                        else ->
                            (targetMorphs[idx] * 0.35f + lw).coerceIn(0f, 0.92f)
                    }
                }
            }
            // Subtle eyebrow lift & conversational head emphasis on stressed syllables!
            val browEmp = speechStress * 0.24f * motionScale
            targetMorphs[BlendshapeIndex.BROW_INNER_UP_L] = max(targetMorphs[BlendshapeIndex.BROW_INNER_UP_L], browEmp)
            targetMorphs[BlendshapeIndex.BROW_INNER_UP_R] = max(targetMorphs[BlendshapeIndex.BROW_INNER_UP_R], browEmp)
            targetMorphs[BlendshapeIndex.BROW_OUTER_UP_L] = max(targetMorphs[BlendshapeIndex.BROW_OUTER_UP_L], browEmp * 0.85f)
            targetMorphs[BlendshapeIndex.BROW_OUTER_UP_R] = max(targetMorphs[BlendshapeIndex.BROW_OUTER_UP_R], browEmp * 0.85f)
            phaseHeadPitch -= speechStress * 0.032f * motionScale
            phaseHeadYaw += sin(elapsedSec * 1.45f) * 0.038f * (0.4f + speechStress) * motionScale
            phaseHeadRoll += cos(elapsedSec * 1.05f) * 0.028f * (0.4f + speechStress) * motionScale
        }

        // ------------------------------------------------------------------
        // 4. NATURAL PROBABILISTIC BLINKING (SINGLE + OCCASIONAL DOUBLE BLINK)
        // ------------------------------------------------------------------
        if (elapsedSec >= nextBlinkSec) {
            triggerBlink()
            if (doubleBlinkPending) {
                doubleBlinkPending = false
                nextBlinkSec = elapsedSec + 2.6f + random.nextFloat() * 3.4f
            } else if (random.nextFloat() < 0.16f) {
                doubleBlinkPending = true
                nextBlinkSec = elapsedSec + 0.28f + random.nextFloat() * 0.08f
            } else {
                val baseInterval = if (phase == ConversationPhase.LISTENING) 3.1f else 2.5f
                nextBlinkSec = elapsedSec + baseInterval + random.nextFloat() * 3.3f
            }
        }
        val blinkAge = elapsedSec - blinkStartSec
        if (blinkAge in 0f..blinkDurationSec) {
            val closePhase = blinkDurationSec * 0.34f
            val holdPhase = blinkDurationSec * 0.46f
            val blinkL = computeBlinkCurve(blinkAge, closePhase, holdPhase, blinkDurationSec)
            // Subtle 7ms biological left/right eyelid asymmetry
            val blinkR = computeBlinkCurve(max(0f, blinkAge - 0.007f), closePhase, holdPhase, blinkDurationSec)
            targetMorphs[BlendshapeIndex.EYE_BLINK_L] = max(targetMorphs[BlendshapeIndex.EYE_BLINK_L], blinkL)
            targetMorphs[BlendshapeIndex.EYE_BLINK_R] = max(targetMorphs[BlendshapeIndex.EYE_BLINK_R], blinkR)
            // Delicate cheek micro-lift on full blink closure
            targetMorphs[BlendshapeIndex.CHEEK_SQUINT_L] = max(targetMorphs[BlendshapeIndex.CHEEK_SQUINT_L], blinkL * 0.08f)
            targetMorphs[BlendshapeIndex.CHEEK_SQUINT_R] = max(targetMorphs[BlendshapeIndex.CHEEK_SQUINT_R], blinkR * 0.08f)
        }

        // ------------------------------------------------------------------
        // 5. NATURAL EYE CONTACT, SACCADES & EYELID FOLLOW
        // ------------------------------------------------------------------
        if (elapsedSec >= nextGazeShiftSec) {
            when (phase) {
                ConversationPhase.THINKING -> {
                    // Authentic human gaze break up-right or up-left while recalling/thinking
                    targetGazeYaw = (if (random.nextBoolean()) 0.16f else -0.14f) * motionScale
                    targetGazePitch = (0.10f + random.nextFloat() * 0.05f) * motionScale
                    nextGazeShiftSec = elapsedSec + 1.2f + random.nextFloat() * 1.4f
                }
                ConversationPhase.LISTENING -> {
                    // Warm steady eye contact (mostly directly at camera lens, subtle micro-shifts between user's eyes)
                    targetGazeYaw = (random.nextFloat() - 0.5f) * 0.055f * motionScale
                    targetGazePitch = (random.nextFloat() - 0.5f) * 0.035f * motionScale
                    nextGazeShiftSec = elapsedSec + 1.6f + random.nextFloat() * 2.2f
                }
                ConversationPhase.SPEAKING -> {
                    // 72% direct eye contact, 28% natural conversational glance away
                    if (random.nextFloat() < 0.72f) {
                        targetGazeYaw = (random.nextFloat() - 0.5f) * 0.05f * motionScale
                        targetGazePitch = (random.nextFloat() - 0.5f) * 0.03f * motionScale
                        nextGazeShiftSec = elapsedSec + 1.5f + random.nextFloat() * 1.8f
                    } else {
                        targetGazeYaw = (if (random.nextBoolean()) 1f else -1f) * (0.10f + random.nextFloat() * 0.06f) * motionScale
                        targetGazePitch = (random.nextFloat() - 0.3f) * 0.06f * motionScale
                        nextGazeShiftSec = elapsedSec + 0.75f + random.nextFloat() * 0.75f
                    }
                }
                ConversationPhase.IDLE -> {
                    if (random.nextFloat() < 0.78f) {
                        targetGazeYaw = (random.nextFloat() - 0.5f) * 0.04f * motionScale
                        targetGazePitch = (random.nextFloat() - 0.5f) * 0.025f * motionScale
                    } else {
                        targetGazeYaw = (random.nextFloat() - 0.5f) * 0.16f * motionScale
                        targetGazePitch = (random.nextFloat() - 0.5f) * 0.08f * motionScale
                    }
                    nextGazeShiftSec = elapsedSec + 1.8f + random.nextFloat() * 2.6f
                }
            }
        }
        val gazeYaw = eyeYawSpring.step(targetGazeYaw, dt)
        val gazePitch = eyePitchSpring.step(targetGazePitch, dt)

        // Eyelid-gaze coupling (upper & lower lids track vertical eye movement naturally)
        if (gazePitch < -0.01f) {
            val dn = (-gazePitch * 2.4f).coerceIn(0f, 0.45f)
            targetMorphs[BlendshapeIndex.EYE_LOOK_DOWN_L] = max(targetMorphs[BlendshapeIndex.EYE_LOOK_DOWN_L], dn)
            targetMorphs[BlendshapeIndex.EYE_LOOK_DOWN_R] = max(targetMorphs[BlendshapeIndex.EYE_LOOK_DOWN_R], dn)
        } else if (gazePitch > 0.01f) {
            val up = (gazePitch * 1.9f).coerceIn(0f, 0.35f)
            targetMorphs[BlendshapeIndex.EYE_LOOK_UP_L] = max(targetMorphs[BlendshapeIndex.EYE_LOOK_UP_L], up)
            targetMorphs[BlendshapeIndex.EYE_LOOK_UP_R] = max(targetMorphs[BlendshapeIndex.EYE_LOOK_UP_R], up)
        }

        // ------------------------------------------------------------------
        // 6. NATURAL BREATHING, POSTURE DRIFT & RESPONSIVE NODDING
        // ------------------------------------------------------------------
        val breathRate = if (emotion == Emotion.LAUGHING) 0.48f else 0.23f
        val breathWave = (0.5f * sin(elapsedSec * 2f * PI.toFloat() * breathRate) +
            0.18f * sin(elapsedSec * 2f * PI.toFloat() * breathRate * 2f - 0.6f)) * motionScale

        var nodOffset = 0f
        if (nodPhaseSec >= 0f) {
            nodPhaseSec += dt
            val nodDur = 0.62f
            if (nodPhaseSec <= nodDur) {
                val u = nodPhaseSec / nodDur
                // Gentle single human acknowledgment nod (down then smooth settle)
                nodOffset = -0.075f * sin(u * PI.toFloat()) * (1f - 0.3f * u) * motionScale
            } else {
                nodPhaseSec = -1f
            }
        }

        // Organic non-repetitive multi-octave value noise for subtle living posture & shoulder motion
        val idleYaw = (0.030f * organicNoise(elapsedSec * 0.24f, 11) +
            0.014f * organicNoise(elapsedSec * 0.58f, 23)) * motionScale
        val idlePitch = (0.018f * organicNoise(elapsedSec * 0.21f, 37) +
            0.010f * breathWave) * motionScale
        val idleRoll = (0.024f * organicNoise(elapsedSec * 0.23f, 53) +
            0.010f * organicNoise(elapsedSec * 0.49f, 71)) * motionScale

        // Laugh tilts head slightly back & bounces shoulders
        val laughPitch = 0.042f * laughBounce * motionScale

        val totalHeadPitch = headPitchSpring.step(idlePitch + phaseHeadPitch + nodOffset + laughPitch, dt)
        val totalHeadYaw = headYawSpring.step(idleYaw + phaseHeadYaw, dt)
        val totalHeadRoll = headRollSpring.step(idleRoll + phaseHeadRoll, dt)

        // Distribute head rotation anatomically: 38% Neck, 62% Head
        val neckPitch = totalHeadPitch * 0.38f
        val neckYaw = totalHeadYaw * 0.38f
        val neckRoll = totalHeadRoll * 0.38f
        val headPitch = totalHeadPitch * 0.62f
        val headYaw = totalHeadYaw * 0.62f
        val headRoll = totalHeadRoll * 0.62f

        // Counter-rotate eyes against head turns so Tess maintains warm eye contact with the camera!
        // Camera sits at y=+0.028m, z=+0.94m; eye centers are y=+0.035m, z=+0.0845m, x=±0.0307m:
        //   neutral pitch = atan((0.028 - 0.035) / 0.8555) ≈ -0.008 rad (calibrated slightly warmer: -0.006f)
        //   convergence   = atan(0.0307 / 0.8555) ≈ 0.036 rad (relaxed warm gaze: 0.034f)
        val eyeContactCompYaw = -totalHeadYaw * 0.58f
        val eyeContactCompPitch = -totalHeadPitch * 0.48f
        val convergence = 0.034f

        val leftEyeYaw = (gazeYaw + eyeContactCompYaw - convergence).coerceIn(-0.26f, 0.26f)
        val rightEyeYaw = (gazeYaw + eyeContactCompYaw + convergence).coerceIn(-0.26f, 0.26f)
        val eyePitch = (gazePitch + eyeContactCompPitch - 0.006f).coerceIn(-0.18f, 0.18f)

        // Step all 53 critically-damped blendshape springs
        for (i in 0 until BlendshapeIndex.COUNT) {
            outMorphs[i] = morphSprings[i].step(targetMorphs[i].coerceIn(0f, 1f), dt).coerceIn(0f, 1f)
        }

        return AvatarPose(
            morphWeights = outMorphs.copyOf(),
            headPitch = headPitch,
            headYaw = headYaw,
            headRoll = headRoll,
            neckPitch = neckPitch,
            neckYaw = neckYaw,
            neckRoll = neckRoll,
            chestBreathY = (0.0032f * breathWave + 0.0030f * laughBounce) * motionScale,
            chestBreathScale = 1f + 0.007f * breathWave,
            chestSwayYaw = idleYaw * 0.24f,
            chestSwayRoll = idleRoll * 0.26f,
            leftEyePitch = eyePitch,
            leftEyeYaw = leftEyeYaw,
            rightEyePitch = eyePitch,
            rightEyeYaw = rightEyeYaw,
        )
    }

    /** Deterministic seeded 1D smoothstep value noise in [-1, 1] for non-repetitive organic motion. */
    private fun organicNoise(t: Float, seed: Int): Float {
        val i = kotlin.math.floor(t).toInt()
        val f = t - i
        val u = f * f * (3f - 2f * f)
        fun hash(n: Int): Float {
            var x = n * 374761393 + seed * 668265263
            x = (x xor (x ushr 13)) * 1274126177
            return ((x xor (x ushr 16)) and 0x7FFF).toFloat() / 16383.5f - 1f
        }
        val a = hash(i)
        val b = hash(i + 1)
        return a + (b - a) * u
    }

    private fun computeBlinkCurve(age: Float, closeEnd: Float, holdEnd: Float, total: Float): Float =
        when {
            age < 0f || age > total -> 0f
            age <= closeEnd -> {
                val u = age / closeEnd
                u * u * (3f - 2f * u)
            }
            age <= holdEnd -> 1f
            else -> {
                val u = ((age - holdEnd) / (total - holdEnd)).coerceIn(0f, 1f)
                1f - (u * u * (3f - 2f * u))
            }
        }

    private fun applyEmotionBaseline(out: FloatArray, emo: Emotion, k: Float) {
        fun set(idx: Int, v: Float) { out[idx] = max(out[idx], (v * k).coerceIn(0f, 1f)) }
        when (emo) {
            Emotion.NEUTRAL -> {
                set(BlendshapeIndex.MOUTH_SMILE_L, 0.10f)
                set(BlendshapeIndex.MOUTH_SMILE_R, 0.11f)
                set(BlendshapeIndex.EYE_SQUINT_L, 0.06f)
                set(BlendshapeIndex.EYE_SQUINT_R, 0.06f)
            }
            Emotion.WARM -> {
                set(BlendshapeIndex.MOUTH_SMILE_L, 0.24f)
                set(BlendshapeIndex.MOUTH_SMILE_R, 0.26f)
                set(BlendshapeIndex.CHEEK_SQUINT_L, 0.12f)
                set(BlendshapeIndex.CHEEK_SQUINT_R, 0.12f)
                set(BlendshapeIndex.EYE_SQUINT_L, 0.10f)
                set(BlendshapeIndex.EYE_SQUINT_R, 0.10f)
                set(BlendshapeIndex.MOUTH_DIMPLE_L, 0.08f)
                set(BlendshapeIndex.MOUTH_DIMPLE_R, 0.08f)
            }
            Emotion.HAPPY -> {
                set(BlendshapeIndex.MOUTH_SMILE_L, 0.52f)
                set(BlendshapeIndex.MOUTH_SMILE_R, 0.54f)
                set(BlendshapeIndex.CHEEK_SQUINT_L, 0.36f)
                set(BlendshapeIndex.CHEEK_SQUINT_R, 0.36f)
                set(BlendshapeIndex.EYE_SQUINT_L, 0.24f)
                set(BlendshapeIndex.EYE_SQUINT_R, 0.24f)
                set(BlendshapeIndex.BROW_OUTER_UP_L, 0.12f)
                set(BlendshapeIndex.BROW_OUTER_UP_R, 0.12f)
                set(BlendshapeIndex.JAW_OPEN, 0.08f)
            }
            Emotion.LAUGHING -> {
                set(BlendshapeIndex.MOUTH_SMILE_L, 0.68f)
                set(BlendshapeIndex.MOUTH_SMILE_R, 0.70f)
                set(BlendshapeIndex.CHEEK_SQUINT_L, 0.50f)
                set(BlendshapeIndex.CHEEK_SQUINT_R, 0.50f)
                set(BlendshapeIndex.EYE_SQUINT_L, 0.36f)
                set(BlendshapeIndex.EYE_SQUINT_R, 0.36f)
                set(BlendshapeIndex.MOUTH_UPPER_UP_L, 0.14f)
                set(BlendshapeIndex.MOUTH_UPPER_UP_R, 0.14f)
                set(BlendshapeIndex.JAW_OPEN, 0.18f)
            }
            Emotion.EMPATHETIC -> {
                set(BlendshapeIndex.BROW_INNER_UP_L, 0.30f)
                set(BlendshapeIndex.BROW_INNER_UP_R, 0.30f)
                set(BlendshapeIndex.MOUTH_SMILE_L, 0.16f)
                set(BlendshapeIndex.MOUTH_SMILE_R, 0.16f)
                set(BlendshapeIndex.EYE_SQUINT_L, 0.12f)
                set(BlendshapeIndex.EYE_SQUINT_R, 0.12f)
            }
            Emotion.CURIOUS -> {
                set(BlendshapeIndex.BROW_OUTER_UP_L, 0.32f)
                set(BlendshapeIndex.BROW_INNER_UP_L, 0.20f)
                set(BlendshapeIndex.BROW_DOWN_R, 0.08f)
                set(BlendshapeIndex.EYE_WIDE_L, 0.10f)
                set(BlendshapeIndex.EYE_WIDE_R, 0.07f)
                set(BlendshapeIndex.MOUTH_SMILE_L, 0.14f)
                set(BlendshapeIndex.MOUTH_SMILE_R, 0.18f)
            }
            Emotion.THOUGHTFUL -> {
                set(BlendshapeIndex.BROW_INNER_UP_L, 0.18f)
                set(BlendshapeIndex.BROW_DOWN_L, 0.12f)
                set(BlendshapeIndex.BROW_DOWN_R, 0.14f)
                set(BlendshapeIndex.MOUTH_PRESS_L, 0.16f)
                set(BlendshapeIndex.MOUTH_PRESS_R, 0.16f)
                set(BlendshapeIndex.MOUTH_PUCKER, 0.08f)
            }
            Emotion.SURPRISED -> {
                set(BlendshapeIndex.BROW_INNER_UP_L, 0.46f)
                set(BlendshapeIndex.BROW_INNER_UP_R, 0.46f)
                set(BlendshapeIndex.BROW_OUTER_UP_L, 0.42f)
                set(BlendshapeIndex.BROW_OUTER_UP_R, 0.42f)
                set(BlendshapeIndex.EYE_WIDE_L, 0.34f)
                set(BlendshapeIndex.EYE_WIDE_R, 0.34f)
                set(BlendshapeIndex.JAW_OPEN, 0.20f)
                set(BlendshapeIndex.MOUTH_FUNNEL, 0.18f)
            }
            Emotion.PLAYFUL -> {
                set(BlendshapeIndex.MOUTH_SMILE_L, 0.30f)
                set(BlendshapeIndex.MOUTH_SMILE_R, 0.46f) // Subtle playful asymmetric smirk!
                set(BlendshapeIndex.MOUTH_DIMPLE_R, 0.22f)
                set(BlendshapeIndex.BROW_OUTER_UP_R, 0.22f)
                set(BlendshapeIndex.CHEEK_SQUINT_R, 0.22f)
                set(BlendshapeIndex.EYE_SQUINT_L, 0.14f)
                set(BlendshapeIndex.EYE_SQUINT_R, 0.20f)
            }
        }
    }
}
