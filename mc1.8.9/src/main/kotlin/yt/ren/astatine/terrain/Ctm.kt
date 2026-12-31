package yt.ren.astatine.terrain

import net.minecraft.block.Block
import net.minecraft.block.state.BlockState
import net.minecraft.block.state.property.StringSerializable
import net.minecraft.client.Minecraft
import net.minecraft.client.render.model.block.BakedModel
import net.minecraft.client.render.model.block.BakedQuad
import net.minecraft.client.render.model.block.WeightedBakedModel
import net.minecraft.client.render.texture.TextureAtlas
import net.minecraft.client.render.texture.TextureAtlasSprite
import net.minecraft.client.resource.manager.ResourceManager
import net.minecraft.client.resource.pack.ResourcePack
import net.minecraft.resource.Identifier
import net.minecraft.util.math.BlockPos
import net.minecraft.util.math.Direction
import net.minecraft.world.biome.Biome
import org.apache.logging.log4j.LogManager
import yt.ren.astatine.memory.Memory
import yt.ren.astatine.mixin.texture.TextureAtlasAccessor
import yt.ren.astatine.mixin.terrain.CustomResourcePackAccessor
import yt.ren.astatine.mixin.terrain.ModelEntryAccessor
import yt.ren.astatine.mixin.terrain.WeightedBakedModelAccessor
import java.io.File
import java.util.IdentityHashMap
import java.util.Properties
import java.util.TreeSet
import java.util.zip.ZipFile

/**
 * Connected and varied block textures driven by resource pack `ctm.properties` files.
 *
 * Three stages:
 *  1. [registerSprites] (atlas reload): finds every properties file under `mcpatcher/ctm` and `optifine/ctm` in the
 *     enabled packs, parses it into a [Recipe] and adds its tile images to the block atlas.
 *  2. [bake] (terrain table export): works out, for every block state and every quad face direction, which recipes
 *     apply and against which original sprite, and lays out the tile rectangles the native mesher reads
 *     (8 floats each: tile minU maxU minV maxV, then the replaced sprite's minU maxU minV maxV).
 *  3. [fill] (section build, worker threads): looks at the neighbours and writes one u16 per face (Direction id
 *     order) into the snapshot: 0 keeps the model's texture, n uses rectangle n - 1.
 *
 * Everything the worker threads touch after [bake] is immutable.
 */
object Ctm {
    private val log = LogManager.getLogger("Astatine/Ctm")

    private const val STATES = 65536
    private const val SKIP = -1
    private const val MAX_TILES = 32767 // the upper half of a face's number means a border, see BlockBorders

    private val ROOTS = arrayOf("mcpatcher/ctm/", "optifine/ctm/")

    // Face frames, by Direction id (down, up, north, south, west, east). "Right" and "up" are the world steps that
    // match +u and -v on a vanilla full-cube face, so tiles drawn through the face's own UVs line up with them.
    private val RIGHT_X = intArrayOf(1, 1, -1, 1, 0, 0)
    private val RIGHT_Y = intArrayOf(0, 0, 0, 0, 0, 0)
    private val RIGHT_Z = intArrayOf(0, 0, 0, 0, 1, -1)
    private val UP_X = intArrayOf(0, 0, 0, 0, 0, 0)
    private val UP_Y = intArrayOf(0, 0, 1, 1, 1, 1)
    private val UP_Z = intArrayOf(1, -1, 0, 0, 0, 0)
    private val OUT_X = intArrayOf(0, 0, 0, 0, -1, 1)
    private val OUT_Y = intArrayOf(-1, 1, 0, 0, 0, 0)
    private val OUT_Z = intArrayOf(0, 0, -1, 1, 0, 0)

    // Neighbour bits used to index the 47-tile layout.
    private const val N_UP = 1
    private const val N_DOWN = 2
    private const val N_LEFT = 4
    private const val N_RIGHT = 8
    private const val N_UP_LEFT = 16
    private const val N_UP_RIGHT = 32
    private const val N_DOWN_LEFT = 64
    private const val N_DOWN_RIGHT = 128

    /**
     * The neighbour pattern each of the 47 template tiles stands for, read off the published template image
     * (a border means "not connected" on that side, a corner notch means the diagonal is not connected).
     */
    private val TEMPLATE = intArrayOf(
        0, 8, 12, 4, 10, 6, 11, 14, 47, 143, 95, 63,
        2, 138, 206, 70, 9, 5, 13, 7, 31, 79, 207, 175,
        3, 171, 255, 87, 139, 78, 43, 142, 127, 191, 111, 159,
        1, 41, 61, 21, 45, 23, 29, 71, 223, 239, 15,
    )

    /** Any 8-bit neighbour mask to its template tile: diagonals only count when both sides next to them do. */
    private val FULL_LAYOUT = ByteArray(256).also { table ->
        val byPattern = IntArray(256) { -1 }
        for (tile in TEMPLATE.indices) byPattern[TEMPLATE[tile]] = tile
        for (mask in 0 until 256) {
            var pattern = mask and 15
            val up = mask and N_UP != 0
            val down = mask and N_DOWN != 0
            val left = mask and N_LEFT != 0
            val right = mask and N_RIGHT != 0
            if (up && left) pattern = pattern or (mask and N_UP_LEFT)
            if (up && right) pattern = pattern or (mask and N_UP_RIGHT)
            if (down && left) pattern = pattern or (mask and N_DOWN_LEFT)
            if (down && right) pattern = pattern or (mask and N_DOWN_RIGHT)
            table[mask] = byPattern[pattern].toByte()
        }
    }

    internal enum class Method(val tiles: Int, val sidesOnly: Boolean) {
        FULL(47, false),
        HORIZONTAL(4, true),
        VERTICAL(4, true),
        HORIZONTAL_VERTICAL(7, true),
        VERTICAL_HORIZONTAL(7, true),
        TOP(1, true),
        RANDOM(1, false),
        REPEAT(1, false),
        FIXED(1, false),
    }

    internal enum class Connect { BLOCK, TILE, STATE }

    internal enum class Symmetry { NONE, OPPOSITE, ALL }

    private sealed class Tile {
        object Default : Tile()
        object Skip : Tile()
        class Image(val sprite: Identifier) : Tile() {
            val spriteName: String = sprite.toString()
        }
    }

    private class BlockFilter(val block: Block, val metas: Int, val properties: Map<String, Set<String>>) {
        fun accepts(state: BlockState, raw: Int): Boolean {
            if (state.block !== block) return false
            if (metas != -1 && metas and (1 shl (raw and 15)) == 0) return false
            if (properties.isEmpty()) return true
            for ((name, wanted) in properties) {
                val entry = state.values().entries.firstOrNull { it.key.name.equals(name, ignoreCase = true) } ?: return false
                val value = entry.value
                val text = if (value is StringSerializable) value.serializedName else value.toString()
                if (text.lowercase() !in wanted) return false
            }
            return true
        }
    }

    /** One parsed properties file. */
    private class Recipe(
        val path: String,
        val fileName: String,
        val method: Method,
        val tiles: List<Tile>,
        val tileNames: List<String>,
        val blocks: List<BlockFilter>,
        /** The `metadata` values a rule for textures accepts as a bit mask, -1 for any. Rules for blocks carry theirs per block. */
        val metas: Int,
        val connect: Connect,
        val faces: Int,
        val weight: Int,
        val weights: IntArray,
        val randomLoops: Int,
        val symmetry: Symmetry,
        val linked: Boolean,
        val width: Int,
        val height: Int,
        val biomes: BooleanArray?,
        val heights: List<IntRange>?,
    ) {
        val byTile: Boolean get() = tileNames.isNotEmpty()

        fun covers(face: Int): Boolean = faces and (1 shl face) != 0 && (!method.sidesOnly || face >= 2)

        fun acceptsState(state: BlockState, raw: Int): Boolean =
            if (blocks.isEmpty()) metas == -1 || metas and (1 shl (raw and 15)) != 0 else blocks.any { it.accepts(state, raw) }
    }

    /** A recipe ready for the worker threads. */
    internal class Plan(
        val method: Method,
        val connect: Connect,
        val cumulative: IntArray,
        val total: Int,
        val randomLoops: Int,
        val symmetry: Symmetry,
        val linked: Boolean,
        val width: Int,
        val height: Int,
        val biomes: BooleanArray?,
        val heights: Array<IntRange>?,
        val salt: Int,
    ) {
        fun allowed(slice: WorldSlice, x: Int, y: Int, z: Int): Boolean {
            if (heights != null && heights.none { y in it }) return false
            if (biomes != null) {
                val id = slice.getBiome(BlockPos(x, y, z)).id
                if (id !in biomes.indices || !biomes[id]) return false
            }
            return true
        }
    }

    /** A plan applied against one original sprite. [tiles] holds rectangle index + 1, 0 for default, [SKIP]. */
    internal class Binding(val plan: Plan, val sprite: Int, val tiles: IntArray)

    /** Per-state data the neighbour checks read, shared by every entry of one bake. */
    internal class World(
        val blockOf: IntArray,
        private val spriteStart: IntArray,
        private val spriteIds: IntArray,
    ) {
        fun shows(raw: Int, face: Int, sprite: Int): Boolean {
            val at = raw * 6 + face
            for (i in spriteStart[at] until spriteStart[at + 1]) if (spriteIds[i] == sprite) return true
            return false
        }
    }

    class StateEntry internal constructor(
        private val block: Int,
        private val cube: Boolean,
        private val faces: Array<Array<Binding>?>,
        private val world: World,
    ) {
        internal fun write(slice: WorldSlice, raw: Int, x: Int, y: Int, z: Int, address: Long) {
            for (face in 0 until 6) {
                val bindings = faces[face]
                val tile = if (bindings == null) 0 else choose(slice, bindings, raw, face, x, y, z)
                Memory.putChar(address + face * 2L, tile.toChar())
            }
        }

        private fun choose(slice: WorldSlice, bindings: Array<Binding>, raw: Int, face: Int, x: Int, y: Int, z: Int): Int {
            for (binding in bindings) {
                val plan = binding.plan
                if (!plan.allowed(slice, x, y, z)) continue
                val index = when (plan.method) {
                    Method.FULL -> FULL_LAYOUT[around(slice, binding, raw, face, x, y, z)].toInt()
                    Method.HORIZONTAL -> sideways(slice, binding, raw, face, x, y, z, 0)
                    Method.VERTICAL -> upright(slice, binding, raw, face, x, y, z, 0)
                    Method.HORIZONTAL_VERTICAL -> sideways(slice, binding, raw, face, x, y, z, 0).let {
                        if (it != 3) it else upright(slice, binding, raw, face, x, y, z, 4)
                    }
                    Method.VERTICAL_HORIZONTAL -> upright(slice, binding, raw, face, x, y, z, 0).let {
                        if (it != 3) it else sideways(slice, binding, raw, face, x, y, z, 4)
                    }
                    Method.TOP -> if (joins(slice, binding, raw, face, x, y + 1, z)) 0 else -1
                    Method.RANDOM -> roll(slice, plan, face, x, y, z)
                    Method.REPEAT -> pattern(plan, face, x, y, z)
                    Method.FIXED -> 0
                }
                if (index < 0 || index >= binding.tiles.size) return 0
                val tile = binding.tiles[index]
                if (tile == SKIP) continue
                return tile
            }
            return 0
        }

        /** Same block (by the plan's rule) at the given position, and its face on this side is not buried. */
        private fun joins(slice: WorldSlice, binding: Binding, raw: Int, face: Int, x: Int, y: Int, z: Int): Boolean {
            if (!alike(binding, raw, face, slice.stateId(x, y, z))) return false
            if (!cube) return true
            return !alike(binding, raw, face, slice.stateId(x + OUT_X[face], y + OUT_Y[face], z + OUT_Z[face]))
        }

        private fun alike(binding: Binding, raw: Int, face: Int, other: Int): Boolean = when (binding.plan.connect) {
            Connect.BLOCK -> world.blockOf[other] == block
            Connect.STATE -> other == raw
            Connect.TILE -> world.shows(other, face, binding.sprite)
        }

        private fun step(slice: WorldSlice, binding: Binding, raw: Int, face: Int, x: Int, y: Int, z: Int, right: Int, up: Int) =
            joins(
                slice, binding, raw, face,
                x + RIGHT_X[face] * right + UP_X[face] * up,
                y + RIGHT_Y[face] * right + UP_Y[face] * up,
                z + RIGHT_Z[face] * right + UP_Z[face] * up,
            )

        private fun around(slice: WorldSlice, binding: Binding, raw: Int, face: Int, x: Int, y: Int, z: Int): Int {
            var mask = 0
            if (step(slice, binding, raw, face, x, y, z, 0, 1)) mask = mask or N_UP
            if (step(slice, binding, raw, face, x, y, z, 0, -1)) mask = mask or N_DOWN
            if (step(slice, binding, raw, face, x, y, z, -1, 0)) mask = mask or N_LEFT
            if (step(slice, binding, raw, face, x, y, z, 1, 0)) mask = mask or N_RIGHT
            if (both(mask, N_UP, N_LEFT) && step(slice, binding, raw, face, x, y, z, -1, 1)) mask = mask or N_UP_LEFT
            if (both(mask, N_UP, N_RIGHT) && step(slice, binding, raw, face, x, y, z, 1, 1)) mask = mask or N_UP_RIGHT
            if (both(mask, N_DOWN, N_LEFT) && step(slice, binding, raw, face, x, y, z, -1, -1)) mask = mask or N_DOWN_LEFT
            if (both(mask, N_DOWN, N_RIGHT) && step(slice, binding, raw, face, x, y, z, 1, -1)) mask = mask or N_DOWN_RIGHT
            return mask
        }

        /** Template order: right only, both, left only, neither (then [base] onwards for the second pass). */
        private fun sideways(slice: WorldSlice, binding: Binding, raw: Int, face: Int, x: Int, y: Int, z: Int, base: Int): Int {
            val left = step(slice, binding, raw, face, x, y, z, -1, 0)
            val right = step(slice, binding, raw, face, x, y, z, 1, 0)
            return line(right, left, base)
        }

        /** Template order: above only, both, below only, neither. */
        private fun upright(slice: WorldSlice, binding: Binding, raw: Int, face: Int, x: Int, y: Int, z: Int, base: Int): Int {
            val up = step(slice, binding, raw, face, x, y, z, 0, 1)
            val down = step(slice, binding, raw, face, x, y, z, 0, -1)
            return line(up, down, base)
        }

        private fun both(mask: Int, a: Int, b: Int): Boolean = mask and a != 0 && mask and b != 0

        private fun line(first: Boolean, second: Boolean, base: Int): Int = when {
            first && second -> base + 1
            first -> base
            second -> base + 2
            else -> 3
        }

        private fun roll(slice: WorldSlice, plan: Plan, face: Int, x: Int, y: Int, z: Int): Int {
            val side = when (plan.symmetry) {
                Symmetry.NONE -> face
                Symmetry.OPPOSITE -> face shr 1
                Symmetry.ALL -> 0
            }
            var baseY = y
            if (plan.linked) {
                var steps = 0
                while (steps < 15 && world.blockOf[slice.stateId(x, baseY - 1, z)] == block) {
                    baseY--
                    steps++
                }
            }
            var seed = x.toLong() * 0x9E3779B97F4A7C15UL.toLong() xor
                baseY.toLong() * 0xC2B2AE3D27D4EB4FUL.toLong() xor
                z.toLong() * 0x165667B19E3779F9L xor
                (side.toLong() shl 40) xor plan.salt.toLong()
            seed = scramble(seed)
            repeat(plan.randomLoops) { seed = scramble(seed + 0x632BE59BD9B4E019L) }
            if (plan.total <= 0) return 0
            val pick = ((seed ushr 1) % plan.total).toInt()
            val cumulative = plan.cumulative
            for (i in cumulative.indices) if (pick < cumulative[i]) return i
            return cumulative.size - 1
        }

        private fun pattern(plan: Plan, face: Int, x: Int, y: Int, z: Int): Int {
            var frame = face
            if (plan.symmetry != Symmetry.NONE && face and 1 == 1) frame = face - 1
            val across = x * RIGHT_X[frame] + y * RIGHT_Y[frame] + z * RIGHT_Z[frame]
            val down = -(x * UP_X[frame] + y * UP_Y[frame] + z * UP_Z[frame])
            return Math.floorMod(down, plan.height) * plan.width + Math.floorMod(across, plan.width)
        }
    }

    class Baked internal constructor(
        val states: Array<StateEntry?>,
        val actual: IdentityHashMap<BlockState, StateEntry>,
        val rects: FloatArray,
    )

    @Volatile
    private var recipes: List<Recipe> = emptyList()

    private fun scramble(value: Long): Long {
        var v = value
        v = (v xor (v ushr 31)) * 0x7FB5D329728EA185L
        v = (v xor (v ushr 27)) * -0x7EF6A1C9C1EB4F6DL
        return v xor (v ushr 33)
    }

    // ---------------------------------------------------------------- loading

    /** Rules read and worked out for an atlas that is not in use yet. */
    private class Ahead(val recipes: List<Recipe>, val baked: Baked)

    private var ahead: Ahead? = null

    /**
     * Reads the rules of the packs behind [manager] and works them out for [atlas], on any thread. [use] hands the result to
     * the next atlas reload and terrain table export. Found by name by mods that put an atlas together in the background.
     */
    @JvmStatic
    fun prepare(atlas: TextureAtlas, manager: ResourceManager, modelOf: java.util.function.Function<BlockState, BakedModel?>): Any {
        val rules = read(manager)
        val baked = bake(rules, atlas, { raw ->
            Block.STATE_REGISTRY.get(raw)?.let { if (it.block.renderType == 3) modelOf.apply(it) else null }
        }, { modelOf.apply(it) })
        return Ahead(rules, baked)
    }

    /** Client thread; null forgets what [prepare] gave. */
    @JvmStatic
    fun use(prepared: Any?) {
        ahead = prepared as? Ahead
    }

    private fun read(manager: ResourceManager): List<Recipe> =
        // Video Settings > Connected textures; off also keeps the tiles out of the block sheet
        if (System.getProperty("luka.connectedTextures") == "false") emptyList() else try {
            load(manager)
        } catch (throwable: Throwable) {
            log.warn("Could not read connected texture rules", throwable)
            emptyList()
        }

    @JvmStatic
    fun registerSprites(atlas: TextureAtlas, manager: ResourceManager) {
        val loaded = ahead?.recipes ?: read(manager)
        var images = 0
        for (recipe in loaded) {
            for (tile in recipe.tiles) {
                if (tile is Tile.Image) {
                    atlas.registerSprite(tile.sprite)
                    images++
                }
            }
        }
        recipes = loaded
        if (loaded.isNotEmpty()) log.info("Connected textures: {} rules, {} tile images", loaded.size, images)
    }

    private fun load(manager: ResourceManager): List<Recipe> {
        val result = ArrayList<Recipe>()
        for (path in findRuleFiles()) {
            val properties = Properties()
            try {
                manager.getResource(Identifier("minecraft", path)).asStream().use { properties.load(it) }
            } catch (_: Exception) {
                continue
            }
            try {
                parse(path, properties, manager)?.let { result += it }
            } catch (exception: Exception) {
                log.warn("Skipping connected texture rule {}: {}", path, exception.toString())
            }
        }
        return result
    }

    /** Every `.properties` path (relative to assets/minecraft) under the CTM roots of the enabled packs. */
    private fun findRuleFiles(): Set<String> {
        val found = TreeSet<String>()
        val minecraft = Minecraft.getInstance() ?: return found
        val packs = ArrayList<ResourcePack>()
        val repository = minecraft.resourcePacks ?: return found
        for (entry in repository.selectedPacks) {
            try {
                packs += entry.open()
            } catch (_: Exception) {
            }
        }
        repository.serverResourcePack?.let { packs += it }
        for (pack in packs) {
            val file = try {
                ((pack as Any) as? CustomResourcePackAccessor)?.astatineFile
            } catch (_: Exception) {
                null
            } ?: continue
            try {
                if (file.isDirectory) scanDirectory(file, found) else if (file.isFile) scanZip(file, found)
            } catch (exception: Exception) {
                log.warn("Could not list connected texture rules in {}: {}", file.name, exception.toString())
            }
        }
        return found
    }

    private fun scanZip(file: File, into: MutableSet<String>) {
        PackZips.open(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                accept(entry.name.replace('\\', '/'), into)
            }
        }
    }

    private fun scanDirectory(root: File, into: MutableSet<String>) {
        val assets = File(root, "assets/minecraft")
        for (base in ROOTS) {
            val start = File(assets, base)
            if (!start.isDirectory) continue
            start.walkTopDown().filter { it.isFile }.forEach {
                accept("assets/minecraft/" + it.relativeTo(assets).invariantSeparatorsPath, into)
            }
        }
    }

    private fun accept(name: String, into: MutableSet<String>) {
        val prefix = "assets/minecraft/"
        if (!name.startsWith(prefix) || !name.endsWith(".properties")) return
        val path = name.substring(prefix.length)
        if (ROOTS.any { path.startsWith(it) }) into += path
    }

    private fun parse(path: String, properties: Properties, manager: ResourceManager): Recipe? {
        fun text(key: String): String? = properties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }
        fun words(key: String): List<String> = text(key)?.split(Regex("[\\s,]+"))?.filter { it.isNotEmpty() } ?: emptyList()

        val directory = path.substringBeforeLast('/')
        val fileName = path.substringAfterLast('/')
        val stem = fileName.removeSuffix(".properties")

        val method = when (text("method")?.lowercase() ?: "ctm") {
            "ctm", "glass" -> Method.FULL
            "horizontal", "bookshelf" -> Method.HORIZONTAL
            "vertical" -> Method.VERTICAL
            "horizontal+vertical", "h+v" -> Method.HORIZONTAL_VERTICAL
            "vertical+horizontal", "v+h" -> Method.VERTICAL_HORIZONTAL
            "top", "sandstone" -> Method.TOP
            "random" -> Method.RANDOM
            "repeat", "pattern" -> Method.REPEAT
            "fixed", "static" -> Method.FIXED
            else -> return null // ctm_compact and the overlay methods are not supported
        }

        var tileNames = words("matchTiles")
        var blockNames = words("matchBlocks")
        if (tileNames.isEmpty() && blockNames.isEmpty()) {
            when {
                stem.startsWith("block_") -> blockNames = listOf(stem.removePrefix("block_"))
                stem.matches(Regex("block\\d+")) -> blockNames = listOf(stem.removePrefix("block"))
                else -> tileNames = listOf(stem)
            }
        }
        val metaWords = words("metadata")
        val metas = if (metaWords.isEmpty()) -1 else metaMask(metaWords)
        val blocks = blockNames.mapNotNull { blockFilter(it, metas) }
        val sprites = tileNames.map { spriteNameOf(it) }
        if (sprites.isEmpty() && blocks.isEmpty()) return null

        val tiles = ArrayList<Tile>()
        for (token in words("tiles")) tiles += tileTokens(token, directory) ?: return null
        for (tile in tiles) if (tile is Tile.Image && !exists(manager, tile.sprite)) return null

        val width = text("width")?.toIntOrNull() ?: 0
        val height = text("height")?.toIntOrNull() ?: 0
        val needed = if (method == Method.REPEAT) width * height else method.tiles
        if (method == Method.REPEAT && (width <= 0 || height <= 0)) return null
        if (tiles.size < needed) return null

        val connect = when (text("connect")?.lowercase()) {
            "block" -> Connect.BLOCK
            "tile" -> Connect.TILE
            "state" -> Connect.STATE
            else -> if (sprites.isNotEmpty()) Connect.TILE else Connect.BLOCK
        }

        var faces = 0
        val faceWords = words("faces")
        if (faceWords.isEmpty()) faces = 63
        for (word in faceWords) {
            faces = faces or when (word.lowercase()) {
                "bottom", "down" -> 1
                "top", "up" -> 2
                "north" -> 4
                "south" -> 8
                "west" -> 16
                "east" -> 32
                "sides" -> 60
                "all" -> 63
                else -> 0
            }
        }
        if (faces == 0) return null

        val weightWords = words("weights").map { it.toIntOrNull()?.coerceAtLeast(0) ?: 1 }
        val weights = IntArray(tiles.size) { weightWords.getOrElse(it) { 1 } }

        val symmetry = when (text("symmetry")?.lowercase()) {
            "opposite" -> Symmetry.OPPOSITE
            "all" -> Symmetry.ALL
            else -> Symmetry.NONE
        }

        return Recipe(
            path = path,
            fileName = fileName,
            method = method,
            tiles = tiles,
            tileNames = sprites,
            blocks = blocks,
            metas = metas,
            connect = connect,
            faces = faces,
            weight = text("weight")?.toIntOrNull() ?: 0,
            weights = weights,
            randomLoops = (text("randomLoops")?.toIntOrNull() ?: 0).coerceIn(0, 9),
            symmetry = symmetry,
            linked = text("linked").equals("true", ignoreCase = true),
            width = width,
            height = height,
            biomes = biomes(words("biomes")),
            heights = heights(words("heights"), text("minHeight")?.toIntOrNull(), text("maxHeight")?.toIntOrNull()),
        )
    }

    private fun exists(manager: ResourceManager, sprite: Identifier): Boolean {
        val file = if (sprite.path.startsWith("mcpatcher/") || sprite.path.startsWith("optifine/")) {
            Identifier(sprite.namespace, sprite.path + ".png")
        } else {
            Identifier(sprite.namespace, "textures/" + sprite.path + ".png")
        }
        return try {
            manager.getResource(file).asStream().close()
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Expands one `tiles` word. Null when the word names an image this renderer cannot load. */
    private fun tileTokens(token: String, directory: String): List<Tile>? {
        when (token) {
            "<skip>" -> return listOf(Tile.Skip)
            "<default>" -> return listOf(Tile.Default)
        }
        Regex("(\\d+)-(\\d+)").matchEntire(token)?.let { match ->
            val from = match.groupValues[1].toInt()
            val to = match.groupValues[2].toInt()
            if (to < from || to - from > 4096) return null
            return (from..to).map { image("minecraft", "$directory/$it") ?: return null }
        }
        var name = token.removeSuffix(".png")
        var namespace = "minecraft"
        if (name.contains(':')) {
            namespace = name.substringBefore(':')
            name = name.substringAfter(':')
        } else if (name.startsWith("~/")) {
            name = "optifine/" + name.removePrefix("~/")
        } else if (!name.contains('/')) {
            name = "$directory/$name"
        }
        return listOf(image(namespace, name) ?: return null)
    }

    private fun image(namespace: String, path: String): Tile.Image? = when {
        path.startsWith("textures/") -> Tile.Image(Identifier(namespace, path.removePrefix("textures/")))
        path.startsWith("mcpatcher/") || path.startsWith("optifine/") -> Tile.Image(Identifier(namespace, path))
        else -> null
    }

    /** `matchTiles` word to an atlas sprite name such as `minecraft:blocks/glass`. */
    private fun spriteNameOf(word: String): String {
        var name = word.removeSuffix(".png")
        var namespace = "minecraft"
        if (name.contains(':')) {
            namespace = name.substringBefore(':')
            name = name.substringAfter(':')
        }
        name = name.removePrefix("textures/")
        if (!name.contains('/')) name = "blocks/$name"
        return "$namespace:$name"
    }

    /** Metadata values and ranges (0-15) as a bit mask. */
    private fun metaMask(words: List<String>): Int {
        var bits = 0
        for (word in words) {
            val range = word.split('-')
            val from = range[0].trim().toIntOrNull() ?: continue
            val to = range.getOrNull(1)?.trim()?.toIntOrNull() ?: from
            for (m in from..to) if (m in 0..15) bits = bits or (1 shl m)
        }
        return bits
    }

    /** [ruleMetas] is the rule's own `metadata`, used by a word that names no values itself. */
    private fun blockFilter(word: String, ruleMetas: Int): BlockFilter? {
        val parts = word.split(':')
        var namespace = "minecraft"
        var name = parts[0]
        var rest = 1
        if (parts.size > 1 && !parts[1].contains('=') && parts[1].isNotEmpty() && !parts[1][0].isDigit() && !name.all { it.isDigit() }) {
            namespace = parts[0]
            name = parts[1]
            rest = 2
        }
        val block = if (name.isNotEmpty() && name.all { it.isDigit() }) {
            Block.byId(name.toInt())
        } else {
            val id = Identifier(namespace, name)
            if (Block.REGISTRY.containsKey(id)) Block.REGISTRY.get(id) else null
        } ?: return null
        var metas = -1
        val properties = HashMap<String, Set<String>>()
        for (i in rest until parts.size) {
            val part = parts[i]
            if (part.contains('=')) {
                properties[part.substringBefore('=').lowercase()] =
                    part.substringAfter('=').split(',').map { it.trim().lowercase() }.toSet()
            } else {
                val bits = metaMask(part.split(','))
                metas = if (metas == -1) bits else metas or bits
            }
        }
        return BlockFilter(block, if (metas == -1) ruleMetas else metas, properties)
    }

    private fun biomes(words: List<String>): BooleanArray? {
        if (words.isEmpty()) return null
        val known = HashMap<String, Int>()
        for (id in 0 until 256) {
            val biome = try {
                Biome.byId(id)
            } catch (_: Exception) {
                null
            } ?: continue
            if (biome.id != id) continue
            biome.name?.let { known[normalize(it)] = id }
        }
        val allowed = BooleanArray(256)
        for (word in words) {
            val id = word.toIntOrNull() ?: known[normalize(word.substringAfter(':'))] ?: continue
            if (id in 0 until 256) allowed[id] = true
        }
        return allowed
    }

    private fun normalize(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    private fun heights(words: List<String>, min: Int?, max: Int?): List<IntRange>? {
        val ranges = ArrayList<IntRange>()
        for (word in words) {
            val clean = word.replace("(", "").replace(")", "")
            val match = Regex("(-?\\d+)?-(-?\\d+)?").matchEntire(clean)
            if (match != null && clean.indexOf('-', 1) > 0) {
                val from = match.groupValues[1].toIntOrNull() ?: Int.MIN_VALUE
                val to = match.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE
                ranges += from..to
            } else {
                clean.toIntOrNull()?.let { ranges += it..it }
            }
        }
        if (min != null || max != null) ranges += (min ?: Int.MIN_VALUE)..(max ?: Int.MAX_VALUE)
        return ranges.ifEmpty { null }
    }

    // ---------------------------------------------------------------- baking

    /** Atlas sprites by index, with their UV rectangles. */
    private class Catalog(atlas: TextureAtlas) {
        val names = ArrayList<String>()
        val index = HashMap<String, Int>()
        private val uMin: FloatArray
        private val uMax: FloatArray
        private val vMin: FloatArray
        private val vMax: FloatArray

        init {
            val stitched: Map<String, TextureAtlasSprite> = (atlas as TextureAtlasAccessor).`astatine$stitchedSprites`()
            val sprites = ArrayList<TextureAtlasSprite>()
            for ((name, sprite) in stitched) {
                index[name] = names.size
                names += name
                sprites += sprite
            }
            uMin = FloatArray(sprites.size) { sprites[it].uMin }
            uMax = FloatArray(sprites.size) { sprites[it].uMax }
            vMin = FloatArray(sprites.size) { sprites[it].vMin }
            vMax = FloatArray(sprites.size) { sprites[it].vMax }
        }

        fun at(u: Float, v: Float): Int {
            for (i in uMin.indices) if (u >= uMin[i] && u <= uMax[i] && v >= vMin[i] && v <= vMax[i]) return i
            return -1
        }

        /** Fraction of [sprite]'s image a quad spanning [du] x [dv] in UV shows. */
        fun share(sprite: Int, du: Float, dv: Float): Float {
            val w = uMax[sprite] - uMin[sprite]
            val h = vMax[sprite] - vMin[sprite]
            if (w <= 0f || h <= 0f) return 0f
            return (du / w) * (dv / h)
        }

        fun putRect(into: FloatList, sprite: Int) {
            into += uMin[sprite]
            into += uMax[sprite]
            into += vMin[sprite]
            into += vMax[sprite]
        }
    }

    private class FloatList {
        var values = FloatArray(1024)
        var size = 0

        operator fun plusAssign(value: Float) {
            if (size == values.size) values = values.copyOf(size * 2)
            values[size++] = value
        }
    }

    private val EMPTY_FACES = arrayOfNulls<Array<Binding>>(6)

    fun bake(atlas: TextureAtlas, modelOf: (Int) -> BakedModel?, modelOfState: (BlockState) -> BakedModel?): Baked {
        val ready = ahead
        ahead = null
        if (ready != null && ready.recipes === recipes) return ready.baked
        return bake(recipes, atlas, modelOf, modelOfState)
    }

    private fun bake(current: List<Recipe>, atlas: TextureAtlas, modelOf: (Int) -> BakedModel?, modelOfState: (BlockState) -> BakedModel?): Baked {
        if (current.isEmpty()) return Baked(arrayOfNulls(STATES), IdentityHashMap(), FloatArray(0))
        return try {
            Baker(atlas, current).run(modelOf, modelOfState)
        } catch (throwable: Throwable) {
            log.error("Connected textures failed to bake; turning them off", throwable)
            Baked(arrayOfNulls(STATES), IdentityHashMap(), FloatArray(0))
        }
    }

    private class Baker(atlas: TextureAtlas, all: List<Recipe>) {
        val catalog = Catalog(atlas)
        val rects = FloatList()
        val rectIds = HashMap<Long, Int>()
        val bindings = HashMap<Long, Binding>()
        val modelFaces = IdentityHashMap<BakedModel, Array<IntArray>>()
        val directions = Direction.entries.toTypedArray()

        // Recipe, its plan, the sprite ids it matches and its tile sprite ids (-1 for <default>, -2 for <skip>).
        inner class Ready(val recipe: Recipe, val order: Int) {
            val matchSprites: IntArray = recipe.tileNames.mapNotNull { catalog.index[it] }.toIntArray()
            val tileSprites: IntArray? = recipe.tiles.map {
                when (it) {
                    Tile.Default -> -1
                    Tile.Skip -> -2
                    is Tile.Image -> catalog.index[it.spriteName] ?: return@map null
                }
            }.let { list -> if (list.any { it == null }) null else IntArray(list.size) { list[it]!! } }
            val plan: Plan = run {
                val cumulative = IntArray(recipe.tiles.size)
                var total = 0
                for (i in cumulative.indices) {
                    total += recipe.weights[i]
                    cumulative[i] = total
                }
                Plan(
                    recipe.method, recipe.connect, cumulative, total, recipe.randomLoops, recipe.symmetry,
                    recipe.linked, recipe.width, recipe.height, recipe.biomes, recipe.heights?.toTypedArray(),
                    recipe.path.hashCode(),
                )
            }
        }

        val byTile: List<Ready>
        val byBlock: List<Ready>

        init {
            val priority = compareByDescending<Recipe> { it.weight }.thenBy { it.fileName }.thenBy { it.path }
            val ready = all.sortedWith(priority).mapIndexed { i, recipe -> Ready(recipe, i) }
                .filter { it.tileSprites != null && (!it.recipe.byTile || it.matchSprites.isNotEmpty()) }
            byTile = ready.filter { it.recipe.byTile }
            byBlock = ready.filter { !it.recipe.byTile }
        }

        fun run(modelOf: (Int) -> BakedModel?, modelOfState: (BlockState) -> BakedModel?): Baked {
            val blockOf = IntArray(STATES) { -1 }
            val registryFaces = arrayOfNulls<Array<IntArray>>(STATES)
            val union = arrayOfNulls<Array<IntArray>>(STATES)
            for (raw in 0 until STATES) {
                val state = Block.STATE_REGISTRY.get(raw) ?: continue
                blockOf[raw] = Block.getId(state.block)
                val model = modelOf(raw) ?: continue
                val faces = facesOf(model)
                registryFaces[raw] = faces
                union[raw] = faces
            }

            class Variant(val state: BlockState, val raw: Int, val faces: Array<IntArray>)
            val variants = ArrayList<Variant>()
            for (block in TerrainTables.blocks()) {
                if (block.renderType != 3) continue
                for (state in block.stateDefinition().all()) {
                    val raw = Block.STATE_REGISTRY.getId(state)
                    if (raw !in 0 until STATES || Block.STATE_REGISTRY.get(raw) === state) continue
                    val model = modelOfState(state) ?: continue
                    val faces = facesOf(model)
                    variants += Variant(state, raw, faces)
                    union[raw] = merge(union[raw], faces)
                }
            }

            var total = 0
            val start = IntArray(STATES * 6 + 1)
            for (raw in 0 until STATES) for (face in 0 until 6) {
                start[raw * 6 + face] = total
                total += union[raw]?.get(face)?.size ?: 0
            }
            start[STATES * 6] = total
            val ids = IntArray(total)
            for (raw in 0 until STATES) {
                val faces = union[raw] ?: continue
                for (face in 0 until 6) faces[face].copyInto(ids, start[raw * 6 + face])
            }
            val world = World(blockOf, start, ids)

            val states = arrayOfNulls<StateEntry>(STATES)
            for (raw in 0 until STATES) {
                val faces = registryFaces[raw] ?: continue
                val state = Block.STATE_REGISTRY.get(raw) ?: continue
                states[raw] = entry(state, raw, faces, world)
            }
            val actual = IdentityHashMap<BlockState, StateEntry>()
            for (variant in variants) {
                val entry = entry(variant.state, variant.raw, variant.faces, world)
                if (entry != null) {
                    actual[variant.state] = entry
                    if (states[variant.raw] == null) {
                        val block = variant.state.block
                        states[variant.raw] = StateEntry(Block.getId(block), block.isCube, EMPTY_FACES, world)
                    }
                }
            }
            // A variant with nothing to replace must not fall back to its registry state's entry.
            for (variant in variants) {
                if (actual.containsKey(variant.state) || states[variant.raw] == null) continue
                val block = variant.state.block
                actual[variant.state] = StateEntry(Block.getId(block), block.isCube, EMPTY_FACES, world)
            }
            val count = states.count { it != null }
            log.info("Connected textures: {} block states, {} tile rectangles", count, rects.size / 8)
            return Baked(states, actual, rects.values.copyOf(rects.size))
        }

        private fun entry(state: BlockState, raw: Int, faces: Array<IntArray>, world: World): StateEntry? {
            val chosen = arrayOfNulls<Array<Binding>>(6)
            var any = false
            for (face in 0 until 6) {
                val sprites = faces[face]
                if (sprites.isEmpty()) continue
                val list = ArrayList<Binding>()
                for (ready in byTile) {
                    if (!ready.recipe.covers(face) || !ready.recipe.acceptsState(state, raw)) continue
                    val sprite = sprites.firstOrNull { it in ready.matchSprites } ?: continue
                    binding(ready, sprite)?.let { list += it }
                }
                for (ready in byBlock) {
                    if (!ready.recipe.covers(face) || !ready.recipe.acceptsState(state, raw)) continue
                    binding(ready, sprites[0])?.let { list += it }
                }
                if (list.isNotEmpty()) {
                    chosen[face] = list.toTypedArray()
                    any = true
                }
            }
            if (!any) return null
            val block = state.block
            return StateEntry(Block.getId(block), block.isCube, chosen, world)
        }

        private fun binding(ready: Ready, sprite: Int): Binding? {
            val key = ready.order.toLong() shl 32 or sprite.toLong()
            bindings[key]?.let { return it }
            val tileSprites = ready.tileSprites ?: return null
            val tiles = IntArray(tileSprites.size)
            for (i in tiles.indices) {
                tiles[i] = when (val tile = tileSprites[i]) {
                    -1 -> 0
                    -2 -> SKIP
                    else -> rect(tile, sprite) ?: return null
                }
            }
            return Binding(ready.plan, sprite, tiles).also { bindings[key] = it }
        }

        /** Rectangle number (index + 1) showing [tile] in place of [base]. */
        private fun rect(tile: Int, base: Int): Int? {
            val key = tile.toLong() shl 32 or base.toLong()
            rectIds[key]?.let { return it }
            val next = rects.size / 8 + 1
            if (next > MAX_TILES) return null
            catalog.putRect(rects, tile)
            catalog.putRect(rects, base)
            rectIds[key] = next
            return next
        }

        /** Sprites each face direction shows, the one covering most of its own image first. */
        private fun facesOf(model: BakedModel): Array<IntArray> {
            modelFaces[model]?.let { return it }
            val cover = Array(6) { LinkedHashMap<Int, Float>(4) }
            collect(model, cover, 0)
            val result = Array(6) { face ->
                cover[face].entries.sortedByDescending { it.value }.map { it.key }.toIntArray()
            }
            modelFaces[model] = result
            return result
        }

        private fun collect(model: BakedModel, cover: Array<LinkedHashMap<Int, Float>>, depth: Int) {
            if (model is WeightedBakedModel) {
                if (depth > 4) return
                for (entry in (model as WeightedBakedModelAccessor).astatineEntries) {
                    collect((entry as ModelEntryAccessor).astatineModel, cover, depth + 1)
                }
                return
            }
            for (direction in directions) for (quad in model.getQuads(direction)) add(quad, cover)
            for (quad in model.quads) add(quad, cover)
        }

        private fun add(quad: BakedQuad, cover: Array<LinkedHashMap<Int, Float>>) {
            val vertices = quad.vertices
            if (vertices.size < 28) return
            var u = 0f
            var v = 0f
            var minU = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE
            for (vertex in 0 until 4) {
                val vu = java.lang.Float.intBitsToFloat(vertices[vertex * 7 + 4])
                val vv = java.lang.Float.intBitsToFloat(vertices[vertex * 7 + 5])
                u += vu
                v += vv
                minU = minOf(minU, vu)
                maxU = maxOf(maxU, vu)
                minV = minOf(minV, vv)
                maxV = maxOf(maxV, vv)
            }
            val sprite = catalog.at(u * 0.25f, v * 0.25f)
            if (sprite < 0) return
            val share = catalog.share(sprite, maxU - minU, maxV - minV)
            val map = cover[quad.face.id]
            map[sprite] = (map[sprite] ?: 0f) + share
        }

        private fun merge(into: Array<IntArray>?, more: Array<IntArray>): Array<IntArray> {
            if (into == null) return more
            return Array(6) { face ->
                val extra = more[face].filter { it !in into[face] }
                if (extra.isEmpty()) into[face] else into[face] + extra.toIntArray()
            }
        }
    }

    // ---------------------------------------------------------------- building

    /** Writes the six per-face tile numbers for one block into the snapshot's CTM slot at [address]. */
    @JvmStatic
    fun fill(slice: WorldSlice, entry: StateEntry, raw: Int, x: Int, y: Int, z: Int, address: Long) {
        entry.write(slice, raw, x, y, z, address)
    }
}
