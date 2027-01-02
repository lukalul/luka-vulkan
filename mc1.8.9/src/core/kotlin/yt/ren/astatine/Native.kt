package yt.ren.astatine

object Native {
    @JvmStatic
    external fun initialize(
        window: Long,
        getInstanceExtensions: Long,
        createSurface: Long,
        destroySurface: Long,
        getInstanceProcAddr: Long,
        windowSize: Long,
        nativeWindow: Long,
        validation: Boolean,
        cacheFile: String,
    )

    @JvmStatic
    external fun setAnisotropy(level: Int)

    external fun shutdown()

    @JvmStatic
    external fun streamAddress(): Long

    @JvmStatic
    external fun flush()

    /** luka: greedy meshing of the solid layer (fullbright); rebuild all terrain after changing it. */
    @JvmStatic
    external fun terrainGreedy(on: Boolean)

    @JvmStatic
    external fun terrainGreedyPossible(): Boolean

    /** luka: lets the game draw straight into the window again after a shader pack was switched off. */
    @JvmStatic
    external fun allowDirect()

    /** luka: low-latency mode; waits for the queue and the GPU to finish the last frame. */
    @JvmStatic
    external fun latencyWait()

    @JvmStatic
    external fun present()

    /** luka: OpenGL overlay host; returns the ring index to draw or -1. */
    @JvmStatic
    external fun overlayFrame(window: Long, width: Int, height: Int): Int

    @JvmStatic
    external fun overlayTexture(index: Int): Long

    /** luka: the texture to copy the game's picture into for the overlay program's menu background, or 0. */
    @JvmStatic
    external fun overlayBackdrop(width: Int, height: Int): Long

    @JvmStatic
    external fun overlayClose()

    @JvmStatic
    external fun setVsync(enabled: Boolean)

    /** luka: SubFrame renders a replay (no direct drawing into the window meanwhile). */
    @JvmStatic
    external fun setReplayRendering(on: Boolean)

    // luka: recorded bodies (render/poses.h)
    @JvmStatic
    external fun posesPossible(): Boolean

    @JvmStatic
    external fun poseBegin(id: Int)

    @JvmStatic
    external fun poseEnd(which: Int, good: Boolean)

    @JvmStatic
    external fun poseShow(id: Int, x: Float, y: Float, z: Float, share: Float)

    @JvmStatic
    external fun poseFree(id: Int)

    @JvmStatic
    external fun beginCapture()

    @JvmStatic
    external fun endCapture()

    @JvmStatic
    external fun deviceName(): String

    @JvmStatic
    external fun vendorId(): Int

    @JvmStatic
    external fun borrowCommands(): Long

    @JvmStatic
    external fun externalPass(inside: Boolean)

    @JvmStatic
    external fun renderThread(enabled: Boolean)

    @JvmStatic
    external fun irisDrawState(stage: Int, flags: Int)

    @JvmStatic
    external fun presentedFrames(): Long

    /** luka: pictures skipped because the PC was out of memory (Motion Blur reads this to give up). */
    @JvmStatic
    external fun skippedPictures(): Int

    @JvmStatic
    external fun framesInFlight(): Int

    @JvmStatic
    external fun vulkanHandles(): LongArray

    @JvmStatic
    external fun vulkanInstanceExtensions(): Array<String>

    @JvmStatic
    external fun vulkanDeviceExtensions(): Array<String>

    @JvmStatic
    external fun vulkanDeviceFeatures(): Array<String>

    @JvmStatic
    external fun maxColorAttachments(): Int

    @JvmStatic
    external fun tessellationShaders(): Boolean

    @JvmStatic
    external fun shaderStores(): Boolean

    @JvmStatic
    external fun apiVersion(): Int

    @JvmStatic
    external fun maxTextureSize(): Int

    @JvmStatic
    external fun driverVersion(): Int

    @JvmStatic
    external fun gpuTimestamps(): Boolean

    @JvmStatic
    external fun gpuTime(): Long

    @JvmStatic
    external fun registerLayout(elements: Long, count: Int, vertexSize: Int): Int

    @JvmStatic
    external fun draw(layout: Int, mode: Int, source: Long, count: Int)

    @JvmStatic
    external fun drawMesh(mesh: Long, mode: Int)

    @JvmStatic
    external fun uploadMesh(layout: Int, source: Long, count: Int): Long

    @JvmStatic
    external fun textureCreate(): Long

    @JvmStatic
    external fun textureAllocate(texture: Long, width: Int, height: Int)

    @JvmStatic
    external fun textureUpload(texture: Long, level: Int, x: Int, y: Int, width: Int, height: Int, source: Long)

    @JvmStatic
    external fun textureAllocateActive(width: Int, height: Int)

    @JvmStatic
    external fun textureUploadActive(level: Int, x: Int, y: Int, width: Int, height: Int, source: Long)

    @JvmStatic
    external fun textureDetach(texture: Long)

    @JvmStatic
    external fun textureCompanions(texture: Long, normals: Long, specular: Long)

    @JvmStatic
    external fun textureWidth(texture: Long): Int

    @JvmStatic
    external fun textureHeight(texture: Long): Int

    @JvmStatic
    external fun activeTexture(): Long

    @JvmStatic
    external fun readTexture(texture: Long, destination: Long)

    @JvmStatic
    external fun readbackBegin(texture: Long, x: Int, y: Int, width: Int, height: Int): Long

    @JvmStatic
    external fun readbackFinish(ticket: Long, format: Int, alignment: Int, destination: Long): Boolean

    @JvmStatic
    external fun copyFromTarget(level: Int, destinationX: Int, destinationY: Int, x: Int, y: Int, width: Int, height: Int)

    /** luka: copyFromTarget of the whole target into the bound texture, for an effect that then draws over all of it. */
    @JvmStatic
    external fun takePicture(width: Int, height: Int, elsewhere: Boolean)

    @JvmStatic
    external fun framebufferCreate(width: Int, height: Int, depth: Boolean): Long

    @JvmStatic
    external fun framebufferCreateFloat(width: Int, height: Int): Long

    @JvmStatic
    external fun framebufferRelease(framebuffer: Long)

    @JvmStatic
    external fun framebufferBlit(framebuffer: Long, width: Int, height: Int): Boolean

    // luka: glBlitFramebuffer between two framebuffers (0 = the window), rectangles from OpenGL's bottom left
    @JvmStatic
    external fun framebufferCopy(
        source: Long, destination: Long, sourceX0: Int, sourceY0: Int, sourceX1: Int, sourceY1: Int,
        destinationX0: Int, destinationY0: Int, destinationX1: Int, destinationY1: Int, linear: Boolean,
    )

    // luka: render scale; between these the game's main framebuffer is drawn at percent of its size (render/RenderScale)
    @JvmStatic
    external fun renderScaleBegin(framebuffer: Long, percent: Int, nearest: Boolean)

    @JvmStatic
    external fun renderScaleEnd()

    // luka: a mod's GLSL program as Vulkan GLSL (compat/CustomProgram); its id, or 0 with the reason in programLog
    @JvmStatic
    external fun programCreate(vertex: String, fragment: String): Int

    @JvmStatic
    external fun programLog(): String

    @JvmStatic
    external fun directPossible(): Boolean

    @JvmStatic
    external fun framebufferTexture(framebuffer: Long): Long

    @JvmStatic
    external fun framebufferImages(framebuffer: Long): LongArray?

    @JvmStatic
    external fun textureImage(texture: Long): LongArray?

    @JvmStatic
    external fun textureImageHandle(texture: Long): Long

    @JvmStatic
    external fun textureSampler(texture: Long): Long

    @JvmStatic
    external fun drawBuffers(): LongArray

    @JvmStatic
    external fun layoutAttributes(layout: Int): IntArray

    @JvmStatic
    external fun meshLayout(mesh: Long): Int

    @JvmStatic
    external fun terrainLayout(): Int

    @JvmStatic
    external fun textureSampling(texture: Long): Int

    @JvmStatic
    external fun getMatrix(name: Int, destination: Long)

    @JvmStatic
    external fun getViewport(destination: Long)

    @JvmStatic
    external fun terrainTables(
        blocks: Long,
        models: Long,
        modelWords: Int,
        sprites: Long,
        ambientOcclusion: Boolean,
        alternatives: Boolean,
        sky: Boolean,
        packIds: Long,
        ambientOcclusionLevel: Float,
        directionalShading: Boolean,
        separateAo: Boolean,
        ctmSprites: Long,
        ctmCount: Int,
        borderStart: Int,
        borderThickness: Float,
    )

    @JvmStatic
    external fun terrainConfigure(viewDistance: Int)

    @JvmStatic
    external fun terrainClear()

    @JvmStatic
    external fun terrainMarkDirty(minX: Int, minY: Int, minZ: Int, maxX: Int, maxY: Int, maxZ: Int, important: Boolean)

    @JvmStatic
    external fun terrainSetup(
        x: Double,
        y: Double,
        z: Double,
        eyeHeight: Double,
        frame: Int,
        lookFace: Int,
        smartCull: Boolean,
        spectator: Boolean,
        cameraInOpaque: Boolean,
        frustumCull: Boolean,
    )

    @JvmStatic
    external fun terrainVisibleCount(): Int

    @JvmStatic
    external fun terrainVisibleAddress(): Long

    @JvmStatic
    external fun terrainSchedule(out: Long, max: Int): Int

    @JvmStatic
    external fun terrainAbort(x: Int, y: Int, z: Int, version: Int)

    @JvmStatic
    external fun terrainSnapshot(): Long

    @JvmStatic
    external fun terrainRelease(snapshot: Long)

    @JvmStatic
    external fun terrainDirtySequence(): Long

    @JvmStatic
    external fun terrainSnapshotClones(snapshot: Long, x: Int, y: Int, z: Int, present: Int): Int

    @JvmStatic
    external fun terrainSnapshotCommit(snapshot: Long, copied: Int, sky: Int)

    @JvmStatic
    external fun terrainSnapshotCopyClones(snapshot: Long)

    /** luka (2026-12-02): live A/B switches (native core/flags.h); false for an unknown name. */
    @JvmStatic
    external fun setFlag(name: String, value: Int): Boolean

    @JvmStatic
    external fun describeFlags(): String

    /** luka (2026-12-02): mesh viewer dump (Terrain::requestMeshDump); status 0 none, 1 running, 2 done, 3 partial, 4 failed. */
    @JvmStatic
    external fun terrainMeshDump(path: String, radius: Int)

    @JvmStatic
    external fun terrainMeshDumpStatus(): Int

    /** luka (2026-12-02): quads outside the model table for this build (sign text), 22 floats each; see terrain_natives. */
    @JvmStatic
    external fun terrainSnapshotExtras(snapshot: Long, data: FloatArray, count: Int)

    @JvmStatic
    external fun terrainBuild(snapshot: Long)

    @JvmStatic
    external fun terrainUpload(budget: Long, budgetNanos: Long): Int

    @JvmStatic
    external fun terrainSort(limit: Int): Int

    @JvmStatic
    external fun terrainDraw(layer: Int): Int

    /** luka: makes room for the next terrainDraw(layer) before a shader pack binds its pipeline (no mid-draw flush). */
    @JvmStatic
    external fun terrainReserve(layer: Int)

    @JvmStatic
    external fun terrainShadowView(view: Long, x: Double, y: Double, z: Double)

    @JvmStatic
    external fun terrainShadowViewEnd()

    @JvmStatic
    external fun terrainDebug(): String
}
