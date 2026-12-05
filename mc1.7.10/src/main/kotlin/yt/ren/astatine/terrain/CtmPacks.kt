package yt.ren.astatine.terrain

import net.minecraft.client.Minecraft
import net.minecraft.client.resource.pack.ResourcePack
import net.minecraft.client.resource.pack.ResourcePacks__UnopenedPack
import org.apache.logging.log4j.Logger
import yt.ren.astatine.mixin.texture.CustomResourcePackAccessor
import yt.ren.astatine.mixin.texture.UnopenedPackAccessor
import java.io.File
import java.util.zip.ZipFile

/**
 * The connected-texture files of the enabled packs, read straight from the pack files on disk (zips and folders).
 * [rules] maps a rule file's path below `assets/minecraft/` to its bytes, taken from the topmost pack that has it;
 * [images] holds every `.png` path below the rule roots in any enabled pack.
 */
internal class CtmPackFiles(val rules: Map<String, ByteArray>, val images: Set<String>)

internal object CtmPacks {
    val ROOTS = arrayOf("mcpatcher/ctm/", "optifine/ctm/")
    private const val ASSETS = "assets/minecraft/"

    fun read(log: Logger): CtmPackFiles {
        val rules = LinkedHashMap<String, ByteArray>()
        val images = HashSet<String>()
        for (file in packFiles()) {
            try {
                if (file.isDirectory) readFolder(file, rules, images) else if (file.isFile) readZip(file, rules, images)
            } catch (exception: Exception) {
                log.warn("Connected textures could not read pack {}: {}", file.name, exception.toString())
            }
        }
        return CtmPackFiles(rules, images)
    }

    /** Pack files, topmost first: the server pack, then the selected packs from the top of the list down. */
    private fun packFiles(): List<File> {
        val result = ArrayList<File>()
        val repository = Minecraft.getInstance()?.resourcePacks ?: return result
        repository.serverResourcePack?.let { pack -> fileOf(pack)?.let { result += it } }
        val selected = repository.selectedPacks ?: return result
        for (i in selected.indices.reversed()) {
            val entry = selected[i] as? ResourcePacks__UnopenedPack ?: continue
            val opened = try {
                entry.open()
            } catch (_: Exception) {
                null
            }
            val file = opened?.let { fileOf(it) } ?: try {
                ((entry as Any) as UnopenedPackAccessor).astatineFile
            } catch (_: Exception) {
                null
            }
            if (file != null && file !in result) result += file
        }
        return result
    }

    private fun fileOf(pack: ResourcePack): File? = try {
        ((pack as Any) as? CustomResourcePackAccessor)?.astatineFile
    } catch (_: Exception) {
        null
    }

    private fun readZip(file: File, rules: MutableMap<String, ByteArray>, images: MutableSet<String>) {
        PackZips.open(file).use { zip ->
            val names = ArrayList<String>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name.replace('\\', '/')
                if (name.startsWith("__MACOSX/") || name.contains("/__MACOSX/") || name.substringAfterLast('/').startsWith("._")) continue
                names += name
            }
            // Packs zipped with their folder: everything one level down, nothing at the top.
            var prefix = ASSETS
            if (names.none { it.startsWith(ASSETS) }) {
                val nested = names.firstOrNull { it.indexOf('/') > 0 && it.substringAfter('/').startsWith(ASSETS) } ?: return
                prefix = nested.substringBefore('/') + "/" + ASSETS
            }
            for (name in names) {
                if (!name.startsWith(prefix)) continue
                val path = name.substring(prefix.length)
                if (ROOTS.none { path.startsWith(it) }) continue
                if (path.endsWith(".png")) {
                    images += path
                } else if (path.endsWith(".properties") && path !in rules) {
                    val entry = zip.getEntry(name) ?: continue
                    rules[path] = zip.getInputStream(entry).use { it.readBytes() }
                }
            }
        }
    }

    private fun readFolder(root: File, rules: MutableMap<String, ByteArray>, images: MutableSet<String>) {
        val assets = File(root, ASSETS)
        for (base in ROOTS) {
            val start = File(assets, base)
            if (!start.isDirectory) continue
            for (file in start.walkTopDown()) {
                if (!file.isFile) continue
                val path = file.relativeTo(assets).invariantSeparatorsPath
                if (path.endsWith(".png")) {
                    images += path
                } else if (path.endsWith(".properties") && path !in rules) {
                    rules[path] = file.readBytes()
                }
            }
        }
    }
}
