package yt.ren.astatine.terrain

import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher
import net.minecraft.block.entity.BlockEntity
import net.minecraft.client.Minecraft
import net.minecraft.client.render.world.RenderChunk
import net.minecraft.client.render.world.WorldRenderer
import net.minecraft.client.world.ClientWorld
import net.minecraft.entity.Entity
import net.minecraft.util.math.BlockPos
import net.minecraft.util.math.Direction
import net.minecraft.util.math.MathHelper
import org.apache.logging.log4j.LogManager
import yt.ren.astatine.Native
import yt.ren.astatine.config.AstatineOptions
import yt.ren.astatine.memory.LongObjectMap
import yt.ren.astatine.memory.Memory
import yt.ren.astatine.shaderpack.Shaderpacks
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

object TerrainRenderer {
    private val logger = LogManager.getLogger("Astatine/Terrain")
    private const val UPLOAD_BUDGET = 24L shl 20
    private const val BUDGET_SHARE = 0.15
    private const val MIN_BUDGET_NANOS = 50_000L
    private const val MAX_BUDGET_NANOS = 2_000_000L
    private const val SCHEDULE_ENTRIES = 256
    /** luka: time and passes a frame may spend finishing empty sections (see schedule). */
    private const val EMPTY_NANOS = 1_000_000L
    private const val EMPTY_ROUNDS = 64
    private const val TRANSLUCENT_SORTS = 15

    @Volatile
    private var threads = AstatineOptions.chunkUpdateThreads()
    private val maxInFlight get() = threads * 3
    private val executor = ThreadPoolExecutor(threads, threads, 30L, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "Astatine Chunk Builder").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }.apply { allowCoreThreadTimeOut(true) }

    init {
        AstatineOptions.CHUNK_UPDATE_THREADS.onChange { resizeExecutor() }
    }

    private fun resizeExecutor() {
        val count = AstatineOptions.chunkUpdateThreads()
        // Grow the maximum first so the core size never exceeds it.
        if (count > executor.maximumPoolSize) {
            executor.maximumPoolSize = count
            executor.corePoolSize = count
        } else {
            executor.corePoolSize = count
            executor.maximumPoolSize = count
        }
        threads = count
        logger.info("Using {} chunk build threads", count)
    }

    private val inFlight = AtomicInteger()
    private val completed = ConcurrentLinkedQueue<SectionBuild>()
    private val failed = ConcurrentLinkedQueue<SectionBuild>()
    private val scheduled = Memory.allocate(SCHEDULE_ENTRIES * 5 * 4L)

    @Volatile
    private var generation = 0
    private var world: ClientWorld? = null
    private var renderer: WorldRenderer? = null
    private val blockEntities = LongObjectMap<List<BlockEntity>>()
    private val globalBlockEntities = LongObjectMap<List<BlockEntity>>()
    private val important = LinkedHashSet<Long>()
    private var lastFrameNanos = 0L
    private var frameNanos = 4_000_000.0
    private var snapshotNanos = 100_000.0

    private val PACE_SECTIONS_PER_SECOND = doubleArrayOf(0.0, 3000.0, 1500.0, 700.0)
    /** Sections finished since start, for measuring chunk loading. */
    @JvmField var builtTotal = 0
    private var paceTokens = 0.0
    private var paceLast = System.nanoTime()
    private var paceRead = 0
    private var paceLevel = 0

    /** "Lazy chunk loading" from luka's settings; 0 is off. Blocks changing next to the player never wait for this. */
    private fun chunkPace(): Int {
        if (paceRead++ and 255 == 0) paceLevel = (Integer.getInteger("luka.chunkPace", 0) ?: 0).coerceIn(0, 3)
        return paceLevel
    }

    private fun budgetNanos(): Long = (frameNanos * BUDGET_SHARE).toLong().coerceIn(MIN_BUDGET_NANOS, MAX_BUDGET_NANOS)

    @JvmStatic
    fun key(x: Int, y: Int, z: Int): Long =
        ((x.toLong() and 0x3FFFFF) shl 26) or ((z.toLong() and 0x3FFFFF) shl 4) or (y.toLong() and 15)

    @JvmStatic
    fun reload(renderer: WorldRenderer, world: ClientWorld, viewDistance: Int) {
        settle()
        this.renderer = renderer
        this.world = world
        val started = System.nanoTime()
        TerrainTables.export(Minecraft.getInstance(), world)
        Native.terrainConfigure(viewDistance)
        blockEntities.clear()
        globalBlockEntities.clear()
        logger.info(
            "Terrain reloaded with view distance {} and {} build threads in {} ms",
            viewDistance,
            threads,
            (System.nanoTime() - started) / 1_000_000
        )
    }

    private const val DIRTY_KEPT = 8
    private val dirtyFrom = LongArray(DIRTY_KEPT) { Long.MIN_VALUE }
    private val dirtyTo = LongArray(DIRTY_KEPT) { Long.MIN_VALUE }
    private var dirtyNext = 0

    private fun dirtyKey(x: Int, y: Int, z: Int, important: Boolean): Long =
        (((x shr 4).toLong() and 0x3FFFFF) shl 30) or (((z shr 4).toLong() and 0x3FFFFF) shl 8) or
            (((y shr 4).toLong() and 0x7F) shl 1) or (if (important) 1L else 0L)

    /**
     * Marks the sections a box of blocks touches as needing a rebuild. A burst of light or block changes names the same
     * few sections over and over, so a box covering the same sections as one already sent since the last frame's
     * scheduling is not sent again. Sections are only handed out for building in [setup], which forgets what was sent.
     */
    @JvmStatic
    fun markDirty(minX: Int, minY: Int, minZ: Int, maxX: Int, maxY: Int, maxZ: Int, important: Boolean) {
        val from = dirtyKey(minX, minY, minZ, important)
        val to = dirtyKey(maxX, maxY, maxZ, important)
        for (i in 0 until DIRTY_KEPT) {
            if (dirtyFrom[i] == from && dirtyTo[i] == to) return
        }
        dirtyFrom[dirtyNext] = from
        dirtyTo[dirtyNext] = to
        dirtyNext = (dirtyNext + 1) % DIRTY_KEPT
        Native.terrainMarkDirty(minX, minY, minZ, maxX, maxY, maxZ, important)
    }

    private fun forgetDirty() {
        dirtyFrom.fill(Long.MIN_VALUE)
        dirtyTo.fill(Long.MIN_VALUE)
    }

    @JvmStatic
    fun clear() {
        forgetDirty()
        settle()
        Native.terrainClear()
        PistonGhosts.clear()
        blockEntities.clear()
        globalBlockEntities.clear()
        world = null
    }

    private fun settle() {
        generation++
        important.clear()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (inFlight.get() > 0 && System.nanoTime() < deadline) Thread.sleep(1)
        completed.clear()
        failed.clear()
    }

    // luka (2026-12-01): greedy meshing of the solid layer while fullbright is on (light is the same everywhere then).
    // Checked a few times a second; a change rebuilds all terrain so no section keeps the other kind of mesh.
    private var greedyCheckedAt = 0L
    private var greedyOn = false

    private fun updateGreedy(): Boolean {
        val now = System.nanoTime()
        if (now - greedyCheckedAt < 250_000_000L) return false
        greedyCheckedAt = now
        // luka (2026-12-02): off unless -Dluka.greedyMeshing=true. It never gained FPS (the game is not vertex-bound), and
        // merged faces cost GPU time: the 1.7.10 rig's solid terrain took 40.5 us per frame with it, 34.5 without (live 34.5)
        val wanted = System.getProperty("luka.fullbright") == "true" && System.getProperty("luka.greedyMeshing") == "true" &&
            !Shaderpacks.isActive() && Native.terrainGreedyPossible()
        if (wanted == greedyOn) return false
        greedyOn = wanted
        Native.terrainGreedy(wanted)
        logger.info("Greedy meshing {}", if (wanted) "on (fullbright)" else "off")
        return true
    }

    @JvmStatic
    fun setup(camera: Entity, x: Double, y: Double, z: Double, tickDelta: Double, frame: Int, spectator: Boolean) {
        if (updateGreedy()) renderer?.reload()
        val world = world ?: return
        forgetDirty()
        val now = System.nanoTime()
        if (lastFrameNanos != 0L) frameNanos += ((now - lastFrameNanos).coerceAtMost(100_000_000L) - frameNanos) * 0.05
        lastFrameNanos = now
        val minecraft = Minecraft.getInstance()
        val eyeHeight = camera.eyeHeight.toDouble()
        val inOpaque = spectator && world.getBlockState(BlockPos(x, y + eyeHeight, z)).block.isSolidRender
        Native.terrainSetup(
            x,
            y,
            z,
            eyeHeight,
            frame,
            lookFace(camera, tickDelta, minecraft),
            minecraft.smartCull && Shaderpacks.occlusionCulling(),
            spectator,
            inOpaque,
            Shaderpacks.frustumCulling(),
        )
        buildImportant(world, x, y + eyeHeight, z)
        schedule(world)
    }

    private var playerChanges = 0

    @JvmStatic
    fun beginPlayerChange() {
        playerChanges++
    }

    @JvmStatic
    fun endPlayerChange() {
        if (playerChanges > 0) playerChanges--
    }

    @JvmStatic
    fun markImportant(x: Int, y: Int, z: Int) {
        if (playerChanges == 0) return
        for (sx in ((x - 1) shr 4)..((x + 1) shr 4)) {
            for (sz in ((z - 1) shr 4)..((z + 1) shr 4)) {
                for (sy in ((y - 1) shr 4)..((y + 1) shr 4)) {
                    if (sy in 0..15) important += key(sx, sy, sz)
                }
            }
        }
    }

    private fun buildImportant(world: ClientWorld, x: Double, y: Double, z: Double) {
        if (important.isEmpty()) return
        val cameraX = MathHelper.floor(x) shr 4
        val cameraY = MathHelper.floor(y) shr 4
        val cameraZ = MathHelper.floor(z) shr 4
        var built = false
        for (key in important) {
            val sectionX = (key shr 26).toInt() shl 10 shr 10
            val sectionZ = ((key shr 4) and 0x3FFFFF).toInt() shl 10 shr 10
            val sectionY = (key and 15).toInt()
            if (abs(sectionX - cameraX) > 1 || abs(sectionY - cameraY) > 1 || abs(sectionZ - cameraZ) > 1) continue
            val snapshot = Native.terrainSnapshot()
            runNow(SectionBuild(sectionX, sectionY, sectionZ, 0, generation, Snapshots.fill(snapshot, world, sectionX, sectionY, sectionZ, 0, true)))
            built = true
        }
        important.clear()
        if (built) accept()
    }

    private fun lookFace(camera: Entity, tickDelta: Double, minecraft: Minecraft): Int {
        var pitch = (camera.lastPitch + (camera.pitch - camera.lastPitch) * tickDelta).toFloat()
        val yaw = (camera.lastYaw + (camera.yaw - camera.lastYaw) * tickDelta).toFloat()
        if (minecraft.options.perspective == 2) pitch += 180.0f
        val h = MathHelper.cos(-yaw * (Math.PI.toFloat() / 180.0f) - Math.PI.toFloat())
        val i = MathHelper.sin(-yaw * (Math.PI.toFloat() / 180.0f) - Math.PI.toFloat())
        val j = -MathHelper.cos(-pitch * (Math.PI.toFloat() / 180.0f))
        val k = MathHelper.sin(-pitch * (Math.PI.toFloat() / 180.0f))
        return Direction.getNearest(i * j, k, h * j).opposite.id
    }

    private fun schedule(world: ClientWorld) {
        val level = chunkPace()
        val room = (if (level == 0) maxInFlight else maxOf(1, maxInFlight * (4 - level) / 4)) - inFlight.get()
        if (level > 0) {
            // luka: a limit per second, because a limit per frame means nothing at thousands of frames a second
            val now = System.nanoTime()
            val rate = PACE_SECTIONS_PER_SECOND[level]
            paceTokens = minOf(paceTokens + (now - paceLast) * 1e-9 * rate, rate * 0.05)
            paceLast = now
            if (paceTokens < 1.0) return
        }
        val affordable = (budgetNanos() / snapshotNanos).toInt().coerceAtLeast(1)
        // luka (2026-12-04, report DJZRHJNP: a replay render at render distance 32 on Linux was killed for memory, exit 137):
        // at least 2 a frame keeps sections coming while the builders are busy, but at thousands of frames a second (a
        // replay render waiting for its terrain draws frames with nothing in them) that queued thousands of builds, each
        // holding a 430 KB native snapshot, outside Java's heap limit and never given back. Past twice the normal room,
        // nothing more is queued until the builders catch up.
        val floor = if (inFlight.get() < maxInFlight * 2) 2 else 0
        val wanted = minOf(maxOf(room, floor), affordable).coerceAtMost(SCHEDULE_ENTRIES)
        if (wanted <= 0) return
        var urgent = false
        val deadline = System.nanoTime() + budgetNanos()
        // empty sections (Snapshots.isEmpty) are finished on the spot and give their slot back, so a frame keeps taking
        // sections while they are empty: a replay render at render distance 32 is mostly empty sections, which used to
        // trickle in at 2 a frame
        val emptyDeadline = System.nanoTime() + maxOf(budgetNanos(), EMPTY_NANOS)
        var slots = wanted
        var rounds = 0
        while (slots > 0) {
            val count = Native.terrainSchedule(scheduled, if (level > 0) minOf(slots, paceTokens.toInt()) else slots)
            if (count == 0) break
            var empty = 0
            for (i in 0 until count) {
                val at = scheduled + i * 20L
                val x = Memory.getInt(at)
                val y = Memory.getInt(at + 4)
                val z = Memory.getInt(at + 8)
                val version = Memory.getInt(at + 12)
                val now = Memory.getInt(at + 16) != 0
                if (Snapshots.isEmpty(world, x, y, z)) {
                    // nothing to copy or mesh: finished here, no snapshot copy, no place in the build queue
                    runNow(SectionBuild(x, y, z, version, generation, Snapshots.fillEmpty(Native.terrainSnapshot(), world, x, y, z, version)))
                    urgent = true
                    empty++
                    continue
                }
                val started = System.nanoTime()
                if (!now && (i > 0 || rounds > 0) && started >= deadline) {
                    Native.terrainAbort(x, y, z, version)
                    continue
                }
                val snapshot = Native.terrainSnapshot()
                val build = SectionBuild(x, y, z, version, generation, Snapshots.fill(snapshot, world, x, y, z, version))
                snapshotNanos += ((System.nanoTime() - started) - snapshotNanos) * 0.1
                if (now) {
                    runNow(build)
                    urgent = true
                } else {
                    submit(build)
                }
            }
            if (level > 0) paceTokens -= count - empty
            slots = empty
            if (++rounds >= EMPTY_ROUNDS || System.nanoTime() >= emptyDeadline) break
        }
        if (urgent) accept()
    }

    private fun runNow(build: SectionBuild) {
        try {
            build.run()
            completed += build
        } catch (throwable: Throwable) {
            logger.error("Unable to build section {} {} {}", build.x, build.y, build.z, throwable)
            failed += build
        }
    }

    private fun submit(build: SectionBuild) {
        inFlight.incrementAndGet()
        executor.execute {
            try {
                build.run()
                completed += build
            } catch (throwable: Throwable) {
                logger.error("Unable to build section {} {} {}", build.x, build.y, build.z, throwable)
                failed += build
            } finally {
                inFlight.decrementAndGet()
            }
        }
    }

    @JvmStatic
    fun accept() {
        var built = 0
        while (true) {
            val build = completed.poll() ?: break
            if (build.generation != generation) continue
            built++
            val key = key(build.x, build.y, build.z)
            PistonGhosts.built(key, build.created)
            build.missing?.let { createMissingBlockEntities(it) }
            if (build.blockEntities.isEmpty()) blockEntities.remove(key) else blockEntities[key] = build.blockEntities
            val previous = globalBlockEntities[key] ?: emptyList()
            if (previous.isNotEmpty() || build.globalBlockEntities.isNotEmpty()) {
                val added = build.globalBlockEntities.filter { it !in previous }
                val removed = previous.filter { it !in build.globalBlockEntities }
                renderer?.updateGlobalBlockEntities(removed, added)
                if (build.globalBlockEntities.isEmpty()) globalBlockEntities.remove(key) else globalBlockEntities[key] = build.globalBlockEntities
            }
        }
        while (true) {
            val build = failed.poll() ?: break
            if (build.generation == generation) Native.terrainAbort(build.x, build.y, build.z, build.version)
        }
        RenderChunk.updateCounter += built
        builtTotal += built
        Native.terrainUpload(UPLOAD_BUDGET, budgetNanos())
    }

    /** luka: without this a chest replaced in the same moment, or one no packet ever announced, stays invisible until something else rebuilds its chunk. */
    private fun createMissingBlockEntities(positions: List<BlockPos>) {
        val world = Minecraft.getInstance().world ?: return
        var drawn: BlockPos? = null
        for (pos in positions) {
            val entity = world.getBlockEntity(pos) ?: continue
            if (BlockEntityRenderDispatcher.INSTANCE.getRenderer<BlockEntity>(entity) != null) drawn = pos
        }
        if (drawn != null) world.notifyRegionChanged(drawn, drawn)
    }

    @JvmStatic
    fun sortTranslucent() {
        Native.terrainSort(TRANSLUCENT_SORTS)
    }

    @JvmStatic
    fun visibleCount(): Int = Native.terrainVisibleCount()

    @JvmStatic
    fun visibleAddress(): Long = Native.terrainVisibleAddress()

    @JvmStatic
    fun blockEntities(x: Int, y: Int, z: Int): List<BlockEntity>? = blockEntities[key(x, y, z)]

    /** luka (2026-12-03): how many sections have block entities to draw (see [collectBlockEntitySections]). */
    @JvmStatic
    fun blockEntitySectionCount(): Int = blockEntities.size

    /**
     * luka (2026-12-03, owner's profile 213248: at distance 20 the per-frame pass looked every visible section up in this
     * map, 5.6 % of the game thread, for 15 block entities): the sections that have block entities, as x, y, z into
     * [coords] and their lists into [lists]; returns how many (at most lists.size).
     */
    @JvmStatic
    fun collectBlockEntitySections(coords: IntArray, lists: Array<List<BlockEntity>?>): Int {
        var n = 0
        blockEntities.forEachEntry { key, list ->
            if (n < lists.size) {
                coords[n * 3] = ((key shr 26).toInt() shl 10) shr 10
                coords[n * 3 + 1] = (key and 15).toInt()
                coords[n * 3 + 2] = (((key shr 4) and 0x3FFFFF).toInt() shl 10) shr 10
                lists[n] = list
                n++
            }
        }
        return n
    }

    @JvmStatic
    fun debug(): String = Native.terrainDebug()
}
