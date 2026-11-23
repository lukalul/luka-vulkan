package yt.ren.astatine.terrain

import java.io.ByteArrayInputStream
import java.util.Properties

/** A tile as a rule file names it, before the atlas is stitched. */
internal sealed class CtmTileRef {
    /** `<skip>` and `<default>`: the face goes on to the next rule. */
    object Skip : CtmTileRef()

    /** A texture the game itself registers in the block atlas (`textures/blocks/<name>`). */
    class Vanilla(val name: String) : CtmTileRef()

    /** An image from a pack, as its path below `assets/minecraft/` without `.png`. */
    class Pack(val path: String) : CtmTileRef()
}

/** One parsed rule file. Block names, textures and biomes are looked up after the stitch. */
internal class CtmSource(
    val path: String,
    val fileName: String,
    val method: CtmMethod,
    val tiles: List<CtmTileRef>,
    /** `matchBlocks` words, or the id from a `block<id>` file name. */
    val blockWords: List<String>,
    /** Atlas sprite names from `matchTiles` or the file name. */
    val textures: List<String>,
    val connect: CtmConnect,
    val faces: Int,
    val weight: Int,
    val weights: IntArray,
    val symmetry: CtmSymmetry,
    val width: Int,
    val height: Int,
    val metas: Int,
    val heights: IntArray?,
    val biomeWords: List<String>,
    val innerSeams: Boolean,
) {
    val byBlock: Boolean get() = blockWords.isNotEmpty()
}

/**
 * Reads `.properties` rule files in the format OptiFine documents publicly. A rule this renderer cannot draw comes
 * back as null with the reason in [CtmParser.Result.skipped].
 */
internal object CtmParser {
    /** Sprite names of pack images carry this namespace; [ConnectedTextures.resource] turns them back into paths. */
    const val NAMESPACE = "luka_ctm"

    class Result(val source: CtmSource?, val skipped: String?, val warn: Boolean)

    private val SPLIT = Regex("[\\s,]+")
    private val RANGE = Regex("(\\d+)-(\\d+)")
    private val BLOCK_FILE = Regex("block(\\d+)")

    fun spriteName(ref: CtmTileRef.Pack): String = spriteName(ref.path)

    /** 1.7.10's atlas refuses sprite names with slashes, so the path is escaped: `%` as `%25`, `/` as `%2F`. */
    fun spriteName(path: String): String = NAMESPACE + ":" + path.replace("%", "%25").replace("/", "%2F")

    /** The path below `assets/minecraft/` behind a sprite name of [NAMESPACE] (given without the namespace). */
    fun pathOf(escaped: String): String = escaped.replace("%2F", "/").replace("%25", "%")

    /** [exists] answers whether a pack image (path below `assets/minecraft/` with `.png`) is present. */
    fun parse(path: String, bytes: ByteArray, exists: (String) -> Boolean): Result {
        val properties = Properties()
        ByteArrayInputStream(bytes).use { properties.load(it) }
        fun text(key: String): String? = properties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }
        fun words(key: String): List<String> = text(key)?.split(SPLIT)?.filter { it.isNotEmpty() } ?: emptyList()

        val directory = path.substringBeforeLast('/')
        val fileName = path.substringAfterLast('/')
        val stem = fileName.removeSuffix(".properties")
        val root = path.substringBefore('/') + "/"

        val method = when (text("method")?.lowercase() ?: "ctm") {
            "ctm", "glass" -> CtmMethod.FULL
            "horizontal", "bookshelf", "h" -> CtmMethod.HORIZONTAL
            "vertical", "v" -> CtmMethod.VERTICAL
            "horizontal+vertical", "h+v" -> CtmMethod.HORIZONTAL_VERTICAL
            "vertical+horizontal", "v+h" -> CtmMethod.VERTICAL_HORIZONTAL
            "top", "sandstone" -> CtmMethod.TOP
            "random" -> CtmMethod.RANDOM
            "repeat", "pattern" -> CtmMethod.REPEAT
            "fixed", "static" -> CtmMethod.FIXED
            else -> return Result(null, "method ${text("method")}", false)
        }

        var blockWords = words("matchBlocks")
        var textureWords = words("matchTiles")
        if (blockWords.isEmpty() && textureWords.isEmpty()) {
            val id = BLOCK_FILE.matchEntire(stem)
            if (id != null) blockWords = listOf(id.groupValues[1]) else textureWords = listOf(stem)
        }
        val textures = textureWords.mapNotNull { textureName(it, root) }
        if (blockWords.isEmpty() && textures.isEmpty()) return Result(null, "nothing to match", false)

        val tiles = ArrayList<CtmTileRef>()
        val tileWords = words("tiles")
        if (tileWords.isEmpty()) {
            var n = 0
            while (n < 4096 && exists("$directory/$n.png")) tiles += CtmTileRef.Pack("$directory/${n++}")
        }
        for (word in tileWords) {
            val refs = tile(word, directory, root) ?: return Result(null, "tile $word not supported", true)
            tiles += refs
        }
        for (ref in tiles) {
            if (ref is CtmTileRef.Pack && !exists(ref.path + ".png")) return Result(null, "tile ${ref.path}.png not found", true)
        }

        val width = text("width")?.toIntOrNull() ?: 0
        val height = text("height")?.toIntOrNull() ?: 0
        if (method == CtmMethod.REPEAT && (width <= 0 || height <= 0)) return Result(null, "repeat without width and height", true)
        val needed = if (method == CtmMethod.REPEAT) width * height else method.tiles
        if (tiles.size < needed) return Result(null, "${tiles.size} tiles, needs $needed", true)
        // Extra tiles are ignored, except by random which takes them all.
        val used = if (method == CtmMethod.RANDOM) tiles else tiles.subList(0, needed)

        val connect = when (text("connect")?.lowercase()) {
            "block", "state" -> CtmConnect.BLOCK
            "tile" -> CtmConnect.TILE
            "material" -> CtmConnect.MATERIAL
            else -> if (blockWords.isNotEmpty()) CtmConnect.BLOCK else CtmConnect.TILE
        }

        val faceWords = words("faces")
        var faces = if (faceWords.isEmpty()) 63 else 0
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
        if (faces == 0) return Result(null, "no faces", true)

        val weightWords = words("weights").map { it.toIntOrNull()?.coerceAtLeast(0) ?: 1 }
        val weights = IntArray(used.size) { weightWords.getOrElse(it) { 1 } }

        val symmetry = when (text("symmetry")?.lowercase()) {
            "opposite" -> CtmSymmetry.OPPOSITE
            "all" -> CtmSymmetry.ALL
            else -> CtmSymmetry.NONE
        }

        return Result(
            CtmSource(
                path = path,
                fileName = fileName,
                method = method,
                tiles = ArrayList(used),
                blockWords = blockWords,
                textures = textures,
                connect = connect,
                faces = faces,
                weight = text("weight")?.toIntOrNull() ?: 0,
                weights = weights,
                symmetry = symmetry,
                width = width,
                height = height,
                metas = text("metadata")?.let { metaMask(it.split(SPLIT)) } ?: -1,
                heights = heights(words("heights"), text("minHeight")?.toIntOrNull(), text("maxHeight")?.toIntOrNull()),
                biomeWords = words("biomes"),
                innerSeams = text("innerSeams").equals("true", ignoreCase = true),
            ),
            null, false,
        )
    }

    /** Expands one `tiles` word. Null when it names something this renderer cannot draw (another namespace). */
    private fun tile(word: String, directory: String, root: String): List<CtmTileRef>? {
        if (word == "<skip>" || word == "<default>") return listOf(CtmTileRef.Skip)
        RANGE.matchEntire(word)?.let { match ->
            val from = match.groupValues[1].toInt()
            val to = match.groupValues[2].toInt()
            if (to < from || to - from > 4096) return null
            return (from..to).map { CtmTileRef.Pack("$directory/$it") }
        }
        var name = word.removeSuffix(".png")
        if (name.startsWith("minecraft:")) name = name.removePrefix("minecraft:") else if (name.contains(':')) return null
        name = when {
            name.startsWith("~/") -> root + name.removePrefix("~/")
            name.startsWith("./") -> directory + "/" + name.removePrefix("./")
            name.contains('/') -> name
            else -> "$directory/$name"
        }
        if (name.startsWith("textures/blocks/")) return listOf(CtmTileRef.Vanilla(name.removePrefix("textures/blocks/")))
        return listOf(CtmTileRef.Pack(name))
    }

    /** A `matchTiles` word as an atlas sprite name: vanilla names stay as they are, pack paths get [NAMESPACE]. */
    private fun textureName(word: String, root: String): String? {
        var name = word.removeSuffix(".png")
        if (name.startsWith("minecraft:")) name = name.removePrefix("minecraft:")
        if (name.startsWith("~/")) name = root + name.removePrefix("~/")
        return when {
            name.isEmpty() -> null
            name.startsWith("textures/blocks/") -> name.removePrefix("textures/blocks/")
            name.startsWith("blocks/") -> name.removePrefix("blocks/")
            name.contains('/') -> spriteName(name)
            else -> name
        }
    }

    /** Metadata values and ranges (0-15) as a bit mask. */
    fun metaMask(words: List<String>): Int {
        var bits = 0
        for (word in words) {
            val range = word.trim().split('-')
            val from = range[0].trim().toIntOrNull() ?: continue
            val to = range.getOrNull(1)?.trim()?.toIntOrNull() ?: from
            for (m in from..to) if (m in 0..15) bits = bits or (1 shl m)
        }
        return bits
    }

    /** `heights` spans plus `minHeight`/`maxHeight`, as inclusive (from, to) pairs. Every span is kept. */
    private fun heights(words: List<String>, min: Int?, max: Int?): IntArray? {
        val spans = ArrayList<Int>()
        for (word in words) {
            val clean = word.replace("(", "").replace(")", "")
            val dash = clean.indexOf('-', 1)
            if (dash > 0) {
                spans += clean.substring(0, dash).toIntOrNull() ?: Int.MIN_VALUE
                spans += clean.substring(dash + 1).toIntOrNull() ?: Int.MAX_VALUE
            } else {
                val value = clean.toIntOrNull() ?: continue
                spans += value
                spans += value
            }
        }
        if (spans.isEmpty() && (min != null || max != null)) {
            spans += min ?: Int.MIN_VALUE
            spans += max ?: Int.MAX_VALUE
        }
        return if (spans.isEmpty()) null else spans.toIntArray()
    }
}
