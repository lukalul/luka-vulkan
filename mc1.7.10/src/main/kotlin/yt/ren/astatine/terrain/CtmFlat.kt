package yt.ren.astatine.terrain

import net.minecraft.block.Block
import net.minecraft.block.LadderBlock
import net.minecraft.block.PaneBlock
import net.minecraft.client.render.texture.Sprite
import net.minecraft.world.WorldView
import kotlin.math.abs

/**
 * luka: connected and varied textures for the blocks 1.7.10 draws with a texture it asks for without a position: glass
 * panes, iron bars, plants, ladders, vines, rails and lily pads. The block renderer draws them as always; afterwards the
 * finished quads that show the block's own texture get the tile's part of the atlas instead.
 *
 * A pane's texture lies on the world's x or z axis and is the same picture from both sides, so each of its two sheets
 * takes the tile of the face whose texture runs the same way.
 */
object CtmFlat {
    private const val INTS = 8
    private const val QUAD = INTS * 4
    private const val EDGE = 1e-4f

    @JvmStatic
    fun apply(block: Block, world: WorldView, x: Int, y: Int, z: Int, vertices: IntArray, from: Int, to: Int) {
        val meta = world.getBlockMetadata(x, y, z) and 15
        val original = block.getSprite(0, meta) ?: return
        if (!ConnectedTextures.covers(block, original)) return
        val pane = block is PaneBlock
        val still = if (block is LadderBlock && meta in 2..5) meta else 2
        val uMin = original.uMin
        val vMin = original.vMin
        val uSize = original.uMax - uMin
        val vSize = original.vMax - vMin
        if (uSize == 0f || vSize == 0f) return
        val tiles = arrayOfNulls<Sprite>(6)
        var at = from
        while (at + QUAD <= to) {
            val face = if (pane) paneFace(vertices, at) else still
            if (face >= 0 && shows(vertices, at, original)) {
                val tile = tiles[face]
                    ?: ConnectedTextures.sprite(block, world, x, y, z, face, original, false).also { tiles[face] = it }
                if (tile !== original) {
                    for (corner in 0 until 4) {
                        val u = at + corner * INTS + 3
                        val across = (Float.fromBits(vertices[u]) - uMin) / uSize
                        val down = (Float.fromBits(vertices[u + 1]) - vMin) / vSize
                        vertices[u] = (tile.uMin + across * (tile.uMax - tile.uMin)).toRawBits()
                        vertices[u + 1] = (tile.vMin + down * (tile.vMax - tile.vMin)).toRawBits()
                    }
                }
            }
            at += QUAD
        }
    }

    /** The quad's texture coordinates all lie in the sprite: a pane's narrow edges have a texture of their own. */
    private fun shows(vertices: IntArray, at: Int, sprite: Sprite): Boolean {
        for (corner in 0 until 4) {
            val u = Float.fromBits(vertices[at + corner * INTS + 3])
            val v = Float.fromBits(vertices[at + corner * INTS + 4])
            if (u < sprite.uMin - EDGE || u > sprite.uMax + EDGE || v < sprite.vMin - EDGE || v > sprite.vMax + EDGE) return false
        }
        return true
    }

    /** The face whose texture runs as it does on this sheet of a pane (3 or 2 along x, 4 or 5 along z), -1 for an edge. */
    private fun paneFace(vertices: IntArray, at: Int): Int {
        val x = span(vertices, at, 0)
        val y = span(vertices, at, 1)
        val z = span(vertices, at, 2)
        if (y < 0.5f) return -1
        if (x > 0.3f && z < 0.01f) return if (rises(vertices, at, 0)) 3 else 2
        if (z > 0.3f && x < 0.01f) return if (rises(vertices, at, 2)) 4 else 5
        return -1
    }

    private fun span(vertices: IntArray, at: Int, axis: Int): Float {
        var low = Float.fromBits(vertices[at + axis])
        var high = low
        for (corner in 1 until 4) {
            val value = Float.fromBits(vertices[at + corner * INTS + axis])
            if (value < low) low = value
            if (value > high) high = value
        }
        return high - low
    }

    /** Whether u grows with the position on this axis. */
    private fun rises(vertices: IntArray, at: Int, axis: Int): Boolean {
        val place = Float.fromBits(vertices[at + axis])
        val u = Float.fromBits(vertices[at + 3])
        for (corner in 1 until 4) {
            val other = Float.fromBits(vertices[at + corner * INTS + axis])
            if (abs(other - place) > 0.3f) return (Float.fromBits(vertices[at + corner * INTS + 3]) - u) * (other - place) > 0f
        }
        return true
    }
}
