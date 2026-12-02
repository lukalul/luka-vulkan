package yt.ren.astatine.terrain

import net.minecraft.block.entity.BlockEntity
import net.minecraft.block.entity.SkullBlockEntity
import net.minecraft.client.render.model.Box
import net.minecraft.client.render.model.ModelPart
import net.minecraft.client.render.model.Polygon
import net.minecraft.client.render.model.block.entity.SkullModel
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
 * luka (2026-12-01, owner's lobby: skulls were 29 % of the block entities; 1.8.9 does this in BakedBlockEntities). Mob
 * skulls and owner-less player heads are written into their section's cutout mesh while it is captured, from the game's
 * own skull model, so they cost nothing per frame. Heads with an owner wear that player's skin and stay dynamic. The skull
 * textures join the block atlas under luka_skull: names, padded square (1.7.10 refuses non-square sprites).
 * ASTATINE_BAKE_BLOCK_ENTITIES=off turns this off, as on 1.8.9; never with a shader pack.
 */
object SkullBake {
    private const val NAMESPACE = "luka_skull"
    /** Types 0..4 as the game numbers them: skeleton, wither skeleton, zombie, player (Steve), creeper. */
    private val TEXTURES = arrayOf(
        "textures/entity/skeleton/skeleton", "textures/entity/skeleton/wither_skeleton", "textures/entity/zombie/zombie",
        "textures/entity/steve", "textures/entity/creeper/creeper"
    )
    private const val SCALE = 0.0625

    private val enabled: Boolean = !"off".equals(System.getenv("ASTATINE_BAKE_BLOCK_ENTITIES"), ignoreCase = true)

    /** quads[type][0..15 floor rotation, 16..19 wall metadata 2..5]: per quad 4 x (x, y, z, u, v) then the shade. */
    @Volatile private var quads: Array<Array<FloatArray>>? = null

    @JvmStatic
    fun active(): Boolean = enabled && yt.ren.astatine.compat.RigFlags.BAKE_SKULLS && quads != null && !Shaderpacks.isActive()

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
        for (path in TEXTURES) sourcedSprites.putIfAbsent("$NAMESPACE:$path", PaddedSprite("$NAMESPACE:$path"))
    }

    /** The image file behind a luka_skull: sprite name. */
    @JvmStatic
    fun resource(id: Identifier, mipmap: Int): Identifier? {
        if (id.namespace != NAMESPACE) return null
        return Identifier("minecraft", if (mipmap == 0) "${id.path}.png" else "${id.path}.$mipmap.png")
    }

    /** After a stitch: the skull models in every angle with this stitch's texture coordinates. */
    @JvmStatic
    fun bake(atlas: TextureAtlas) {
        if (!enabled) return
        try {
            val mob = SkullModel(0, 0, 64, 32)
            val human = SkullModel(0, 0, 64, 64)
            val table = Array(5) { type ->
                val sprite = atlas.getSprite("$NAMESPACE:${TEXTURES[type]}") as? PaddedSprite ?: return
                val part = if (type == 2) human.skull else mob.skull
                Array(20) { index ->
                    if (index < 16) model(part, sprite, 0.5, 0.0, 0.5, index * 360f / 16f)
                    else when (index - 16 + 2) {
                        2 -> model(part, sprite, 0.5, 0.25, 0.74, 0f)
                        3 -> model(part, sprite, 0.5, 0.25, 0.26, 180f)
                        4 -> model(part, sprite, 0.74, 0.25, 0.5, 270f)
                        else -> model(part, sprite, 0.26, 0.25, 0.5, 90f)
                    }
                }
            }
            quads = table
        } catch (error: Throwable) {
            quads = null
            org.apache.logging.log4j.LogManager.getLogger("Astatine/Terrain").warn("Skull baking off: {}", error.toString())
        }
    }

    /** True when this block entity is drawn as part of its section. */
    @JvmStatic
    fun bakes(entity: BlockEntity?): Boolean {
        if (entity !is SkullBlockEntity || !active()) return false
        val type = entity.type
        return type in 0..4 && !(type == 3 && entity.extraType != null)
    }

    /** Writes the skull at (x, y, z) into the Tesselator (cutout layer selected by the caller). */
    @JvmStatic
    fun emit(tesselator: Tesselator, entity: SkullBlockEntity, metadata: Int, x: Int, y: Int, z: Int, light: Int) {
        val table = quads ?: return
        val facing = metadata and 7
        val variant = if (facing == 1) entity.rotation and 15 else 16 + (facing - 2).coerceIn(0, 3)
        val data = table[entity.type][variant]
        tesselator.brightness(light)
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
    }

    // ---- geometry: as the skull renderer, moved to the spot, flipped (scale -1, -1, 1), turned by the angle ----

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

    private fun model(part: ModelPart, sprite: PaddedSprite, tx: Double, ty: Double, tz: Double, angle: Float): FloatArray {
        val radians = Math.toRadians(angle.toDouble())
        val c = cos(radians)
        val s = sin(radians)
        val out = ArrayList<Float>()
        for (boxAny in part.boxes) {
            val box = boxAny as Box
            for (polygon in faces(box)) {
                val px = DoubleArray(4)
                val py = DoubleArray(4)
                val pz = DoubleArray(4)
                for (i in 0 until 4) {
                    val vertex = polygon.vertices[i]
                    // part pivot is 0; turn about y, then flip x and y, then move
                    val mx = (vertex.pos.x + part.x) * SCALE
                    val my = (vertex.pos.y + part.y) * SCALE
                    val mz = (vertex.pos.z + part.z) * SCALE
                    val rx = mx * c + mz * s
                    val rz = -mx * s + mz * c
                    px[i] = tx - rx
                    py[i] = ty - my
                    pz[i] = tz + rz
                    out += px[i].toFloat()
                    out += py[i].toFloat()
                    out += pz[i].toFloat()
                    out += sprite.uMin + (sprite.uMax - sprite.uMin) * vertex.u * sprite.uScale
                    out += sprite.vMin + (sprite.vMax - sprite.vMin) * vertex.v * sprite.vScale
                }
                // the entity lights the game uses for block entities, as BakedBlockEntities on 1.8.9
                val ax = px[1] - px[0]; val ay = py[1] - py[0]; val az = pz[1] - pz[0]
                val bx = px[1] - px[2]; val by = py[1] - py[2]; val bz = pz[1] - pz[2]
                var nx = by * az - bz * ay
                var ny = bz * ax - bx * az
                var nz = bx * ay - by * ax
                val length = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6)
                nx /= length; ny /= length; nz /= length
                val shade = min(1.0, 0.4 + 0.6 * max(0.0, nx * L0[0] + ny * L0[1] + nz * L0[2]) + 0.6 * max(0.0, nx * L1[0] + ny * L1[1] + nz * L1[2]))
                out += shade.toFloat()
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
}
