package yt.ren.astatine.terrain

import net.minecraft.block.Blocks
import net.minecraft.block.entity.BlockEntity
import net.minecraft.block.entity.SignBlockEntity
import net.minecraft.client.Minecraft
import net.minecraft.client.render.TextRenderer
import net.minecraft.client.render.model.Box
import net.minecraft.client.render.model.ModelPart
import net.minecraft.client.render.model.Polygon
import net.minecraft.client.render.model.block.entity.SignModel
import net.minecraft.client.render.texture.TextureAtlas
import net.minecraft.client.render.texture.TextureAtlasSprite
import net.minecraft.client.render.vertex.Tesselator
import net.minecraft.client.resource.Identifier
import net.minecraft.client.resource.metadata.AnimationMetadata
import yt.ren.astatine.shaderpack.Shaderpacks
import java.awt.image.BufferedImage
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * luka (2026-12-02, owner: "bake signs with text ... and rendering that as a block"; 1.8.9 does this in
 * BakedBlockEntities.signText). A sign, board and words, is written into its section's cutout mesh while the section is
 * captured (as SkullBake does for skulls), placed exactly as 1.7.10's sign renderer places them (board scale 2/3, text
 * 1/60 of that per font pixel, 0.07 out). The sign image and the game's font image join the block atlas under luka_sign:
 * names. Only text the plain font draws the same way every frame: printable ASCII, colours, bold, italic, and a measured
 * width equal to the font's own (a mod changing text as it is drawn shows up there). Anything else, and the sign being
 * edited, stays with the sign renderer (which then uses the far-away LOD, SignRendererLodMixin). New text from the
 * server rebuilds the section (SignUpdateRebuildMixin). ASTATINE_BAKE_SIGNS=off turns it off; never with a shader pack.
 */
object SignBake {
    private const val NAMESPACE = "luka_sign"
    private const val BOARD = "textures/entity/sign"
    private const val FONT = "textures/font/ascii"
    private const val SCALE = 0.0625
    private const val SIZE = 2.0 / 3.0
    private const val TEXT_SCALE = 0.016666668 * SIZE

    private val enabled: Boolean = !"off".equals(System.getenv("ASTATINE_BAKE_SIGNS"), ignoreCase = true) &&
        !"off".equals(System.getenv("ASTATINE_BAKE_BLOCK_ENTITIES"), ignoreCase = true)

    /** Board quads per variant (0..15 standing rotation, 16..19 wall metadata 2..5): per quad 4 x (x, y, z, u, v), shade. */
    @Volatile private var boards: Array<FloatArray>? = null
    @Volatile private var font: PaddedSprite? = null
    @Volatile private var textTransforms: Array<Transform> = emptyArray()

    @JvmStatic
    fun active(): Boolean = enabled && yt.ren.astatine.compat.RigFlags.BAKE_SIGNS && boards != null && font != null && !Shaderpacks.isActive()

    private class PaddedSprite(name: String) : TextureAtlasSprite(name) {
        @JvmField var uScale = 1.0f
        @JvmField var vScale = 1.0f

        override fun load(images: Array<BufferedImage?>, metadata: AnimationMetadata?, anisotropic: Boolean) {
            val source = images[0]!!
            val side = max(source.width, source.height)
            uScale = source.width.toFloat() / side
            vScale = source.height.toFloat() / side
            if (source.width != source.height) {
                val square = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
                val graphics = square.createGraphics()
                graphics.drawImage(source, 0, 0, null)
                graphics.dispose()
                images[0] = square
            }
            for (level in 1 until images.size) images[level] = null
            super.load(images, null, anisotropic)
        }
    }

    @JvmStatic
    fun register(sourcedSprites: MutableMap<Any?, Any?>) {
        if (!enabled) return
        for (path in arrayOf(BOARD, FONT)) sourcedSprites.putIfAbsent("$NAMESPACE:$path", PaddedSprite("$NAMESPACE:$path"))
    }

    /** The image file behind a luka_sign: sprite name. */
    @JvmStatic
    fun resource(id: Identifier, mipmap: Int): Identifier? {
        if (id.namespace != NAMESPACE) return null
        return Identifier("minecraft", if (mipmap == 0) "${id.path}.png" else "${id.path}.$mipmap.png")
    }

    /** After a stitch: the board in every placement with this stitch's texture coordinates. */
    @JvmStatic
    fun bake(atlas: TextureAtlas) {
        if (!enabled) return
        try {
            val board = atlas.getSprite("$NAMESPACE:$BOARD") as? PaddedSprite ?: return
            val glyphs = atlas.getSprite("$NAMESPACE:$FONT") as? PaddedSprite ?: return
            val model = SignModel()
            boards = Array(20) { variant ->
                val base = placement(variant)
                val parts = if (variant < 16) listOf(model.board, model.pole) else listOf(model.board)
                quads(parts, board, base.copy().scale(SIZE, -SIZE, -SIZE))
            }
            textTransforms = Array(20) { variant ->
                placement(variant).translate(0.0, 0.5 * SIZE, 0.07 * SIZE).scale(TEXT_SCALE, -TEXT_SCALE, TEXT_SCALE)
            }
            font = glyphs
        } catch (error: Throwable) {
            boards = null
            org.apache.logging.log4j.LogManager.getLogger("Astatine/Terrain").warn("Sign baking off: {}", error.toString())
        }
    }

    /** As the sign renderer: to the block's centre at 0.75 x 2/3 up, turned; wall signs moved onto the wall. */
    private fun placement(variant: Int): Transform {
        val angle = if (variant < 16) variant * 360f / 16f else when (variant - 16 + 2) { 2 -> 180f; 4 -> 90f; 5 -> -90f; else -> 0f }
        val t = Transform().translate(0.5, 0.75 * SIZE, 0.5).rotateY(-angle)
        if (variant >= 16) t.translate(0.0, -0.3125, -0.4375)
        return t
    }

    private fun variant(entity: SignBlockEntity, block: Any?, metadata: Int): Int =
        if (block === Blocks.STANDING_SIGN) metadata and 15 else 16 + ((metadata and 7) - 2).coerceIn(0, 3)

    /** True when this block entity is a sign baking could take (the caller then calls [emit]). */
    @JvmStatic
    fun bakes(entity: BlockEntity?): Boolean {
        if (entity !is SignBlockEntity || !active()) return false
        val screen = Minecraft.getInstance().screen
        return screen !is net.minecraft.client.gui.screen.game.SignEditScreen
    }

    /**
     * Writes the sign at (x, y, z) into the Tesselator (cutout layer selected by the caller) and returns true, or writes
     * nothing and returns false when its text has to stay with the sign renderer.
     */
    @JvmStatic
    fun emit(tesselator: Tesselator, entity: SignBlockEntity, block: Any?, metadata: Int, x: Int, y: Int, z: Int, light: Int): Boolean {
        val table = boards ?: return false
        val sprite = font ?: return false
        val transforms = textTransforms
        if (transforms.size != 20) return false
        val variant = variant(entity, block, metadata)
        val glyphs = ArrayList<Float>()
        if (!text(entity.lines, transforms[variant], sprite, glyphs)) return false
        tesselator.brightness(light)
        val data = table[variant]
        var at = 0
        while (at < data.size) {
            val shade = data[at + 20]
            tesselator.color(shade, shade, shade)
            for (corner in 0 until 4) {
                val v = at + corner * 5
                tesselator.vertex(x + data[v].toDouble(), y + data[v + 1].toDouble(), z + data[v + 2].toDouble(), data[v + 3].toDouble(), data[v + 4].toDouble())
            }
            at += 21
        }
        // glyphs: 4 x (x, y, z, u, v), then r, g, b
        at = 0
        while (at < glyphs.size) {
            tesselator.color(glyphs[at + 20], glyphs[at + 21], glyphs[at + 22])
            for (corner in 0 until 4) {
                val v = at + corner * 5
                tesselator.vertex(x + glyphs[v].toDouble(), y + glyphs[v + 1].toDouble(), z + glyphs[v + 2].toDouble(), glyphs[v + 3].toDouble(), glyphs[v + 4].toDouble())
            }
            at += 23
        }
        return true
    }

    // ---- text, as TextRenderer.draw with the plain font and no shadow ----

    private fun text(lines: Array<String?>?, t: Transform, sprite: PaddedSprite, out: MutableList<Float>): Boolean {
        if (lines == null || lines.size != 4) return false
        val renderer: TextRenderer = Minecraft.getInstance().textRenderer ?: return false
        if (renderer.unicode || renderer.isBidirectional) return false
        // the sign renderer gives the words a normal of length 1/96 (glNormal3f(0, 0, -f3)): no diffuse light reaches them,
        // only the ambient 0.4 (rig, 2026-12-02: red text came out 103/255 at every angle, the earlier lit guess 0.57-0.75)
        val shade = 0.4f
        // the side the words face (the transform's +z), to wind the glyph quads like the board's front
        val fx = t.m[2]; val fy = t.m[6]; val fz = t.m[10]
        for (line in 0 until 4) {
            val s = lines[line] ?: continue
            if (s.isEmpty()) continue
            val width = renderer.getWidth(s)
            if (!line(s, -width / 2, line * 10 - 20, width, renderer, sprite, t, fx, fy, fz, shade, out)) return false
        }
        return true
    }

    private fun line(s: String, x0: Int, y: Int, width: Int, renderer: TextRenderer, sprite: PaddedSprite, t: Transform,
                     fx: Double, fy: Double, fz: Double, shade: Float, out: MutableList<Float>): Boolean {
        var x = x0.toFloat()
        var color = 0
        var bold = false
        var italic = false
        var measured = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '§' && i + 1 < s.length) {
                val code = "0123456789abcdefklmnor".indexOf(s[i + 1].lowercaseChar())
                when {
                    code in 0..15 -> { color = formattingColor(code); bold = false; italic = false }
                    code == 17 -> bold = true
                    code == 20 -> italic = true
                    code == 21 -> { color = 0; bold = false; italic = false }
                    else -> return false // random, struck through, underlined, or unknown
                }
                i += 2
                continue
            }
            if (c.code !in 32..126) return false
            val advance = renderer.getWidth(c)
            if (advance < 0) return false
            if (c != ' ') {
                glyph(c.code, x, y.toFloat(), advance, italic, color, shade, sprite, t, fx, fy, fz, out)
                if (bold) glyph(c.code, x + 1f, y.toFloat(), advance, italic, color, shade, sprite, t, fx, fy, fz, out)
            }
            val step = advance + if (bold) 1 else 0
            x += step
            measured += step
            i++
        }
        return measured == width
    }

    private fun glyph(code: Int, x: Float, y: Float, advance: Int, italic: Boolean, rgb: Int, shade: Float, sprite: PaddedSprite,
                      t: Transform, fx: Double, fy: Double, fz: Double, out: MutableList<Float>) {
        val k = if (italic) 1f else 0f
        val f = advance - 0.01f
        val u0 = (code % 16 * 8) / 128f
        val v0 = (code / 16 * 8) / 128f
        val u1 = u0 + (f - 1f) / 128f
        val v1 = v0 + 7.99f / 128f
        val px = floatArrayOf(x + k, x - k, x + f - 1f - k, x + f - 1f + k)
        val py = floatArrayOf(y, y + 7.99f, y + 7.99f, y)
        val us = floatArrayOf(u0, u0, u1, u1)
        val vs = floatArrayOf(v0, v1, v1, v0)
        val gx = DoubleArray(4); val gy = DoubleArray(4); val gz = DoubleArray(4)
        for (n in 0 until 4) {
            gx[n] = t.x(px[n].toDouble(), py[n].toDouble(), 0.0)
            gy[n] = t.y(px[n].toDouble(), py[n].toDouble(), 0.0)
            gz[n] = t.z(px[n].toDouble(), py[n].toDouble(), 0.0)
        }
        // keep the quad turned to the front of the board ((1 - 0) x (2 - 0) is its outside)
        val ax = gx[1] - gx[0]; val ay = gy[1] - gy[0]; val az = gz[1] - gz[0]
        val bx = gx[2] - gx[0]; val by = gy[2] - gy[0]; val bz = gz[2] - gz[0]
        val flip = (ay * bz - az * by) * fx + (az * bx - ax * bz) * fy + (ax * by - ay * bx) * fz < 0
        val order = if (flip) intArrayOf(0, 3, 2, 1) else intArrayOf(0, 1, 2, 3)
        for (n in order) {
            out += gx[n].toFloat(); out += gy[n].toFloat(); out += gz[n].toFloat()
            out += sprite.uMin + (sprite.uMax - sprite.uMin) * us[n] * sprite.uScale
            out += sprite.vMin + (sprite.vMax - sprite.vMin) * vs[n] * sprite.vScale
        }
        out += (rgb shr 16 and 255) / 255f * shade
        out += (rgb shr 8 and 255) / 255f * shade
        out += (rgb and 255) / 255f * shade
    }

    /** Minecraft's sixteen text colours, as 0xRRGGBB. */
    private fun formattingColor(code: Int): Int {
        val dark = (code shr 3 and 1) * 85
        var r = (code shr 2 and 1) * 170 + dark
        val g = (code shr 1 and 1) * 170 + dark
        val b = (code and 1) * 170 + dark
        if (code == 6) r += 85
        return (r shl 16) or (g shl 8) or b
    }

    // ---- board geometry ----

    private fun faces(box: Box): Array<Polygon> {
        for (field in Box::class.java.declaredFields) {
            if (field.type.isArray && field.type.componentType == Polygon::class.java) {
                field.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                return field.get(box) as Array<Polygon>
            }
        }
        return emptyArray()
    }

    private fun quads(parts: List<ModelPart>, sprite: PaddedSprite, transform: Transform): FloatArray {
        val out = ArrayList<Float>()
        for (part in parts) {
            val placed = transform.copy().translate(part.x * SCALE, part.y * SCALE, part.z * SCALE)
            for (boxAny in part.boxes) {
                for (polygon in faces(boxAny as Box)) {
                    val px = DoubleArray(4); val py = DoubleArray(4); val pz = DoubleArray(4)
                    for (i in 0 until 4) {
                        val vertex = polygon.vertices[i]
                        val mx = vertex.pos.x * SCALE; val my = vertex.pos.y * SCALE; val mz = vertex.pos.z * SCALE
                        px[i] = placed.x(mx, my, mz); py[i] = placed.y(mx, my, mz); pz[i] = placed.z(mx, my, mz)
                        out += px[i].toFloat(); out += py[i].toFloat(); out += pz[i].toFloat()
                        out += sprite.uMin + (sprite.uMax - sprite.uMin) * vertex.u * sprite.uScale
                        out += sprite.vMin + (sprite.vMax - sprite.vMin) * vertex.v * sprite.vScale
                    }
                    val ax = px[1] - px[0]; val ay = py[1] - py[0]; val az = pz[1] - pz[0]
                    val bx = px[1] - px[2]; val by = py[1] - py[2]; val bz = pz[1] - pz[2]
                    var nx = by * az - bz * ay
                    var ny = bz * ax - bx * az
                    var nz = bx * ay - by * ax
                    val length = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6)
                    nx /= length; ny /= length; nz /= length
                    out += min(1.0, 0.4 + 0.6 * max(0.0, nx * L0[0] + ny * L0[1] + nz * L0[2]) + 0.6 * max(0.0, nx * L1[0] + ny * L1[1] + nz * L1[2])).toFloat()
                }
            }
        }
        return out.toFloatArray()
    }

    private val L0 = normalized(0.2, 1.0, -0.7)
    private val L1 = normalized(-0.2, 1.0, 0.7)

    private fun normalized(x: Double, y: Double, z: Double): DoubleArray {
        val length = sqrt(x * x + y * y + z * z)
        return doubleArrayOf(x / length, y / length, z / length)
    }

    /** Column-major 3x4 transform, composed the way the game's renderers compose theirs (as BakedBlockEntities on 1.8.9). */
    private class Transform {
        val m = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)

        fun translate(x: Double, y: Double, z: Double): Transform {
            m[3] += m[0] * x + m[1] * y + m[2] * z
            m[7] += m[4] * x + m[5] * y + m[6] * z
            m[11] += m[8] * x + m[9] * y + m[10] * z
            return this
        }

        fun scale(x: Double, y: Double, z: Double): Transform {
            for (row in 0..2) {
                m[row * 4] *= x
                m[row * 4 + 1] *= y
                m[row * 4 + 2] *= z
            }
            return this
        }

        fun rotateY(degrees: Float): Transform {
            val radians = Math.toRadians(degrees.toDouble())
            val c = cos(radians)
            val s = sin(radians)
            for (row in 0..2) {
                val a = m[row * 4]
                val b = m[row * 4 + 2]
                m[row * 4] = a * c - b * s
                m[row * 4 + 2] = a * s + b * c
            }
            return this
        }

        fun copy(): Transform = Transform().also { System.arraycopy(m, 0, it.m, 0, 12) }

        fun x(x: Double, y: Double, z: Double) = m[0] * x + m[1] * y + m[2] * z + m[3]
        fun y(x: Double, y: Double, z: Double) = m[4] * x + m[5] * y + m[6] * z + m[7]
        fun z(x: Double, y: Double, z: Double) = m[8] * x + m[9] * y + m[10] * z + m[11]
    }
}
