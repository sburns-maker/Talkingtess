package com.talkingtess.avatar.renderer

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.Matrix
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.TextureView
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.Entity
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.SwapChainFlags
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.animation.BlendshapeIndex
import java.nio.ByteBuffer

/**
 * Hardware-accelerated Google Filament 1.56.0 PBR 3D avatar renderer.
 *
 * Renders Tess's rigged glTF 2.0 / GLB model (assets/models/tess_v2.glb) with:
 *  - Translucent swapchain composited over the sunlit bokeh video-call room
 *  - 3-point studio lighting + window eye catchlight + spherical-harmonics room IBL
 *  - Cinematic AgX tone mapping and FXAA anti-aliasing
 *  - Real-time 53 ARKit blendshape morph target application & 5-bone skeletal updates at 60 FPS
 */
class TessFilamentRenderer(
    private val context: Context,
    private val onPoseProvider: (dtSec: Float) -> AvatarPose,
    private val onFpsSample: (fps: Int) -> Unit = {},
    private val onFirstFrame: () -> Unit = {},
    private val onSurfaceLost: () -> Unit = {},
    private val onFailure: (String) -> Unit = {},
) : TextureView.SurfaceTextureListener, Choreographer.FrameCallback {

    companion object {
        private const val TAG = "TessFilamentRenderer"
        private const val MODEL_ASSET_PATH = "models/tess_v2.glb"

    }

    private var engine: Engine? = null
    private var renderer: Renderer? = null
    private var scene: Scene? = null
    private var view: View? = null
    private var camera: Camera? = null
    private var colorGrading: ColorGrading? = null
    @Entity private var cameraEntity: Int = 0
    private var swapChain: SwapChain? = null
    private var surface: Surface? = null

    private var assetLoader: AssetLoader? = null
    private var resourceLoader: ResourceLoader? = null
    private var materialProvider: UbershaderProvider? = null
    private var filamentAsset: FilamentAsset? = null
    private var indirectLight: IndirectLight? = null
    private val lightEntities = mutableListOf<Int>()

    // Morph-target binding cache (entity -> map of glTF morph slot -> BlendshapeIndex)
    private data class MorphBinding(
        @Entity val entity: Int,
        val slotToBlendshape: IntArray,
        val scratchWeights: FloatArray,
    )
    private val morphBindings = mutableListOf<MorphBinding>()

    // Skeletal bone rest-pose binding cache
    private data class BoneBinding(
        @Entity val entity: Int,
        val restLocal: FloatArray,
    )
    private var boneChest: BoneBinding? = null
    private var boneNeck: BoneBinding? = null
    private var boneHead: BoneBinding? = null
    private var boneLeftEye: BoneBinding? = null
    private var boneRightEye: BoneBinding? = null

    private val tmpDelta = FloatArray(16)
    private val tmpResult = FloatArray(16)

    private var attachedView: TextureView? = null
    private var initialized = false
    private var failed = false
    private var cleanupFailed = false
    private var firstFrame = true
    private var running = false
    private var lastFrameNanos = 0L
    private var fpsFrameCount = 0
    private var fpsWindowStartNanos = 0L
    private var surfaceWidth = 1
    private var surfaceHeight = 1

    fun attachTo(textureView: TextureView) {
        check(attachedView == null) { "Renderer already attached" }
        attachedView = textureView
        textureView.isOpaque = false
        textureView.surfaceTextureListener = this
        if (textureView.isAvailable && textureView.surfaceTexture != null) {
            onSurfaceTextureAvailable(
                textureView.surfaceTexture!!,
                textureView.width.coerceAtLeast(1),
                textureView.height.coerceAtLeast(1),
            )
        }
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        if (failed || initialized) return
        if (initEngine(st)) startLoop()
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        if (!initialized || failed) return
        try {
            updateViewportAndCamera(surfaceWidth, surfaceHeight)
        } catch (t: RuntimeException) {
            reportFailure("resize", t)
        } catch (t: LinkageError) {
            reportFailure("resize", t)
        }
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        onSurfaceLost()
        if (!destroy()) reportFailure("surface teardown", IllegalStateException("Renderer cleanup incomplete"))
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit

    fun startLoop() {
        if (running || !initialized || failed) return
        running = true
        lastFrameNanos = 0L
        fpsFrameCount = 0
        fpsWindowStartNanos = System.nanoTime()
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun pauseLoop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running || !initialized || failed) return
        try {
            renderFrame(frameTimeNanos)
        } catch (t: RuntimeException) {
            reportFailure("frame", t)
        } catch (t: LinkageError) {
            reportFailure("frame", t)
        }
        if (running) Choreographer.getInstance().postFrameCallback(this)
    }

    private fun renderFrame(frameTimeNanos: Long) {
        val eng = checkNotNull(engine)
        val rend = checkNotNull(renderer)
        val sc = checkNotNull(swapChain)
        val vw = checkNotNull(view)

        val dtSec = if (lastFrameNanos == 0L) {
            1f / 60f
        } else {
            ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0.002f, 0.05f)
        }
        lastFrameNanos = frameTimeNanos

        // 1. Compute live animated pose (eyes, blinks, brows, lips, jaw, breathing, posture)
        val pose = onPoseProvider(dtSec)
        applyPoseToAsset(eng, pose)

        // 2. Render frame cleanly
        if (rend.beginFrame(sc, frameTimeNanos)) {
            try {
                rend.render(vw)
            } finally {
                rend.endFrame()
            }
            if (firstFrame) {
                firstFrame = false
                onFirstFrame()
            }
        }

        // 3. Report live FPS once per second
        fpsFrameCount++
        val elapsedFps = frameTimeNanos - fpsWindowStartNanos
        if (elapsedFps >= 1_000_000_000L) {
            val fps = ((fpsFrameCount * 1_000_000_000L) / elapsedFps).toInt()
            onFpsSample(fps)
            fpsFrameCount = 0
            fpsWindowStartNanos = frameTimeNanos
        }
    }

    private fun reportFailure(stage: String, cause: Throwable) {
        pauseLoop()
        if (failed) return
        failed = true
        Log.e(TAG, "3D avatar failed during $stage", cause)
        onFailure("3D avatar unavailable ($stage). Chat and voice are still available.")
    }

    private fun initEngine(st: SurfaceTexture): Boolean {
        if (engine != null) return initialized
        return try {
            // No native library loads in the class initializer or before user opt-in.
            Gltfio.init()
            val eng = Engine.create()
            engine = eng
            renderer = eng.createRenderer()
            renderer!!.apply {
                clearOptions = Renderer.ClearOptions().apply {
                    clear = true
                    clearColor = floatArrayOf(0f, 0f, 0f, 0f)
                }
            }
            scene = eng.createScene()
            cameraEntity = EntityManager.get().create()
            camera = eng.createCamera(cameraEntity)
            camera!!.apply {
                setExposure(16f, 1f / 125f, 100f)
            }
            // Hold each owned resource immediately, including on partial initialization.
            view = eng.createView()
            view!!.apply {
                scene = this@TessFilamentRenderer.scene
                camera = this@TessFilamentRenderer.camera
                blendMode = View.BlendMode.TRANSLUCENT
                antiAliasing = View.AntiAliasing.FXAA
                dithering = View.Dithering.TEMPORAL
                this@TessFilamentRenderer.colorGrading = ColorGrading.Builder()
                    .toneMapper(ToneMapper.Agx())
                    .build(eng)
                setColorGrading(this@TessFilamentRenderer.colorGrading)
            }

            surface = Surface(st)
            swapChain = eng.createSwapChain(surface!!, SwapChainFlags.CONFIG_TRANSPARENT)

            setupStudioLighting(eng, scene!!)
            loadTessAvatarAsset(eng, scene!!)
            updateViewportAndCamera(surfaceWidth, surfaceHeight)
            initialized = true
            firstFrame = true
            Log.i(TAG, "Filament PBR renderer initialized cleanly (${surfaceWidth}x${surfaceHeight})")
            true
        } catch (t: Exception) {
            reportFailure("initialization", t)
            false
        } catch (t: LinkageError) {
            reportFailure("native library loading", t)
            false
        }
    }

    private fun setupStudioLighting(eng: Engine, sc: Scene) {
        // 1. Warm sunlit home-study Spherical Harmonics IBL (soft room ambient for fair skin & blonde hair)
        val shBands = floatArrayOf(
            // L0: warm-neutral soft sunlit room ambient
            0.78f, 0.75f, 0.72f,
            // L1: soft directional sky/window warmth from upper-right
            0.14f, 0.13f, 0.12f,
            0.10f, 0.10f, 0.11f,
            0.22f, 0.20f, 0.17f,
            // L2: gentle tonal variation
            0.05f, 0.04f, 0.03f,
            0.03f, 0.03f, 0.02f,
            -0.02f, -0.02f, -0.02f,
            0.04f, 0.04f, 0.03f,
            0.03f, 0.03f, 0.03f,
        )
        indirectLight = IndirectLight.Builder()
            .irradiance(3, shBands)
            .intensity(28_000f)
            .build(eng)
        sc.indirectLight = indirectLight

        // 2. Primary Window Key Light (upper right-front, matching studio_backdrop.jpg sunlit window!)
        val key = EntityManager.get().create()
        lightEntities.add(key)
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1.0f, 0.96f, 0.92f)
            .intensity(78_000f)
            .direction(-0.48f, -0.30f, -0.82f)
            .castShadows(true)
            .build(eng, key)
        sc.addEntity(key)

        // 3. Soft Cool Ambient Fill Light (left-front, preserves fair cool-toned complexion)
        val fill = EntityManager.get().create()
        lightEntities.add(fill)
        LightManager.Builder(LightManager.Type.POINT)
            .color(0.88f, 0.94f, 1.0f)
            .intensity(36_000f)
            .position(-0.62f, 0.10f, 0.68f)
            .falloff(3.2f)
            .build(eng, fill)
        sc.addEntity(fill)

        // 4. Hair Separation Rim Light (upper rear-right halo separating pale blonde hair from backdrop)
        val rim = EntityManager.get().create()
        lightEntities.add(rim)
        LightManager.Builder(LightManager.Type.POINT)
            .color(1.0f, 0.95f, 0.86f)
            .intensity(52_000f)
            .position(0.36f, 0.44f, -0.54f)
            .falloff(3.0f)
            .build(eng, rim)
        sc.addEntity(rim)

        // 5. Dedicated Soft Cornea Catchlight (brings her blue-green eyes alive!)
        val catchLight = EntityManager.get().create()
        lightEntities.add(catchLight)
        LightManager.Builder(LightManager.Type.POINT)
            .color(1.0f, 0.99f, 0.97f)
            .intensity(11_000f)
            .position(0.18f, 0.14f, 0.56f)
            .falloff(2.0f)
            .build(eng, catchLight)
        sc.addEntity(catchLight)
    }

    private fun loadTessAvatarAsset(eng: Engine, sc: Scene) {
        val bytes = context.assets.open(MODEL_ASSET_PATH).use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size).apply {
            put(bytes)
            rewind()
        }
        materialProvider = UbershaderProvider(eng)
        assetLoader = AssetLoader(eng, materialProvider!!, EntityManager.get())
        resourceLoader = ResourceLoader(eng)

        val asset = assetLoader!!.createAsset(buffer)
            ?: throw IllegalStateException("Could not parse $MODEL_ASSET_PATH")
        filamentAsset = asset
        resourceLoader!!.loadResources(asset)
        sc.addEntities(asset.entities)

        // Bind all morph-target renderable entities by glTF morph target name
        morphBindings.clear()
        val rm = eng.renderableManager
        for (entity in asset.entities) {
            val inst = rm.getInstance(entity)
            if (inst == 0) continue
            val morphCount = rm.getMorphTargetCount(inst)
            if (morphCount <= 0) continue
            val names = asset.getMorphTargetNames(entity)
            val map = IntArray(morphCount) { slot ->
                val n = names.getOrNull(slot) ?: ""
                BlendshapeIndex.BY_NAME[n] ?: -1
            }
            morphBindings.add(MorphBinding(entity, map, FloatArray(morphCount)))
            Log.i(TAG, "Bound morph entity=$entity with $morphCount ARKit targets")
        }

        // Bind skeletal bones and snapshot their exact rest-pose local matrices
        val tm = eng.transformManager
        fun bindBone(name: String): BoneBinding? {
            val e = asset.getFirstEntityByName(name)
            if (e == 0) return null
            val inst = tm.getInstance(e)
            if (inst == 0) return null
            val rest = FloatArray(16)
            tm.getTransform(inst, rest)
            return BoneBinding(e, rest)
        }
        boneChest = bindBone("Chest")
        boneNeck = bindBone("Neck")
        boneHead = bindBone("Head")
        boneLeftEye = bindBone("LeftEye")
        boneRightEye = bindBone("RightEye")
        // Bind the names and rest transforms before discarding source data.
        asset.releaseSourceData()
        Log.i(
            TAG,
            "Bound skeleton bones: Chest=${boneChest != null}, Neck=${boneNeck != null}, " +
                "Head=${boneHead != null}, Eyes=${boneLeftEye != null && boneRightEye != null}"
        )
    }

    private fun applyPoseToAsset(eng: Engine, pose: AvatarPose) {
        val asset = filamentAsset ?: return

        // 1. Apply 53 ARKit morph target weights
        val rm = eng.renderableManager
        for (binding in morphBindings) {
            val inst = rm.getInstance(binding.entity)
            if (inst == 0) continue
            val map = binding.slotToBlendshape
            val dst = binding.scratchWeights
            for (slot in map.indices) {
                val bsIdx = map[slot]
                dst[slot] = if (bsIdx in pose.morphWeights.indices) pose.morphWeights[bsIdx] else 0f
            }
            rm.setMorphWeights(inst, dst, 0)
        }

        // 2. Apply skeletal rotations & breathing transforms
        val tm = eng.transformManager
        tm.openLocalTransformTransaction()
        try {
            boneChest?.let {
                applyBoneDelta(
                    tm, it,
                    tx = 0f, ty = pose.chestBreathY, tz = 0f,
                    pitchRad = 0f, yawRad = pose.chestSwayYaw, rollRad = pose.chestSwayRoll,
                    scaleY = pose.chestBreathScale,
                )
            }
            boneNeck?.let {
                applyBoneDelta(tm, it, 0f, 0f, 0f, pose.neckPitch, pose.neckYaw, pose.neckRoll, 1f)
            }
            boneHead?.let {
                applyBoneDelta(tm, it, 0f, 0f, 0f, pose.headPitch, pose.headYaw, pose.headRoll, 1f)
            }
            boneLeftEye?.let {
                applyBoneDelta(tm, it, 0f, 0f, 0f, pose.leftEyePitch, pose.leftEyeYaw, 0f, 1f)
            }
            boneRightEye?.let {
                applyBoneDelta(tm, it, 0f, 0f, 0f, pose.rightEyePitch, pose.rightEyeYaw, 0f, 1f)
            }
        } finally {
            tm.commitLocalTransformTransaction()
        }

        // Propagate bone transforms to skinned mesh matrices
        asset.instance.animator.updateBoneMatrices()
    }

    private fun applyBoneDelta(
        tm: com.google.android.filament.TransformManager,
        binding: BoneBinding,
        tx: Float,
        ty: Float,
        tz: Float,
        pitchRad: Float,
        yawRad: Float,
        rollRad: Float,
        scaleY: Float,
    ) {
        val inst = tm.getInstance(binding.entity)
        if (inst == 0) return

        // Build clean local delta matrix: T * Ry(yaw) * Rx(pitch) * Rz(roll) * S
        Matrix.setIdentityM(tmpDelta, 0)
        Matrix.translateM(tmpDelta, 0, tx, ty, tz)
        val deg = (180.0 / Math.PI).toFloat()
        if (yawRad != 0f) Matrix.rotateM(tmpDelta, 0, yawRad * deg, 0f, 1f, 0f)
        if (pitchRad != 0f) Matrix.rotateM(tmpDelta, 0, pitchRad * deg, 1f, 0f, 0f)
        if (rollRad != 0f) Matrix.rotateM(tmpDelta, 0, rollRad * deg, 0f, 0f, 1f)
        if (scaleY != 1f) Matrix.scaleM(tmpDelta, 0, 1f, scaleY, 1f)

        Matrix.multiplyMM(tmpResult, 0, binding.restLocal, 0, tmpDelta, 0)
        tm.setTransform(inst, tmpResult)
    }

    private fun updateViewportAndCamera(width: Int, height: Int) {
        val vw = view ?: return
        val cam = camera ?: return
        vw.viewport = Viewport(0, 0, width, height)
        val aspect = width.toDouble() / height.toDouble()
        // Flattering 55mm-equivalent portrait video-call framing: head & shoulders centered
        val fovY = if (aspect < 0.75) 31.0 else 27.0
        cam.setProjection(fovY, aspect, 0.08, 10.0, Camera.Fov.VERTICAL)
        // Tess stands along +Y facing +Z; eye level ~ +0.035m, portrait center ~ -0.025m
        cam.lookAt(
            0.0, -0.008, 0.68,   // eye position (68 cm portrait camera distance)
            0.0, -0.026, 0.0,    // look target (natural upper-chest/face video-call composition)
            0.0, 1.0, 0.0,       // up vector
        )
    }

    /** Called when the AndroidView leaves composition, before releasing its native window. */
    fun detach(): Boolean {
        attachedView?.let { if (it.surfaceTextureListener === this) it.surfaceTextureListener = null }
        attachedView = null
        return destroy()
    }

    private fun destroy(): Boolean {
        pauseLoop()
        initialized = false
        val eng = engine ?: return !cleanupFailed
        try {
            // Filament's transparent-view sample explicitly waits for the driver before
            // Android is allowed to release the SurfaceTexture.
            swapChain?.let {
                eng.destroySwapChain(it)
                eng.flushAndWait()
            }
            swapChain = null

            view?.let {
                it.setScene(null)
                it.setCamera(null)
                it.setColorGrading(null)
                eng.destroyView(it)
            }
            colorGrading?.let { eng.destroyColorGrading(it) }

            val sc = scene
            filamentAsset?.let { asset ->
                sc?.removeEntities(asset.entities)
                assetLoader?.destroyAsset(asset)
            }
            lightEntities.forEach { e ->
                sc?.removeEntity(e)
                eng.destroyEntity(e)
                EntityManager.get().destroy(e)
            }
            sc?.setIndirectLight(null)
            indirectLight?.let { eng.destroyIndirectLight(it) }
            resourceLoader?.destroy()
            assetLoader?.destroy()
            materialProvider?.destroyMaterials()
            materialProvider?.destroy()
            scene?.let { eng.destroyScene(it) }
            renderer?.let { eng.destroyRenderer(it) }
            if (cameraEntity != 0) {
                if (camera != null) eng.destroyCameraComponent(cameraEntity)
                EntityManager.get().destroy(cameraEntity)
            }
            eng.destroy()
        } catch (t: RuntimeException) {
            cleanupFailed = true
            Log.e(TAG, "3D avatar cleanup incomplete", t)
        } catch (t: LinkageError) {
            cleanupFailed = true
            Log.e(TAG, "3D avatar cleanup incomplete", t)
        } finally {
            surface?.release()
            swapChain = null
            surface = null
            view = null
            scene = null
            renderer = null
            camera = null
            cameraEntity = 0
            colorGrading = null
            engine = null
            filamentAsset = null
            indirectLight = null
            resourceLoader = null
            assetLoader = null
            materialProvider = null
            lightEntities.clear()
            morphBindings.clear()
            boneChest = null
            boneNeck = null
            boneHead = null
            boneLeftEye = null
            boneRightEye = null
        }
        return !cleanupFailed
    }
}
