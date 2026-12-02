package yt.ren.astatine.terrain

import net.minecraft.block.state.BlockState
import net.minecraft.client.Minecraft
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher
import net.minecraft.client.render.platform.GlStateManager
import net.minecraft.client.render.platform.Lighting
import net.minecraft.client.render.texture.TextureAtlas
import net.minecraft.client.render.vertex.DefaultVertexFormat
import net.minecraft.client.render.vertex.Tesselator
import net.minecraft.util.math.BlockPos
import net.minecraft.world.World

/**
 * luka (2026-12-01, owner: "there's a tiny period where the piston disappears"). A piston's moving block is drawn by its
 * block entity until the move ends; then the entity goes and the block is set, but the block only shows once its section
 * has been rebuilt, which happens on a build thread unless the section is next to the camera. In between nothing was drawn.
 * The finished block is now drawn here, the same way the moving one was, until a build of its section that was snapshotted
 * after the change has been accepted (or a second has passed, or the block there changed again).
 */
object PistonGhosts {
    private class Ghost(val pos: BlockPos, val state: BlockState, val time: Long, val section: Long)

    private val ghosts = ArrayList<Ghost>()
    private const val KEEP_NANOS = 1_000_000_000L
    private const val LIMIT = 512

    /** The moving block at [pos] has just been set as a normal block. */
    @JvmStatic
    fun finished(world: World?, pos: BlockPos) {
        if (world == null || !world.isClient) return
        val state = world.getBlockState(pos)
        // only blocks drawn from a model with the chunk; air, liquids and block entity blocks need nothing
        if (state.block.renderType != 3) return
        ghosts.removeIf { it.pos == pos }
        if (ghosts.size >= LIMIT) return
        ghosts += Ghost(pos, state, System.nanoTime(), TerrainRenderer.key(pos.x shr 4, pos.y shr 4, pos.z shr 4))
    }

    /** A build of a section was accepted; [created] is when its snapshot was taken. */
    @JvmStatic
    fun built(section: Long, created: Long) {
        if (ghosts.isEmpty()) return
        ghosts.removeIf { it.section == section && it.time < created }
    }

    @JvmStatic
    fun clear() = ghosts.clear()

    /** Draws the blocks still waiting for their section, in the block entity pass. */
    @JvmStatic
    fun render() {
        if (ghosts.isEmpty()) return
        val minecraft = Minecraft.getInstance()
        val world = minecraft.world ?: run { ghosts.clear(); return }
        val now = System.nanoTime()
        ghosts.removeIf { now - it.time > KEEP_NANOS || world.getBlockState(it.pos) !== it.state }
        if (ghosts.isEmpty()) return
        val tesselator = Tesselator.getInstance()
        val buffer = tesselator.buffer
        minecraft.textureManager.bind(TextureAtlas.BLOCKS_LOCATION)
        Lighting.turnOff()
        GlStateManager.blendFunc(770, 771)
        GlStateManager.enableBlend()
        GlStateManager.disableCull()
        GlStateManager.shadeModel(if (Minecraft.isAmbientOcclusionEnabled()) 7425 else 7424)
        buffer.begin(7, DefaultVertexFormat.BLOCK)
        buffer.offset(-BlockEntityRenderDispatcher.offsetX, -BlockEntityRenderDispatcher.offsetY, -BlockEntityRenderDispatcher.offsetZ)
        val blocks = minecraft.blockRenderDispatcher
        for (ghost in ghosts) {
            blocks.modelRenderer.render(world, blocks.getModel(ghost.state, world, ghost.pos), ghost.state, ghost.pos, buffer, true)
        }
        buffer.offset(0.0, 0.0, 0.0)
        tesselator.end()
        GlStateManager.shadeModel(7424)
        GlStateManager.enableCull()
        GlStateManager.disableBlend()
        Lighting.turnOn()
    }
}
