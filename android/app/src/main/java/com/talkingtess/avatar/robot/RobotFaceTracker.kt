package com.talkingtess.avatar.robot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.media.FaceDetector
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class TrackedFaceState(
    val detected: Boolean = false,
    val normX: Float = 0f, // -1 (left) .. +1 (right)
    val normY: Float = 0f, // -1 (top) .. +1 (bottom)
    val confidence: Float = 0f,
    val updatedAtMs: Long = 0L,
)

/**
 * Pure JVM-testable coordinate smoothing & deadband math for on-device face tracking.
 */
object FaceTrackMath {
    fun normalizeAndMirror(
        pixelX: Float,
        pixelY: Float,
        width: Int,
        height: Int,
        mirrorHorizontal: Boolean,
    ): Pair<Float, Float> {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        var nx = ((pixelX / w) * 2f - 1f).coerceIn(-1f, 1f)
        val ny = ((pixelY / h) * 2f - 1f).coerceIn(-1f, 1f)
        if (mirrorHorizontal) nx = -nx
        return nx to ny
    }

    fun smooth(
        previous: TrackedFaceState,
        rawX: Float,
        rawY: Float,
        confidence: Float,
        nowMs: Long,
        alpha: Float = 0.35f,
        deadband: Float = 0.04f,
    ): TrackedFaceState {
        if (!previous.detected) {
            return TrackedFaceState(
                detected = true,
                normX = rawX.coerceIn(-1f, 1f),
                normY = rawY.coerceIn(-1f, 1f),
                confidence = confidence,
                updatedAtMs = nowMs,
            )
        }
        val dx = rawX - previous.normX
        val dy = rawY - previous.normY
        val sx = if (kotlin.math.abs(dx) < deadband) previous.normX else previous.normX + dx * alpha
        val sy = if (kotlin.math.abs(dy) < deadband) previous.normY else previous.normY + dy * alpha
        return TrackedFaceState(
            detected = true,
            normX = sx.coerceIn(-1f, 1f),
            normY = sy.coerceIn(-1f, 1f),
            confidence = confidence,
            updatedAtMs = nowMs,
        )
    }
}

/**
 * Opt-in, strictly on-device face tracker powered by CameraX ImageAnalysis + Android's built-in
 * offline `android.media.FaceDetector`.
 *
 * Privacy guarantees:
 *  - Disabled by default; only binds when explicitly enabled by the user with CAMERA permission.
 *  - Never saves images to disk, never encodes JPEG/PNG, and never uploads camera frames anywhere.
 *  - Reuses one small RGB_565 buffer (~320x240) at ~5 FPS and closes every ImageProxy immediately.
 */
class RobotFaceTracker(context: Context) {
    companion object {
        private const val TARGET_WIDTH = 320
        private const val TARGET_HEIGHT = 240
        private const val MIN_INTERVAL_MS = 200L // ~5 FPS
        private const val STALE_MS = 1800L
        private const val MIN_CONFIDENCE = 0.35f
    }

    private val appContext = context.applicationContext ?: context
    private val analyzerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tess-face-track").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val lastFrameMs = AtomicLong(0L)
    private val running = AtomicBoolean(false)

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundAnalysis: ImageAnalysis? = null
    private var reusablePixels = IntArray(TARGET_WIDTH * TARGET_HEIGHT)
    private var reusableBitmap: Bitmap? = null
    private var cachedDetector: FaceDetector? = null
    private var cachedW = 0
    private var cachedH = 0
    private val faceResults = arrayOfNulls<FaceDetector.Face>(1)
    private val midPoint = PointF()

    private val _state = MutableStateFlow(TrackedFaceState())
    val state: StateFlow<TrackedFaceState> = _state.asStateFlow()

    fun start(owner: LifecycleOwner, frontCamera: Boolean = true) {
        if (running.get()) return
        running.set(true)
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            if (!running.get()) return@addListener
            runCatching {
                val provider = future.get()
                cameraProvider = provider
                val resSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            android.util.Size(TARGET_WIDTH, TARGET_HEIGHT),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                        )
                    )
                    .build()
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analyzerExecutor) { proxy ->
                    analyzeFrame(proxy, frontCamera)
                }
                val selector = if (frontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                boundAnalysis?.let { runCatching { provider.unbind(it) } }
                boundAnalysis = analysis
                provider.bindToLifecycle(owner, selector, analysis)
                TessDiagnostics.record("FACE-TRACK", "Started local-only face tracking (front=$frontCamera)")
            }.onFailure { err ->
                running.set(false)
                TessDiagnostics.record("FACE-TRACK-ERR", "Unable to start tracker: ${err.message}")
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    fun stop() {
        running.set(false)
        val analysis = boundAnalysis
        boundAnalysis = null
        if (analysis != null) {
            ContextCompat.getMainExecutor(appContext).execute {
                runCatching { cameraProvider?.unbind(analysis) }
            }
        }
        _state.value = TrackedFaceState()
    }

    private fun analyzeFrame(proxy: ImageProxy, mirrorHorizontal: Boolean) {
        try {
            if (!running.get()) return
            val now = System.currentTimeMillis()
            val prevTs = lastFrameMs.get()
            if (now - prevTs < MIN_INTERVAL_MS) return
            lastFrameMs.set(now)

            val srcW = proxy.width
            val srcH = proxy.height
            if (srcW < 32 || srcH < 32 || proxy.planes.isEmpty()) return

            // Downsample Y-plane directly into an even-width RGB_565 bitmap (zero heap churn).
            val rot = proxy.imageInfo.rotationDegrees
            val outW = (if (rot == 90 || rot == 270) srcH else srcW).let { minOf(it, TARGET_WIDTH) } and 0xFFFE
            val outH = (if (rot == 90 || rot == 270) srcW else srcH).let { minOf(it, TARGET_HEIGHT) } and 0xFFFE
            if (outW < 16 || outH < 16) return

            val needed = outW * outH
            if (reusablePixels.size < needed) reusablePixels = IntArray(needed)
            val bmp = reusableBitmap?.takeIf { it.width == outW && it.height == outH && !it.isRecycled }
                ?: run {
                    reusableBitmap?.recycle()
                    Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565).also { reusableBitmap = it }
                }
            val detector = if (cachedDetector != null && cachedW == outW && cachedH == outH) {
                cachedDetector!!
            } else {
                cachedW = outW
                cachedH = outH
                FaceDetector(outW, outH, 1).also { cachedDetector = it }
            }

            val plane = proxy.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride

            for (y in 0 until outH) {
                for (x in 0 until outW) {
                    val (sx, sy) = when (rot) {
                        90 -> (y * srcW / outH) to ((outW - 1 - x) * srcH / outW)
                        270 -> ((outH - 1 - y) * srcW / outH) to (x * srcH / outW)
                        180 -> ((outW - 1 - x) * srcW / outW) to ((outH - 1 - y) * srcH / outH)
                        else -> (x * srcW / outW) to (y * srcH / outH)
                    }
                    val idx = sy * rowStride + sx * pixelStride
                    val yVal = if (idx in 0 until buf.limit()) (buf.get(idx).toInt() and 0xFF) else 0
                    reusablePixels[y * outW + x] = (0xFF shl 24) or (yVal shl 16) or (yVal shl 8) or yVal
                }
            }
            bmp.setPixels(reusablePixels, 0, outW, 0, 0, outW, outH)

            faceResults[0] = null
            val found = detector.findFaces(bmp, faceResults)
            val face = if (found > 0) faceResults[0] else null
            if (face != null && face.confidence() >= MIN_CONFIDENCE) {
                face.getMidPoint(midPoint)
                val (nx, ny) = FaceTrackMath.normalizeAndMirror(
                    pixelX = midPoint.x,
                    pixelY = midPoint.y,
                    width = outW,
                    height = outH,
                    mirrorHorizontal = mirrorHorizontal,
                )
                _state.value = FaceTrackMath.smooth(_state.value, nx, ny, face.confidence(), now)
            } else {
                val cur = _state.value
                if (cur.detected && now - cur.updatedAtMs > STALE_MS) {
                    _state.value = TrackedFaceState()
                }
            }
        } catch (_: Throwable) {
            // Keep camera pipeline resilient on quirky OEM YUV strides.
        } finally {
            proxy.close()
        }
    }

    fun release() {
        stop()
        analyzerExecutor.execute {
            reusableBitmap?.recycle()
            reusableBitmap = null
        }
        analyzerExecutor.shutdown()
    }
}
