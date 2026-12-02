package yt.ren.astatine.terrain

import net.minecraft.block.Block
import net.minecraft.client.Minecraft
import net.minecraft.client.render.block.BlockRenderer
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher
import net.minecraft.client.render.platform.Lighting
import net.minecraft.client.render.texture.TextureAtlas
import net.minecraft.client.render.vertex.Tesselator
import net.minecraft.world.World
import org.lwjgl.opengl.GL11

/**
 * luka (2026-12-01, owner: "there's a tiny period where the piston disappears"; 1.8.9 has the same class). A piston's
 * moving block is drawn by its block entity until the move ends; then the entity goes and the block is set, but it only
 * shows once its section is meshed again, which can be a frame or more later (budget, mesh workers, upload). The
 * finished block is drawn here, the way the moving one was, until 100 ms after its section was captured again after
 * the change (drawing it over the identical new mesh shows nothing), at most a second, or until the block changes.
 */
object PistonGhosts {
    private class Ghost(val x: Int, val y: Int, val z: Int, val block: Block, val metadata: Int, val time: Long, val section: Long) {
        var until = time + KEEP_NANOS
    }

    private val ghosts = ArrayList<Ghost>()
    private const val KEEP_NANOS = 1_000_000_000L
    private const val AFTER_BUILD_NANOS = 100_000_000L
    private const val LIMIT = 512
    private var renderer: BlockRenderer? = null
    private var rendererWorld: World? = null

    @JvmStatic
    fun finished(world: World?, x: Int, y: Int, z: Int) {
        if (world == null || !world.isMultiplayer) return
        val block = world.getBlock(x, y, z)
        // plain blocks only (cube, cross, stairs, ...): air, liquids and block entity blocks need nothing
        if (block.renderType < 0) return
        ghosts.removeIf { it.x == x && it.y == y && it.z == z }
        if (ghosts.size >= LIMIT) return
        ghosts += Ghost(x, y, z, block, world.getBlockMetadata(x, y, z), System.nanoTime(), TerrainRenderer.key(x shr 4, y shr 4, z shr 4))
    }

    /** A section was captured for meshing at [time]. */
    @JvmStatic
    fun captured(section: Long, time: Long) {
        if (ghosts.isEmpty()) return
        for (ghost in ghosts) {
            if (ghost.section == section && ghost.time < time) ghost.until = minOf(ghost.until, time + AFTER_BUILD_NANOS)
        }
    }

    @JvmStatic
    fun clear() = ghosts.clear()

    @JvmStatic
    fun render() {
        if (ghosts.isEmpty()) return
        val minecraft = Minecraft.getInstance()
        val world = minecraft.world ?: run { ghosts.clear(); return }
        val now = System.nanoTime()
        ghosts.removeIf { now > it.until || world.getBlock(it.x, it.y, it.z) !== it.block || world.getBlockMetadata(it.x, it.y, it.z) != it.metadata }
        if (ghosts.isEmpty()) return
        if (renderer == null || rendererWorld !== world) {
            renderer = BlockRenderer(world)
            rendererWorld = world
        }
        val blocks = renderer!!
        val tesselator = Tesselator.INSTANCE
        minecraft.textureManager.bind(TextureAtlas.BLOCKS_LOCATION)
        Lighting.turnOff()
        GL11.glBlendFunc(770, 771)
        GL11.glEnable(GL11.GL_BLEND)
        GL11.glDisable(GL11.GL_CULL_FACE)
        GL11.glShadeModel(if (Minecraft.isAmbientOcclusionEnabled()) GL11.GL_SMOOTH else GL11.GL_FLAT)
        tesselator.begin()
        tesselator.offset(-BlockEntityRenderDispatcher.offsetX, -BlockEntityRenderDispatcher.offsetY, -BlockEntityRenderDispatcher.offsetZ)
        for (ghost in ghosts) blocks.renderMovingBlock(ghost.block, ghost.x, ghost.y, ghost.z)
        tesselator.offset(0.0, 0.0, 0.0)
        tesselator.end()
        GL11.glShadeModel(GL11.GL_FLAT)
        GL11.glEnable(GL11.GL_CULL_FACE)
        GL11.glDisable(GL11.GL_BLEND)
        Lighting.turnOn()
    }
}
