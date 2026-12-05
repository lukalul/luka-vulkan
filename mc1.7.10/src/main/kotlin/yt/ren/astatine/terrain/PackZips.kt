package yt.ren.astatine.terrain

import java.io.File
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Opens a resource pack zip. Protected ("bypass") packs put broken bytes in the zip index that new Java refuses
 * ("invalid CEN header"); FastPacks repairs those (dev.fastpacks.pack.SafeZips), so use it when it is installed.
 */
internal object PackZips {
    fun open(file: File): ZipFile = try {
        ZipFile(file)
    } catch (e: ZipException) {
        try {
            Class.forName("dev.fastpacks.pack.SafeZips").getMethod("open", File::class.java).invoke(null, file) as ZipFile
        } catch (t: Throwable) {
            e.addSuppressed(t)
            throw e
        }
    }
}
