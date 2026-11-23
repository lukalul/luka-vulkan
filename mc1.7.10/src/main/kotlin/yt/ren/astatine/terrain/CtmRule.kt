package yt.ren.astatine.terrain

import net.minecraft.block.Block
import net.minecraft.block.material.Material
import net.minecraft.client.render.texture.Sprite
import net.minecraft.world.WorldView

/** The tile methods this renderer draws. [tiles] is the least number of tiles a rule of this method needs. */
internal enum class CtmMethod(val tiles: Int, val sidesOnly: Boolean, val directional: Boolean) {
    FULL(47, false, true),
    HORIZONTAL(4, true, true),
    VERTICAL(4, true, true),
    HORIZONTAL_VERTICAL(7, true, true),
    VERTICAL_HORIZONTAL(7, true, true),
    TOP(1, true, true),
    RANDOM(1, false, false),
    REPEAT(1, false, false),
    FIXED(1, false, false),
}

internal enum class CtmConnect { BLOCK, TILE, MATERIAL }

internal enum class CtmSymmetry { NONE, OPPOSITE, ALL }

/**
 * One usable rule after the atlas was stitched. Nothing in here changes after [ConnectedTextures.bake] published it,
 * so terrain worker threads may read it freely.
 *
 * Face numbers are vanilla's: 0 bottom, 1 top, 2 north (-z), 3 south (+z), 4 west (-x), 5 east (+x).
 */
internal class CtmRule(
    val name: String,
    val method: CtmMethod,
    val connect: CtmConnect,
    private val faces: Int,
    /** Metadata values the rule accepts as a bit mask, -1 for any. Block rules carry their own mask per block. */
    val metas: Int,
    /** Tile sprites by tile number; null where the tile is `<skip>`/`<default>` or its image did not load. */
    private val tiles: Array<Sprite?>,
    private val cumulative: IntArray,
    private val total: Int,
    private val symmetry: CtmSymmetry,
    private val width: Int,
    private val height: Int,
    /** Inclusive y spans as pairs (from, to), or null for any height. */
    private val heights: IntArray?,
    private val biomes: BooleanArray?,
    private val innerSeams: Boolean,
    /** For block rules that also name textures: the face must currently show one of these. */
    val limit: Array<Sprite>?,
    private val salt: Int,
) {
    fun covers(face: Int): Boolean = faces and (1 shl face) != 0 && (!method.sidesOnly || face >= 2)

    /** Height and biome filters. */
    fun placed(world: WorldView, x: Int, y: Int, z: Int): Boolean {
        val spans = heights
        if (spans != null) {
            var inside = false
            var i = 0
            while (i < spans.size) {
                if (y >= spans[i] && y <= spans[i + 1]) {
                    inside = true
                    break
                }
                i += 2
            }
            if (!inside) return false
        }
        val allowed = biomes
        if (allowed != null) {
            val biome = world.getBiome(x, z) ?: return false
            val id = biome.id
            if (id < 0 || id >= allowed.size || !allowed[id]) return false
        }
        return true
    }

    fun limits(current: Sprite): Boolean {
        val list = limit ?: return true
        for (sprite in list) if (sprite === current) return true
        return false
    }

    /**
     * The tile this rule shows on one face, or null when it has nothing to say there (no neighbour above for `top`,
     * a turned face for the directional methods, a skipped tile), so the next rule gets the face.
     */
    fun pick(block: Block, meta: Int, world: WorldView, x: Int, y: Int, z: Int, face: Int, original: Sprite, rotated: Boolean): Sprite? {
        if (rotated && method.directional) return null
        val index = when (method) {
            CtmMethod.FULL -> LAYOUT[around(block, meta, world, x, y, z, face, original)].toInt()
            CtmMethod.HORIZONTAL -> sideways(block, meta, world, x, y, z, face, original, 0)
            CtmMethod.VERTICAL -> upright(block, meta, world, x, y, z, face, original, 0)
            CtmMethod.HORIZONTAL_VERTICAL -> {
                val first = sideways(block, meta, world, x, y, z, face, original, 0)
                if (first != 3) first else upright(block, meta, world, x, y, z, face, original, 4)
            }
            CtmMethod.VERTICAL_HORIZONTAL -> {
                val first = upright(block, meta, world, x, y, z, face, original, 0)
                if (first != 3) first else sideways(block, meta, world, x, y, z, face, original, 4)
            }
            CtmMethod.TOP -> if (joins(block, meta, world, x, y + 1, z, face, original)) 0 else -1
            CtmMethod.RANDOM -> roll(x, y, z, face)
            CtmMethod.REPEAT -> grid(x, y, z, face)
            CtmMethod.FIXED -> 0
        }
        if (index < 0 || index >= tiles.size) return null
        return tiles[index]
    }

    /** Whether the block at the given position counts as joined to the face's block, seen through [face]. */
    private fun joins(block: Block, meta: Int, world: WorldView, nx: Int, ny: Int, nz: Int, face: Int, original: Sprite): Boolean {
        val other = world.getBlock(nx, ny, nz) ?: return false
        val alike = when (connect) {
            CtmConnect.BLOCK -> other === block && (world.getBlockMetadata(nx, ny, nz) and 15) == meta
            CtmConnect.MATERIAL -> {
                val material = other.getMaterial()
                material !== Material.AIR && material === block.getMaterial()
            }
            CtmConnect.TILE -> other.getMaterial() !== Material.AIR && other.getSprite(world, nx, ny, nz, face) === original
        }
        if (!alike) return false
        if (innerSeams) return true
        // The neighbour's own face on this side must be showing: vanilla asks with the position in front of it.
        return other.shouldRenderFace(world, nx + OUT_X[face], ny + OUT_Y[face], nz + OUT_Z[face], face)
    }

    private fun step(block: Block, meta: Int, world: WorldView, x: Int, y: Int, z: Int, face: Int, original: Sprite, right: Int, up: Int) =
        joins(
            block, meta, world,
            x + RIGHT_X[face] * right,
            y + UP_Y[face] * up,
            z + RIGHT_Z[face] * right + UP_Z[face] * up,
            face, original,
        )

    private fun around(block: Block, meta: Int, world: WorldView, x: Int, y: Int, z: Int, face: Int, original: Sprite): Int {
        var mask = 0
        if (step(block, meta, world, x, y, z, face, original, 0, 1)) mask = mask or N_UP
        if (step(block, meta, world, x, y, z, face, original, 0, -1)) mask = mask or N_DOWN
        if (step(block, meta, world, x, y, z, face, original, -1, 0)) mask = mask or N_LEFT
        if (step(block, meta, world, x, y, z, face, original, 1, 0)) mask = mask or N_RIGHT
        if (has(mask, N_UP or N_LEFT) && step(block, meta, world, x, y, z, face, original, -1, 1)) mask = mask or N_UP_LEFT
        if (has(mask, N_UP or N_RIGHT) && step(block, meta, world, x, y, z, face, original, 1, 1)) mask = mask or N_UP_RIGHT
        if (has(mask, N_DOWN or N_LEFT) && step(block, meta, world, x, y, z, face, original, -1, -1)) mask = mask or N_DOWN_LEFT
        if (has(mask, N_DOWN or N_RIGHT) && step(block, meta, world, x, y, z, face, original, 1, -1)) mask = mask or N_DOWN_RIGHT
        return mask
    }

    /** Strip order: joined on the right only, both sides, left only, neither (then [base] onwards for a second pass). */
    private fun sideways(block: Block, meta: Int, world: WorldView, x: Int, y: Int, z: Int, face: Int, original: Sprite, base: Int): Int {
        val left = step(block, meta, world, x, y, z, face, original, -1, 0)
        val right = step(block, meta, world, x, y, z, face, original, 1, 0)
        return line(right, left, base)
    }

    /** Strip order: joined above only, both, below only, neither. */
    private fun upright(block: Block, meta: Int, world: WorldView, x: Int, y: Int, z: Int, face: Int, original: Sprite, base: Int): Int {
        val up = step(block, meta, world, x, y, z, face, original, 0, 1)
        val down = step(block, meta, world, x, y, z, face, original, 0, -1)
        return line(up, down, base)
    }

    private fun line(first: Boolean, second: Boolean, base: Int): Int = when {
        first && second -> base + 1
        first -> base
        second -> base + 2
        else -> 3
    }

    private fun roll(x: Int, y: Int, z: Int, face: Int): Int {
        if (total <= 0) return -1
        val side = when (symmetry) {
            CtmSymmetry.NONE -> face
            CtmSymmetry.OPPOSITE -> face shr 1
            CtmSymmetry.ALL -> 0
        }
        var seed = x.toLong() * -0x61C8864680B583EBL xor
            y.toLong() * -0x3D4D51C2D82B14B1L xor
            z.toLong() * 0x165667B19E3779F9L xor
            (side.toLong() shl 40) xor salt.toLong()
        seed = scramble(seed)
        val pick = ((seed ushr 1) % total).toInt()
        for (i in cumulative.indices) if (pick < cumulative[i]) return i
        return cumulative.size - 1
    }

    private fun grid(x: Int, y: Int, z: Int, face: Int): Int {
        val across = x * RIGHT_X[face] + z * RIGHT_Z[face]
        val down = -(y * UP_Y[face] + z * UP_Z[face])
        return Math.floorMod(down, height) * width + Math.floorMod(across, width)
    }

    companion object {
        // Face frames by vanilla face number. "Right" and "up" are the world steps along +u and -v of the texture as
        // vanilla 1.7.10 lays it on that face, so a tile always sits the way the block's own texture does.
        private val RIGHT_X = intArrayOf(1, 1, -1, 1, 0, 0)
        private val RIGHT_Z = intArrayOf(0, 0, 0, 0, 1, -1)
        private val UP_Y = intArrayOf(0, 0, 1, 1, 1, 1)
        private val UP_Z = intArrayOf(-1, -1, 0, 0, 0, 0)
        private val OUT_X = intArrayOf(0, 0, 0, 0, -1, 1)
        private val OUT_Y = intArrayOf(-1, 1, 0, 0, 0, 0)
        private val OUT_Z = intArrayOf(0, 0, -1, 1, 0, 0)

        private const val N_UP = 1
        private const val N_DOWN = 2
        private const val N_LEFT = 4
        private const val N_RIGHT = 8
        private const val N_UP_LEFT = 16
        private const val N_UP_RIGHT = 32
        private const val N_DOWN_LEFT = 64
        private const val N_DOWN_RIGHT = 128

        /** The neighbour pattern each of the 47 template tiles stands for, in tile order (same table as on 1.8.9). */
        private val TEMPLATE = intArrayOf(
            0, 8, 12, 4, 10, 6, 11, 14, 47, 143, 95, 63,
            2, 138, 206, 70, 9, 5, 13, 7, 31, 79, 207, 175,
            3, 171, 255, 87, 139, 78, 43, 142, 127, 191, 111, 159,
            1, 41, 61, 21, 45, 23, 29, 71, 223, 239, 15,
        )

        /** Any 8-bit neighbour mask to its tile: a corner only counts when both edges beside it are joined. */
        private val LAYOUT = ByteArray(256).also { table ->
            val byPattern = IntArray(256) { -1 }
            for (tile in TEMPLATE.indices) byPattern[TEMPLATE[tile]] = tile
            for (mask in 0 until 256) {
                var pattern = mask and 15
                if (has(mask, N_UP or N_LEFT)) pattern = pattern or (mask and N_UP_LEFT)
                if (has(mask, N_UP or N_RIGHT)) pattern = pattern or (mask and N_UP_RIGHT)
                if (has(mask, N_DOWN or N_LEFT)) pattern = pattern or (mask and N_DOWN_LEFT)
                if (has(mask, N_DOWN or N_RIGHT)) pattern = pattern or (mask and N_DOWN_RIGHT)
                table[mask] = byPattern[pattern].toByte()
            }
        }

        private fun has(mask: Int, bits: Int): Boolean = mask and bits == bits

        private fun scramble(value: Long): Long {
            var v = value
            v = (v xor (v ushr 31)) * 0x7FB5D329728EA185L
            v = (v xor (v ushr 27)) * -0x7EF6A1C9C1EB4F6DL
            return v xor (v ushr 33)
        }
    }
}

/** What a block's slot holds: its rules in priority order, with the metadata mask that applies to this block. */
internal class CtmBlockRules(val rules: Array<CtmRule>, val metas: IntArray)

/** What a texture's slot holds: the texture rules naming it, in priority order. */
internal class CtmTextureRules(val rules: Array<CtmRule>)
