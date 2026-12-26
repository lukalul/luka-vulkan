package yt.ren.astatine.render.geometry

import net.minecraft.client.render.model.block.BakedModel
import net.minecraft.client.render.model.block.BakedQuad
import net.minecraft.client.render.texture.TextureAtlas
import net.minecraft.client.render.texture.TextureAtlasSprite
import net.minecraft.client.render.vertex.BufferBuilder
import net.minecraft.item.ItemStack
import net.minecraft.util.math.Direction
import org.lwjgl.opengl.GL11
import yt.ren.astatine.mixin.texture.TextureAtlasAccessor
import yt.ren.astatine.render.DrawState
import yt.ren.astatine.render.GL
import yt.ren.astatine.shaderpack.PbrTextures
import yt.ren.astatine.shaderpack.Shaderpacks
import java.util.IdentityHashMap

/**
 * Item models as permanent GPU meshes, so a held item is drawn by reference instead of copying its vertices every frame.
 * One mesh per (model, colour). Game thread only.
 */
object ItemMeshes {
    /** ASTATINE_ITEM_MESHES=off goes back to drawing items as immediate geometry, for comparisons. */
    @JvmField
    val ENABLED: Boolean = System.getenv("ASTATINE_ITEM_MESHES") != "off"

    const val NONE = 0L

    private const val PLAIN = 0x7FFFFFFE00000000L

    private const val MAX_MESHES = 2048

    /** The meshes of one model: keys and meshes side by side, found by a short scan (no boxed keys). */
    private class Entry(val tinted: Boolean) {
        var keys = LongArray(2)
        var meshes = LongArray(2)
        var size = 0

        /** Whether no pixel of the model is half-transparent: 1 yes, 0 no, -1 not looked at yet. */
        var solid = -1
    }

    /** Set while the world's entities are drawn. */
    @JvmField
    var entityPass = false

    private const val CELL = 16

    /** The atlas in cells of 16 pixels: true where a texture with half-transparent pixels lies. */
    private var seeThrough: BooleanArray? = null

    /** The same cells: true where a texture has any pixel that is not fully solid. */
    private var holes: BooleanArray? = null
    private var cellsAcross = 0
    private var cellsDown = 0

    private val entries = IdentityHashMap<BakedModel, Entry>()
    private var count = 0

    /** The model asked for last: [key] and [find] ask for the same one back to back for every item drawn. */
    private var lastModel: BakedModel? = null
    private var lastEntry: Entry? = null

    @JvmField
    val builder = BufferBuilder(1 shl 18)

    private fun entry(model: BakedModel): Entry {
        val last = lastEntry
        if (model === lastModel && last != null) return last
        val entry = entries.getOrPut(model) {
            val tinted = Direction.entries.any { face -> model.getQuads(face).any { it.hasTint() } } || model.quads.any { it.hasTint() }
            Entry(tinted)
        }
        lastModel = model
        lastEntry = entry
        return entry
    }

    /**
     * What makes this draw's vertices different from another draw of the same model. Generated item models mark every
     * layer as tinted even when the item has no colour, so the colours are asked for instead of assumed.
     */
    @JvmStatic
    fun key(model: BakedModel, color: Int, stack: ItemStack?): Long {
        if (color != -1 || stack == null || !entry(model).tinted) return PLAIN or (color.toLong() and 0xFFFFFFFFL)
        val item = stack.item
        return (item.getColorTint(stack, 0).toLong() shl 32) or (item.getColorTint(stack, 1).toLong() and 0xFFFFFFFFL)
    }

    /** The mesh for this model and key, or [NONE] if it has not been built. */
    @JvmStatic
    fun find(model: BakedModel, key: Long): Long {
        val entry = entry(model)
        val keys = entry.keys
        for (i in 0 until entry.size) if (keys[i] == key) return entry.meshes[i]
        return NONE
    }

    @JvmStatic
    fun store(model: BakedModel, key: Long, mesh: Long) {
        if (count >= MAX_MESHES) clear()
        val entry = entry(model)
        for (i in 0 until entry.size) {
            if (entry.keys[i] == key) {
                GL.releaseMesh(entry.meshes[i])
                entry.meshes[i] = mesh
                return
            }
        }
        if (entry.size == entry.keys.size) {
            entry.keys = entry.keys.copyOf(entry.size * 2)
            entry.meshes = entry.meshes.copyOf(entry.size * 2)
        }
        entry.keys[entry.size] = key
        entry.meshes[entry.size] = mesh
        entry.size++
        count++
    }

    /** Whether the usual blending is on (by the texture's alpha), which leaves a pixel with full alpha as it is. */
    @JvmStatic
    fun blendsPlainly(): Boolean = DrawState.blend() && GL.blendValue(0) == GL11.GL_SRC_ALPHA && GL.blendValue(1) == GL11.GL_ONE_MINUS_SRC_ALPHA &&
        !Shaderpacks.isWorldActive()

    /** Whether every pixel the model can show is either solid or not there at all. */
    @JvmStatic
    fun solid(model: BakedModel): Boolean {
        val entry = entry(model)
        if (entry.solid < 0) entry.solid = if (looksSolid(model)) 1 else 0
        return entry.solid == 1
    }

    private fun looksSolid(model: BakedModel): Boolean {
        val cells = seeThrough ?: return false
        fun solid(quads: List<BakedQuad>) = quads.all { quad ->
            val data = quad.vertices
            var u = 0f
            var v = 0f
            for (corner in 0 until 4) {
                u += Float.fromBits(data[corner * 7 + 4])
                v += Float.fromBits(data[corner * 7 + 5])
            }
            val x = (u / 4 * cellsAcross).toInt()
            val y = (v / 4 * cellsDown).toInt()
            x in 0 until cellsAcross && y in 0 until cellsDown && !cells[y * cellsAcross + x]
        }
        return Direction.entries.all { solid(model.getQuads(it)) } && solid(model.quads)
    }

    /** Whether every pixel this face shows is fully solid. */
    @JvmStatic
    fun full(quad: BakedQuad): Boolean {
        val cells = holes ?: return false
        val data = quad.vertices
        var lowU = 1f; var highU = 0f; var lowV = 1f; var highV = 0f
        for (corner in 0 until 4) {
            val u = Float.fromBits(data[corner * 7 + 4])
            val v = Float.fromBits(data[corner * 7 + 5])
            lowU = minOf(lowU, u); highU = maxOf(highU, u); lowV = minOf(lowV, v); highV = maxOf(highV, v)
        }
        // a hair inside: the edge of a texture is also the edge of its neighbour
        val inset = 0.01f
        val left = (lowU * cellsAcross + inset).toInt(); val right = (highU * cellsAcross - inset).toInt()
        val top = (lowV * cellsDown + inset).toInt(); val bottom = (highV * cellsDown - inset).toInt()
        if (left < 0 || top < 0 || right >= cellsAcross || bottom >= cellsDown) return false
        for (y in top..bottom) for (x in left..right) if (cells[y * cellsAcross + x]) return false
        return true
    }

    /** Reads which textures have half-transparent pixels. Right after the atlas is stitched: mods throw the pictures away later. */
    @JvmStatic
    fun readAtlas(atlas: TextureAtlas) {
        val sprites = (atlas as TextureAtlasAccessor).`astatine$stitchedSprites`().values
        val any = sprites.firstOrNull { it.uMax > it.uMin && it.vMax > it.vMin } ?: return
        cellsAcross = Math.round(any.width / (any.uMax - any.uMin) / CELL)
        cellsDown = Math.round(any.height / (any.vMax - any.vMin) / CELL)
        val cells = BooleanArray(cellsAcross * cellsDown)
        val open = BooleanArray(cells.size) { true }
        for (sprite in sprites) {
            // no picture data to look at counts as half-transparent
            var partly = sprite.frameCount == 0
            for (i in 0 until sprite.frameCount) partly = partly || sprite.getFrame(i)[0].any { (it ushr 24) in 1..254 }
            var full = sprite.frameCount > 0
            for (i in 0 until sprite.frameCount) full = full && sprite.getFrame(i)[0].all { (it ushr 24) == 255 }
            for (y in sprite.y / CELL..(sprite.y + sprite.height - 1) / CELL) for (x in sprite.x / CELL..(sprite.x + sprite.width - 1) / CELL) {
                if (x !in 0 until cellsAcross || y !in 0 until cellsDown) continue
                if (partly) cells[y * cellsAcross + x] = true
                if (full) open[y * cellsAcross + x] = false
            }
        }
        seeThrough = cells
        holes = open
    }

    /** Pictures were exchanged where they lie on the atlas (the Pack Maker does that); called while their pixels are at hand. */
    @JvmStatic
    fun picturesChanged(atlas: TextureAtlas, sprites: List<TextureAtlasSprite>) {
        val cells = seeThrough
        val open = holes
        if (cells != null) for (sprite in sprites) {
            val partly = sprite.frameCount == 0 || (0 until sprite.frameCount).any { i -> sprite.getFrame(i)[0].any { (it ushr 24) in 1..254 } }
            val full = sprite.frameCount > 0 && (0 until sprite.frameCount).all { i -> sprite.getFrame(i)[0].all { (it ushr 24) == 255 } }
            for (y in sprite.y / CELL..(sprite.y + sprite.height - 1) / CELL) for (x in sprite.x / CELL..(sprite.x + sprite.width - 1) / CELL) {
                if (x !in 0 until cellsAcross || y !in 0 until cellsDown) continue
                cells[y * cellsAcross + x] = partly
                if (open != null) open[y * cellsAcross + x] = !full
            }
        }
        for (entry in entries.values) entry.solid = -1
        PbrTextures.onStitched(atlas)
    }

    /** Models are rebuilt on a resource reload, so the old meshes can never be reached again. */
    @JvmStatic
    fun clear() {
        for (entry in entries.values) for (i in 0 until entry.size) GL.releaseMesh(entry.meshes[i])
        entries.clear()
        seeThrough = null
        holes = null
        count = 0
        lastModel = null
        lastEntry = null
    }
}
