package com.talkingtess.avatar.renderer

import android.content.Context
import android.graphics.SurfaceTexture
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
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.memory.GraphicsQuality
import java.nio.ByteBuffer

/**
 * Hardware-accelerated Google Filament 1.70.0 PBR 3D avatar renderer.
 *
 * Preserves the physical-device-verified opaque OpenGL swapchain & sheen-free glTF asset
 * while providing full 53-blendshape ARKit facial animation, 5-bone skeletal motion,
 * calibrated eye-to-camera contact, sunlit home-study lighting, adjustable graphics quality
 * (Battery Saver / Balanced / High Realism), and chest-up 50mm video-call framing.
 */
class TessFilamentRenderer(
    private val context: Context,
    private val diagnosticMode: String = "OpenGL model",
    private val initialGraphicsQuality: GraphicsQuality = GraphicsQuality.BALANCED,
    private val onPoseProvider: (dtSec: Float) -> AvatarPose,
    private val onFpsSample: (fps: Int) -> Unit = {},
    private val onFirstFrame: () -> Unit = {},
    private val onSurfaceLost: () -> Unit = {},
    private val onFailure: (String) -> Unit = {},
) : TextureView.SurfaceTextureListener, Choreographer.FrameCallback {

    companion object {
        private const val TAG = "TessFilamentRenderer"
        private const val MODEL_ASSET_PATH = "models/tess_v2.glb"
        private const val LOW_QUALITY_FRAME_INTERVAL_NS = 31_500_000L // ~30 FPS battery saver cap
    }

    @Volatile
    private var graphicsQuality: GraphicsQuality = initialGraphicsQuality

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
        val expectedCount: Int,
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
    private fun checkpoint(stage: String) {
        TessDiagnostics.checkpoint(stage)
    }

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
    private var morphWarningLogged = false

    fun attachTo(textureView: TextureView) {
        check(attachedView == null) { "Renderer already attached" }
        attachedView = textureView
        textureView.isOpaque = true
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

    /** Pauses rendering cleanly when the Activity enters background without destroying state. */
    fun onAppBackgrounded() {
        pauseLoop()
        engine?.let { eng ->
            runCatching { eng.flushAndWait() }
                .onFailure { Log.w(TAG, "flushAndWait on background failed", it) }
        }
        TessDiagnostics.record("GL", "Renderer paused for background")
    }

    /** Resumes the frame loop when returning to foreground if the surface is still alive. */
    fun onAppForegrounded() {
        if (initialized && !failed) {
            startLoop()
            TessDiagnostics.record("GL", "Renderer resumed for foreground")
        }
    }

    /** Live-updates Filament resolution scaling, anti-aliasing, and frame pacing on the main thread. */
    fun setGraphicsQuality(quality: GraphicsQuality) {
        if (graphicsQuality == quality && view != null) {
            applyGraphicsQuality(quality)
            return
        }
        graphicsQuality = quality
        applyGraphicsQuality(quality)
        TessDiagnostics.record("GL", "Graphics quality set to ${quality.name} (${quality.detail})")
    }

    private fun applyGraphicsQuality(preset: GraphicsQuality) {
        val vw = view ?: return
        runCatching {
            val dynRes = View.DynamicResolutionOptions().apply {
                when (preset) {
                    GraphicsQuality.LOW -> {
                        enabled = true
                        minScale = 0.75f
                        maxScale = 0.75f
                        sharpness = 0.85f
                        quality = View.QualityLevel.LOW
                    }
                    GraphicsQuality.BALANCED -> {
                        enabled = true
                        minScale = 0.85f
                        maxScale = 1.0f
                        sharpness = 0.90f
                        quality = View.QualityLevel.MEDIUM
                    }
                    GraphicsQuality.HIGH -> {
                        enabled = false
                        minScale = 1.0f
                        maxScale = 1.0f
                        sharpness = 1.0f
                        quality = View.QualityLevel.HIGH
                    }
                }
            }
            vw.dynamicResolutionOptions = dynRes
            vw.antiAliasing = if (preset == GraphicsQuality.LOW) View.AntiAliasing.NONE else View.AntiAliasing.FXAA
            vw.dithering = View.Dithering.TEMPORAL
        }.onFailure { t ->
            Log.w(TAG, "Failed to apply graphics quality $preset", t)
        }
    }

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
        // Battery Saver caps at ~30 FPS; Balanced & High run uncapped vsync (30–60 FPS)
        if (graphicsQuality == GraphicsQuality.LOW &&
            lastFrameNanos != 0L &&
            frameTimeNanos - lastFrameNanos < LOW_QUALITY_FRAME_INTERVAL_NS
        ) {
            Choreographer.getInstance().postFrameCallback(this)
            return
        }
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
            1f / 30f
        } else {
            ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0.002f, 0.05f)
        }
        lastFrameNanos = frameTimeNanos

        // 1. Compute live animated pose & apply validated morph weights + skeletal bones
        if (filamentAsset != null) {
            if (firstFrame) checkpoint("first pose evaluation")
            val pose = onPoseProvider(dtSec)
            applyPoseToAsset(eng, pose)
            if (firstFrame) checkpoint("first pose applied")
        }

        // 2. Render frame cleanly
        if (firstFrame) checkpoint("first beginFrame")
        if (rend.beginFrame(sc, frameTimeNanos)) {
            try {
                if (firstFrame) checkpoint("first render")
                rend.render(vw)
            } finally {
                if (firstFrame) checkpoint("first endFrame")
                rend.endFrame()
            }
            if (firstFrame) {
                checkpoint("first frame submitted")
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
        TessDiagnostics.record("GL-ERR", "Failed during $stage: ${cause.javaClass.simpleName}: ${cause.message}", syncPersist = true)
        Log.e(TAG, "3D avatar failed during $stage", cause)
        onFailure("3D avatar unavailable ($stage). Chat and voice are still available.")
    }

    private fun initEngine(st: SurfaceTexture): Boolean {
        if (engine != null) return initialized
        return try {
            // No native library loads in the class initializer or before user opt-in.
            checkpoint("native library initialization")
            Gltfio.init()
            checkpoint("$diagnosticMode engine creation")
            val eng = Engine.create(
                if (diagnosticMode.startsWith("Vulkan")) Engine.Backend.VULKAN else Engine.Backend.OPENGL
            )
            engine = eng
            checkpoint("renderer and scene creation")
            renderer = eng.createRenderer()
            renderer!!.apply {
                clearOptions = Renderer.ClearOptions().apply {
                    clear = true
                    clearColor = floatArrayOf(0.11f, 0.10f, 0.09f, 1f)
                }
            }
            scene = eng.createScene()
            cameraEntity = EntityManager.get().create()
            camera = eng.createCamera(cameraEntity)
            camera!!.apply {
                setExposure(16f, 1f / 125f, 100f)
            }
            checkpoint("view and color grading creation")
            colorGrading = ColorGrading.Builder()
                .toneMapper(ToneMapper.Agx(ToneMapper.Agx.AgxLook.PUNCHY))
                .build(eng)
            view = eng.createView()
            view!!.apply {
                scene = this@TessFilamentRenderer.scene
                camera = this@TessFilamentRenderer.camera
                blendMode = View.BlendMode.OPAQUE
                antiAliasing = View.AntiAliasing.FXAA
                dithering = View.Dithering.TEMPORAL
                colorGrading = this@TessFilamentRenderer.colorGrading
            }
            applyGraphicsQuality(graphicsQuality)

            checkpoint("opaque swapchain creation")
            surface = Surface(st)
            swapChain = eng.createSwapChain(surface!!)

            if (diagnosticMode.endsWith("model")) {
                checkpoint("lighting setup")
                setupStudioLighting(eng, scene!!)
                checkpoint("model loading")
                loadTessAvatarAsset(eng, scene!!)
            }
            checkpoint("camera setup")
            updateViewportAndCamera(surfaceWidth, surfaceHeight)
            initialized = true
            firstFrame = true
            morphWarningLogged = false
            TessDiagnostics.record(
                "GL",
                "Initialized cleanly (${surfaceWidth}x${surfaceHeight}) mode=$diagnosticMode quality=${graphicsQuality.name}"
            )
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
        // 1. Warm sunlit home-study Spherical Harmonics IBL (soft airy bounce matching tess_safe_portrait.jpg)
        val shBands = floatArrayOf(
            // L0: soft warm sunlit room ambient
            0.84f, 0.80f, 0.76f,
            // L1: directional daylight warmth from upper-right window
            0.14f, 0.13f, 0.11f,
            0.10f, 0.10f, 0.10f,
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
            .intensity(18_500f)
            .build(eng)
        sc.indirectLight = indirectLight

        // 2. Primary Window Key Light (upper right-front, matching sunlit window in studio_backdrop.jpg)
        val key = EntityManager.get().create()
        lightEntities.add(key)
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1.0f, 0.96f, 0.90f)
            .intensity(50_000f)
            .direction(-0.48f, -0.26f, -0.84f)
            .castShadows(false)
            .build(eng, key)
        sc.addEntity(key)

        // 3. Soft Daylight Room Fill Light (left-front, softens shadows smoothly across cheeks)
        val fill = EntityManager.get().create()
        lightEntities.add(fill)
        LightManager.Builder(LightManager.Type.POINT)
            .color(0.94f, 0.96f, 1.0f)
            .intensity(20_000f)
            .position(-0.64f, 0.10f, 0.78f)
            .falloff(3.5f)
            .build(eng, fill)
        sc.addEntity(fill)

        // 4. Platinum Hair Separation Rim Light (warm golden halo separating blonde waves from backdrop)
        val rim = EntityManager.get().create()
        lightEntities.add(rim)
        LightManager.Builder(LightManager.Type.POINT)
            .color(1.0f, 0.95f, 0.87f)
            .intensity(38_000f)
            .position(0.32f, 0.44f, -0.56f)
            .falloff(3.2f)
            .build(eng, rim)
        sc.addEntity(rim)

        // 5. Crisp Cornea Catchlight (brings Tess's blue-green eyes alive without harsh glare)
        val catchLight = EntityManager.get().create()
        lightEntities.add(catchLight)
        LightManager.Builder(LightManager.Type.POINT)
            .color(1.0f, 0.99f, 0.97f)
            .intensity(8_200f)
            .position(0.16f, 0.12f, 0.62f)
            .falloff(2.2f)
            .build(eng, catchLight)
        sc.addEntity(catchLight)
    }

    private fun loadTessAvatarAsset(eng: Engine, sc: Scene) {
        val bytes = context.assets.open(MODEL_ASSET_PATH).use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size).apply {
            put(bytes)
            rewind()
        }
        checkpoint("material provider creation")
        materialProvider = UbershaderProvider(eng)
        assetLoader = AssetLoader(eng, materialProvider!!, EntityManager.get())
        resourceLoader = ResourceLoader(eng)

        checkpoint("GLB parsing")
        val asset = assetLoader!!.createAsset(buffer)
            ?: throw IllegalStateException("Could not parse $MODEL_ASSET_PATH")
        filamentAsset = asset
        checkpoint("GLB resource upload")
        resourceLoader!!.loadResources(asset)
        sc.addEntities(asset.entities)

        // Bind morph targets & skeletal bones BEFORE releaseSourceData()!
        checkpoint("binding morph targets and skeleton")
        morphBindings.clear()
        val rm = eng.renderableManager
        for (entity in asset.entities) {
            val inst = rm.getInstance(entity)
            if (inst == 0) continue
            val rawMorphCount = rm.getMorphTargetCount(inst)
            if (rawMorphCount <= 0) continue
            val names = runCatching { asset.getMorphTargetNames(entity) }.getOrNull()
            val slotMap = AvatarRigMath.buildMorphSlotMap(rawMorphCount, names)
            if (slotMap.isEmpty()) continue
            val matched = slotMap.count { it >= 0 }
            morphBindings.add(
                MorphBinding(
                    entity = entity,
                    expectedCount = slotMap.size,
                    slotToBlendshape = slotMap,
                    scratchWeights = FloatArray(slotMap.size),
                )
            )
            TessDiagnostics.record(
                "RIG",
                "Bound morph entity=$entity live=$rawMorphCount safe=${slotMap.size} matched=$matched"
            )
        }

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
        TessDiagnostics.record(
            "RIG",
            "Bones: Chest=${boneChest != null} Neck=${boneNeck != null} Head=${boneHead != null} " +
                "Leye=${boneLeftEye != null} Reye=${boneRightEye != null}"
        )

        checkpoint("animated model attached")
        asset.releaseSourceData()
    }

    private fun applyPoseToAsset(eng: Engine, pose: AvatarPose) {
        val asset = filamentAsset ?: return

        // 1. Apply validated ARKit morph target weights (never exceeding live count or 256)
        val rm = eng.renderableManager
        for (binding in morphBindings) {
            val inst = rm.getInstance(binding.entity)
            if (inst == 0) continue
            val liveCount = rm.getMorphTargetCount(inst)
            val result = AvatarRigMath.populateValidatedMorphWeights(
                slotToBlendshape = binding.slotToBlendshape,
                liveMorphCount = liveCount,
                poseWeights = pose.morphWeights,
                scratch = binding.scratchWeights,
            )
            if (result == 0) continue
            if (result > 0) {
                rm.setMorphWeights(inst, binding.scratchWeights, 0)
            } else {
                if (!morphWarningLogged) {
                    morphWarningLogged = true
                    TessDiagnostics.record(
                        "RIG-WARN",
                        "Morph count mismatch on entity=${binding.entity}: expected=${binding.expectedCount} live=$liveCount"
                    )
                }
                val safeWeights = AvatarRigMath.buildRightSizedMorphWeights(
                    binding.slotToBlendshape,
                    liveCount,
                    pose.morphWeights,
                )
                if (safeWeights.isNotEmpty()) {
                    rm.setMorphWeights(inst, safeWeights, 0)
                }
            }
        }

        // 2. Apply skeletal rotations & breathing transforms
        // Note: FacialAnimationController uses negative pitch for downward nod and positive for upward tilt.
        // In right-handed +X right / +Y up / +Z forward, Rx(+angle) tilts nose down, so negate pitchRad.
        val tm = eng.transformManager
        tm.openLocalTransformTransaction()
        try {
            boneChest?.let { b ->
                AvatarRigMath.computeStandardBoneMatrix(
                    restLocal = b.restLocal,
                    tx = 0f,
                    ty = pose.chestBreathY,
                    tz = 0f,
                    pitchRad = 0f,
                    yawRad = pose.chestSwayYaw,
                    rollRad = pose.chestSwayRoll,
                    scaleY = pose.chestBreathScale,
                    tmpDelta = tmpDelta,
                    outResult = tmpResult,
                )
                val inst = tm.getInstance(b.entity)
                if (inst != 0) tm.setTransform(inst, tmpResult)
            }
            boneNeck?.let { b ->
                AvatarRigMath.computeStandardBoneMatrix(
                    restLocal = b.restLocal,
                    tx = 0f, ty = 0f, tz = 0f,
                    pitchRad = -pose.neckPitch,
                    yawRad = pose.neckYaw,
                    rollRad = pose.neckRoll,
                    scaleY = 1f,
                    tmpDelta = tmpDelta,
                    outResult = tmpResult,
                )
                val inst = tm.getInstance(b.entity)
                if (inst != 0) tm.setTransform(inst, tmpResult)
            }
            boneHead?.let { b ->
                AvatarRigMath.computeStandardBoneMatrix(
                    restLocal = b.restLocal,
                    tx = 0f, ty = 0f, tz = 0f,
                    pitchRad = -pose.headPitch,
                    yawRad = pose.headYaw,
                    rollRad = pose.headRoll,
                    scaleY = 1f,
                    tmpDelta = tmpDelta,
                    outResult = tmpResult,
                )
                val inst = tm.getInstance(b.entity)
                if (inst != 0) tm.setTransform(inst, tmpResult)
            }
            boneLeftEye?.let { b ->
                AvatarRigMath.computeEyeBoneMatrix(
                    restLocal = b.restLocal,
                    pitchRad = pose.leftEyePitch,
                    yawRad = pose.leftEyeYaw,
                    tmpDelta = tmpDelta,
                    outResult = tmpResult,
                )
                val inst = tm.getInstance(b.entity)
                if (inst != 0) tm.setTransform(inst, tmpResult)
            }
            boneRightEye?.let { b ->
                AvatarRigMath.computeEyeBoneMatrix(
                    restLocal = b.restLocal,
                    pitchRad = pose.rightEyePitch,
                    yawRad = pose.rightEyeYaw,
                    tmpDelta = tmpDelta,
                    outResult = tmpResult,
                )
                val inst = tm.getInstance(b.entity)
                if (inst != 0) tm.setTransform(inst, tmpResult)
            }
        } finally {
            tm.commitLocalTransformTransaction()
        }

        // Propagate bone transforms to skinned mesh matrices
        asset.instance?.animator?.updateBoneMatrices()
    }

    private fun updateViewportAndCamera(width: Int, height: Int) {
        val vw = view ?: return
        val cam = camera ?: return
        vw.viewport = Viewport(0, 0, width, height)
        val aspect = width.toDouble() / height.toDouble()
        // Zoomed-out natural 50mm video-call framing: full head (with headroom), hair, shoulders, and upper chest
        if (aspect < 0.68) {
            // Tall portrait phone (e.g. Samsung 9:19.5): lock horizontal FOV so full shoulders (±0.235m) never crop
            cam.setProjection(29.0, aspect, 0.08, 10.0, Camera.Fov.HORIZONTAL)
        } else {
            // Tablet / landscape: lock vertical FOV so full head + upper chest stay nicely framed
            cam.setProjection(40.0, aspect, 0.08, 10.0, Camera.Fov.VERTICAL)
        }
        cam.lookAt(
            0.0, 0.028, 0.94,   // 94 cm distance at natural eye level (+0.028 m)
            0.0, -0.068, 0.0,   // centered on neck/upper-chest for comfortable headroom
            0.0, 1.0, 0.0,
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
            checkpoint("renderer teardown")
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
            checkpoint("renderer teardown complete")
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
