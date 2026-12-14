package org.vekendian.prism.core

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * The filesystem the Prism engine reads and writes the game's data through.
 *
 * Prism never assumes it owns the game's directory. In virtual-space mode the
 * app process can touch the path directly ([LocalFs]); in root mode every
 * operation is routed through `su` ([org.vekendian.prism.root.RootFs]) so the
 * game's data keeps its original owner and SELinux label. The engine only
 * talks to this interface, which is why both modes share one code path.
 */
interface PrismFs {

    fun exists(path: String): Boolean

    fun isDirectory(path: String): Boolean

    /** Absolute child paths of [path], or an empty list when it can't be listed. */
    fun list(path: String): List<String>

    fun mkdirs(path: String): Boolean

    fun delete(path: String): Boolean

    fun deleteRecursive(path: String): Boolean

    fun rename(from: String, to: String): Boolean

    /** Copies a file or directory tree that already lives in this filesystem. */
    fun copy(from: String, to: String): Boolean

    /** Copies a directory tree's contents into [to], creating it when missing. */
    fun copyRecursive(from: String, to: String): Boolean

    /** Copies an app-local file (a mod pack, an imported zip) into [to]. */
    fun copyFromLocal(localPath: String, to: String): Boolean

    /** Copies a file out of this filesystem into an app-local path. */
    fun copyToLocal(path: String, localPath: String): Boolean

    fun readText(path: String): String?

    fun writeText(path: String, text: String): Boolean

    fun appendText(path: String, text: String): Boolean

    fun readBytes(path: String): ByteArray?

    fun writeBytes(path: String, bytes: ByteArray): Boolean

    fun size(path: String): Long

    fun md5(path: String): String?

    /** Hashes many files at once; implementations may batch this. */
    fun md5Many(paths: List<String>): Map<String, String> {
        val map = HashMap<String, String>(paths.size)
        for (path in paths) {
            val hash = md5(path) ?: continue
            map[path] = hash
        }
        return map
    }

    /** Commits anything buffered and normalises ownership/labels of written files. */
    fun commit() {}

    fun close() {}
}

/** Direct java.io access. Used for app-local files and for virtual-space paths. */
class LocalFs : PrismFs {

    override fun exists(path: String): Boolean = File(path).exists()

    override fun isDirectory(path: String): Boolean = File(path).isDirectory

    override fun list(path: String): List<String> =
        File(path).listFiles()?.map { it.absolutePath } ?: emptyList()

    override fun mkdirs(path: String): Boolean {
        val dir = File(path)
        return dir.isDirectory || dir.mkdirs()
    }

    override fun delete(path: String): Boolean {
        val f = File(path)
        if (!f.exists()) return true
        f.delete()
        return !f.exists()
    }

    override fun deleteRecursive(path: String): Boolean {
        val f = File(path)
        if (!f.exists()) return true
        if (f.isDirectory) {
            f.listFiles()?.forEach { child ->
                if (!deleteRecursive(child.absolutePath)) return false
            }
        }
        f.delete()
        return !File(path).exists()
    }

    override fun rename(from: String, to: String): Boolean {
        File(to).parentFile?.let { if (!it.exists()) it.mkdirs() }
        return File(from).renameTo(File(to))
    }

    override fun copy(from: String, to: String): Boolean {
        val src = File(from)
        return if (src.isDirectory) copyRecursive(from, to) else copyFile(from, to)
    }

    override fun copyRecursive(from: String, to: String): Boolean {
        val src = File(from)
        if (!src.exists()) return true
        if (!src.isDirectory) return copyFile(from, to)
        val dest = File(to)
        if (!dest.isDirectory && !dest.mkdirs()) return false
        src.listFiles()?.forEach { child ->
            val childDest = File(dest, child.name).absolutePath
            if (child.isDirectory) {
                if (!copyRecursive(child.absolutePath, childDest)) return false
            } else if (!copyFile(child.absolutePath, childDest)) {
                return false
            }
        }
        return true
    }

    override fun copyFromLocal(localPath: String, to: String): Boolean = copyFile(localPath, to)

    override fun copyToLocal(path: String, localPath: String): Boolean = copyFile(path, localPath)

    override fun readText(path: String): String? {
        val f = File(path)
        if (!f.isFile) return null
        return try {
            f.readText(Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    override fun writeText(path: String, text: String): Boolean =
        writeBytes(path, text.toByteArray(Charsets.UTF_8))

    override fun appendText(path: String, text: String): Boolean = try {
        val f = File(path)
        f.parentFile?.let { if (!it.exists()) it.mkdirs() }
        f.appendText(text, Charsets.UTF_8)
        true
    } catch (e: Exception) {
        false
    }

    override fun readBytes(path: String): ByteArray? {
        val f = File(path)
        if (!f.isFile) return null
        return try {
            f.readBytes()
        } catch (e: Exception) {
            null
        }
    }

    override fun writeBytes(path: String, bytes: ByteArray): Boolean = try {
        val f = File(path)
        f.parentFile?.let { if (!it.exists()) it.mkdirs() }
        FileOutputStream(f).use { it.write(bytes) }
        true
    } catch (e: Exception) {
        false
    }

    override fun size(path: String): Long {
        val f = File(path)
        return if (f.isFile) f.length() else -1L
    }

    override fun md5(path: String): String? = try {
        val digest = java.security.MessageDigest.getInstance("MD5")
        FileInputStream(path).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().toHex()
    } catch (e: Exception) {
        null
    }

    companion object {
        fun copyFile(srcPath: String, destPath: String): Boolean = try {
            val dest = File(destPath)
            dest.parentFile?.let { if (!it.exists()) it.mkdirs() }
            FileInputStream(srcPath).use { input ->
                FileOutputStream(dest).use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }
}

internal fun ByteArray.toHex(): String {
    val sb = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        if (v < 0x10) sb.append('0')
        sb.append(Integer.toHexString(v))
    }
    return sb.toString()
}
