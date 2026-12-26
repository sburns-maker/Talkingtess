package com.talkingtess.avatar.robot

import android.content.Context
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One explicitly requested camera snapshot. No storage, preview recording, or image upload. */
object RobotVision {
    suspend fun look(context: Context, owner: LifecycleOwner, front: Boolean, rotation: Int): String {
        val names = labels(context, owner, front, rotation)
        return if (names.isEmpty())
            "I can't make out anything confidently. Move it a little closer, will you?"
        else "My camera picked up possible labels: ${names.joinToString(", ")}. I'm not completely certain, though."
    }

    suspend fun labels(context: Context, owner: LifecycleOwner, front: Boolean, rotation: Int): List<String> {
        val main = ContextCompat.getMainExecutor(context)
        var provider: ProcessCameraProvider? = null
        var analysis: ImageAnalysis? = null
        try {
            return withTimeout(10_000L) {
                suspendCancellableCoroutine { result ->
                    val future = ProcessCameraProvider.getInstance(context)
                    future.addListener({
                        if (!result.isActive) return@addListener
                        try {
                            check(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) { "Camera needs foreground robot mode." }
                            val cameraProvider = future.get()
                            provider = cameraProvider
                            val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                            check(cameraProvider.hasCamera(selector)) { "Selected camera not available." }
                            val useCase = ImageAnalysis.Builder()
                                .setTargetResolution(Size(640, 480))
                                .setTargetRotation(rotation)
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                            analysis = useCase
                            var used = false
                            val started = SystemClock.elapsedRealtime()
                            useCase.setAnalyzer(main) { image ->
                                if (!result.isActive || used || SystemClock.elapsedRealtime() - started < 350L) {
                                    image.close()
                                    return@setAnalyzer
                                }
                                used = true
                                // Copy the selected frame so CameraX buffers can be released immediately.
                                val degrees = image.imageInfo.rotationDegrees
                                val bitmap = try {
                                    image.toBitmap()
                                } catch (e: Exception) {
                                    if (result.isActive) result.resumeWithException(e)
                                    return@setAnalyzer
                                } finally {
                                    image.close()
                                }
                                var labeler: com.google.mlkit.vision.label.ImageLabeler? = null
                                try {
                                    useCase.clearAnalyzer()
                                    cameraProvider.unbind(useCase)
                                    val client = ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.65f).build())
                                    labeler = client
                                    client.process(InputImage.fromBitmap(bitmap, degrees)).addOnCompleteListener(main) { task ->
                                        try {
                                            if (!result.isActive) return@addOnCompleteListener
                                            if (task.isSuccessful) {
                                                val names = task.result.orEmpty().sortedByDescending { it.confidence }
                                                    .take(3).map { it.text.lowercase(java.util.Locale.ROOT) }.distinct()
                                                result.resume(names)
                                            } else {
                                                result.resumeWithException(task.exception ?: IllegalStateException("Image recognition failed"))
                                            }
                                        } finally {
                                            client.close()
                                            bitmap.recycle()
                                        }
                                    }
                                } catch (e: Exception) {
                                    labeler?.close()
                                    bitmap.recycle()
                                    if (result.isActive) result.resumeWithException(e)
                                }
                            }
                            cameraProvider.bindToLifecycle(owner, selector, useCase)
                        } catch (e: Exception) {
                            if (result.isActive) result.resumeWithException(e)
                        }
                    }, main)
                }
            }
        } finally {
            analysis?.let { useCase ->
                useCase.clearAnalyzer()
                provider?.unbind(useCase)
            }
        }
    }
}
