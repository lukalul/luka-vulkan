package yt.ren.astatine.terrain

import net.minecraft.block.Block
import net.minecraft.block.material.Material
import net.minecraft.client.Minecraft
import net.minecraft.client.render.texture.Sprite
import net.minecraft.client.render.texture.TextureAtlas
import net.minecraft.client.resource.Identifier
import net.minecraft.world.WorldView
import net.minecraft.world.biome.Biome
import org.apache.logging.log4j.LogManager
import java.util.IdentityHashMap

/**
 * Connected and varied block textures for 1.7.10 from resource pack rule files (`mcpatcher/ctm`, `optifine/ctm`),
 * written from OptiFine's public description of the format.
 *
 * 1.7.10 has no block models, so the swap happens where vanilla's block renderer asks a block for the texture of one
 * face at a world position: [sprite] gets vanilla's answer and may hand back a tile sprite instead, and the block
 * renderer then draws the tile with its own texture coordinates.
 *
 * Per block-atlas stitch: [register] (before) reads the packs and adds the tile images to the atlas under their own
 * sprite names, [resource] (during) tells the atlas where those images are, [bake] (after) looks up the stitched
 * sprites, blocks and biomes and hangs the rules on the blocks and textures they belong to ([CtmSlot]).
 */
object ConnectedTextures {
    private val log = LogManager.getLogger("Astatine/ConnectedTextures")

    /** True only while at least one rule is attached. Cleared first in [register], set last in [bake]. */
    @JvmField
    @Volatile
    var loaded = false

    /** Runtime switch for tests: false skips every lookup without a reload. Call [refresh] after changing it. */
    @JvmField
    @Volatile
    var enabled = true

    private const val MAX_RULES_PER_FACE = 4

    /** Read in [register], used up in [bake]. */
    private class Pending(val sources: List<CtmSource>, val packTiles: Boolean)

    private var pending: Pending? = null
    @Volatile
    private var pathsAsked = false
    /** Sprite names this class put into the atlas's sprite list, taken out again at the next stitch. */
    private var addedSprites: List<String> = emptyList()
    /** Blocks and textures that hold rules, emptied at the next stitch. */
    private var holders: List<CtmSlot> = emptyList()

    // ---------------------------------------------------------------- stitch

    @JvmStatic
    fun register(atlas: TextureAtlas, sourcedSprites: MutableMap<Any?, Any?>) {
        loaded = false
        pending = null
        pathsAsked = false
        for (holder in holders) holder.`astatine$setCtm`(null)
        holders = emptyList()
        for (name in addedSprites) sourcedSprites.remove(name)
        addedSprites = emptyList()
        if (System.getProperty("luka.connectedTextures", "true").equals("false", ignoreCase = true)) return
        try {
            val files = CtmPacks.read(log)
            if (files.rules.isEmpty()) return
            val manager = Minecraft.getInstance().resourceManager
            val exists = { png: String ->
                if (png in files.images) {
                    true
                } else if (CtmPacks.ROOTS.any { png.startsWith(it) }) {
                    false
                } else {
                    try {
                        manager.getResource(Identifier("minecraft", png)).asStream().close()
                        true
                    } catch (_: Exception) {
                        false
                    }
                }
            }
            val sources = ArrayList<CtmSource>()
            var skipped = 0
            for ((path, bytes) in files.rules) {
                val result = try {
                    CtmParser.parse(path, bytes, exists)
                } catch (exception: Exception) {
                    log.warn("Connected textures could not read {}: {}", path, exception.toString())
                    skipped++
                    continue
                }
                val source = result.source
                if (source == null) {
                    skipped++
                    if (result.warn) log.warn("Connected textures skipped {}: {}", path, result.skipped)
                } else {
                    sources += source
                }
            }
            val added = ArrayList<String>()
            addedSprites = added // filled as it goes, so a failure half way still takes them out next time
            for (source in sources) {
                for (ref in source.tiles) {
                    val name = when (ref) {
                        is CtmTileRef.Pack -> CtmParser.spriteName(ref)
                        // A texture only a pack has under textures/blocks: the atlas does not know it yet.
                        // (Names with slashes are refused by the atlas; such a tile simply stays unusable.)
                        is CtmTileRef.Vanilla -> if (sourcedSprites.containsKey(ref.name) || ref.name.contains('/')) null else ref.name
                        CtmTileRef.Skip -> null
                    } ?: continue
                    if (sourcedSprites.containsKey(name)) continue
                    atlas.registerSprite(name)
                    added += name
                }
            }
            pending = Pending(sources, sources.any { s -> s.tiles.any { it is CtmTileRef.Pack } })
            log.info("Connected textures: {} rules usable, {} tiles added, {} files skipped", sources.size, added.size, skipped)
        } catch (throwable: Throwable) {
            log.warn("Connected textures off for this stitch: reading the packs failed", throwable)
            pending = null
        }
    }

    /** The image file for one of this class's tile sprite names (level 0 `<path>.png`, level n `<path>.<n>.png`). */
    @JvmStatic
    fun resource(id: Identifier, mipmap: Int): Identifier? {
        if (id.namespace != CtmParser.NAMESPACE) return null
        pathsAsked = true
        val path = CtmParser.pathOf(id.path)
        return Identifier("minecraft", if (mipmap == 0) "$path.png" else "$path.$mipmap.png")
    }

    @JvmStatic
    fun bake(atlas: TextureAtlas, sourcedSprites: MutableMap<Any?, Any?>) {
        val work = pending ?: return
        pending = null
        if (work.packTiles && !pathsAsked) {
            log.warn("Connected textures off for this stitch: the atlas did not ask for the tile image paths (another mod handles them)")
            return
        }
        try {
            attach(atlas, work.sources)
        } catch (throwable: Throwable) {
            log.warn("Connected textures off for this stitch: attaching the rules failed", throwable)
            for (holder in holders) holder.`astatine$setCtm`(null)
            holders = emptyList()
            loaded = false
        }
    }

    private fun attach(atlas: TextureAtlas, sources: List<CtmSource>) {
        val missing = atlas.getSprite(CtmParser.NAMESPACE + ":\u0000none")
        fun stitched(name: String): Sprite? = atlas.getSprite(name)?.takeIf { it !== missing }

        val biomeIds = HashMap<String, Int>()
        for (biome in Biome.getAll()) {
            if (biome == null) continue
            val name = biome.name ?: continue
            biomeIds.putIfAbsent(normalize(name), biome.id)
        }

        val ordered = sources.sortedWith(compareByDescending<CtmSource> { it.weight }.thenBy { it.fileName }.thenBy { it.path })
        val byBlock = IdentityHashMap<Block, ArrayList<Pair<CtmRule, Int>>>()
        val byTexture = IdentityHashMap<Sprite, ArrayList<CtmRule>>()
        var dropped = 0
        for (source in ordered) {
            val tiles = arrayOfNulls<Sprite>(source.tiles.size)
            var usable = 0
            for (i in tiles.indices) {
                tiles[i] = when (val ref = source.tiles[i]) {
                    CtmTileRef.Skip -> null
                    is CtmTileRef.Vanilla -> stitched(ref.name)
                    is CtmTileRef.Pack -> stitched(CtmParser.spriteName(ref))
                }
                if (tiles[i] != null) usable++
            }
            if (usable == 0) {
                dropped++
                continue
            }
            val textures = source.textures.mapNotNull { stitched(it) }
            if (source.textures.isNotEmpty() && textures.isEmpty()) {
                dropped++
                continue
            }
            val blocks = if (source.byBlock) source.blockWords.mapNotNull { blockOf(it, source.metas) } else emptyList()
            if (source.byBlock && blocks.isEmpty()) {
                dropped++
                continue
            }
            val rule = build(source, tiles, if (source.byBlock && textures.isNotEmpty()) textures.toTypedArray() else null, biomeIds)
            if (source.byBlock) {
                for ((block, metas) in blocks) byBlock.getOrPut(block) { ArrayList() } += rule to metas
            } else {
                for (texture in textures) {
                    val list = byTexture.getOrPut(texture) { ArrayList() }
                    if (list.none { it === rule }) list += rule
                }
            }
        }

        val attached = ArrayList<CtmSlot>()
        for ((block, list) in byBlock) {
            val slot = (block as Any) as? CtmSlot ?: continue
            slot.`astatine$setCtm`(CtmBlockRules(Array(list.size) { list[it].first }, IntArray(list.size) { list[it].second }))
            attached += slot
        }
        var textureCount = 0
        for ((texture, list) in byTexture) {
            val slot = (texture as Any) as? CtmSlot ?: continue
            slot.`astatine$setCtm`(CtmTextureRules(list.toTypedArray()))
            attached += slot
            textureCount++
        }
        holders = attached
        log.info(
            "Connected textures: rules attached to {} blocks and {} textures ({} rules without a usable tile, block or texture)",
            attached.size - textureCount, textureCount, dropped,
        )
        loaded = attached.isNotEmpty()
    }

    private fun build(source: CtmSource, tiles: Array<Sprite?>, limit: Array<Sprite>?, biomeIds: Map<String, Int>): CtmRule {
        val cumulative = IntArray(source.weights.size)
        var total = 0
        for (i in cumulative.indices) {
            // An unusable tile is never picked.
            if (tiles[i] != null || source.method != CtmMethod.RANDOM) total += source.weights[i]
            cumulative[i] = total
        }
        var biomes: BooleanArray? = null
        if (source.biomeWords.isNotEmpty()) {
            val allowed = BooleanArray(256)
            for (word in source.biomeWords) {
                val id = word.toIntOrNull() ?: biomeIds[normalize(word.substringAfter(':'))] ?: continue
                if (id in allowed.indices) allowed[id] = true
            }
            biomes = allowed
        }
        return CtmRule(
            name = source.path,
            method = source.method,
            connect = source.connect,
            faces = source.faces,
            metas = source.metas,
            tiles = tiles,
            cumulative = cumulative,
            total = total,
            symmetry = source.symmetry,
            width = source.width,
            height = source.height,
            heights = source.heights,
            biomes = biomes,
            innerSeams = source.innerSeams,
            limit = limit,
            salt = source.path.hashCode(),
        )
    }

    /** A `matchBlocks` word (`20`, `glass`, `minecraft:glass`, `95:14`, `stained_glass:1,3-5`) to a block and its mask. */
    private fun blockOf(word: String, ruleMetas: Int): Pair<Block, Int>? {
        val parts = word.split(':')
        var name = parts[0]
        var rest = 1
        if (parts.size > 1 && name.any { !it.isDigit() } && parts[1].isNotEmpty() && !parts[1][0].isDigit() && !parts[1].contains('=')) {
            name = parts[0] + ":" + parts[1]
            rest = 2
        }
        val block = if (name.isNotEmpty() && name.all { it.isDigit() }) {
            Block.byId(name.toInt())
        } else {
            val key = if (name.contains(':')) name else "minecraft:$name"
            if (Block.REGISTRY.containsKey(key)) Block.REGISTRY.get(key) as? Block else null
        } ?: return null
        if (block.getMaterial() === Material.AIR) return null
        var metas = -1
        for (i in rest until parts.size) {
            val part = parts[i]
            if (part.contains('=')) continue // block-state syntax has no meaning on 1.7.10
            val bits = CtmParser.metaMask(part.split(','))
            metas = if (metas == -1) bits else metas or bits
        }
        return block to (if (metas == -1) ruleMetas else metas)
    }

    private fun normalize(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    // ---------------------------------------------------------------- per face

    /** Whether any rule names this block or this texture. */
    fun covers(block: Block, original: Sprite): Boolean =
        ((block as Any) as? CtmSlot)?.`astatine$ctm`() is CtmBlockRules || ((original as Any) as? CtmSlot)?.`astatine$ctm`() is CtmTextureRules

    /**
     * The sprite to draw on one face. Runs on the game thread and on terrain workers; reads only what [bake] published.
     * Neighbour reads are never wrapped in a catch: a worker's section copy throws when read past its border, and the
     * worker handles that by building the section on the game thread.
     */
    @JvmStatic
    fun sprite(block: Block, world: WorldView, x: Int, y: Int, z: Int, face: Int, original: Sprite, rotated: Boolean): Sprite {
        val blockRules = ((block as Any) as? CtmSlot)?.`astatine$ctm`() as? CtmBlockRules
        val textureRules = ((original as Any) as? CtmSlot)?.`astatine$ctm`() as? CtmTextureRules
        if (blockRules == null && textureRules == null) return original
        val meta = world.getBlockMetadata(x, y, z) and 15

        var first: CtmRule? = null
        var result: Sprite? = null
        if (blockRules != null) {
            val rules = blockRules.rules
            for (i in rules.indices) {
                val rule = rules[i]
                val metas = blockRules.metas[i]
                if (metas != -1 && metas and (1 shl meta) == 0) continue
                if (!rule.covers(face) || !rule.limits(original) || !rule.placed(world, x, y, z)) continue
                val tile = rule.pick(block, meta, world, x, y, z, face, original, rotated) ?: continue
                first = rule
                result = tile
                break
            }
        }
        if (result == null && textureRules != null) {
            for (rule in textureRules.rules) {
                if (!usable(rule, meta, face, world, x, y, z)) continue
                val tile = rule.pick(block, meta, world, x, y, z, face, original, rotated) ?: continue
                first = rule
                result = tile
                break
            }
        }
        if (result == null) return original

        // The winning tile may itself be named by texture rules; neighbours are still compared to the original.
        var second: CtmRule? = null
        var third: CtmRule? = null
        var count = 1
        while (count < MAX_RULES_PER_FACE) {
            val next = ((result as Any) as? CtmSlot)?.`astatine$ctm`() as? CtmTextureRules ?: break
            var found: Sprite? = null
            var winner: CtmRule? = null
            for (rule in next.rules) {
                if (rule === first || rule === second || rule === third) continue
                if (!usable(rule, meta, face, world, x, y, z)) continue
                val tile = rule.pick(block, meta, world, x, y, z, face, original, rotated) ?: continue
                found = tile
                winner = rule
                break
            }
            if (found == null) break
            when (count) {
                1 -> second = winner
                2 -> third = winner
            }
            result = found
            count++
        }
        return result!!
    }

    private fun usable(rule: CtmRule, meta: Int, face: Int, world: WorldView, x: Int, y: Int, z: Int): Boolean {
        val metas = rule.metas
        if (metas != -1 && metas and (1 shl meta) == 0) return false
        return rule.covers(face) && rule.placed(world, x, y, z)
    }

    /** Rebuilds every loaded section, for example after [enabled] changed. Game thread. */
    @JvmStatic
    fun refresh() {
        Minecraft.getInstance()?.worldRenderer?.reload()
    }
}
