package dev.saveswap.app.access

import android.os.ParcelFileDescriptor
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import java.io.File
import kotlin.system.exitProcess

/**
 * Runs in a separate process as the shell user, started by Shizuku (design §5.3). It reuses
 * [LocalVfs], so the never-through-a-symlink rule holds here too. Only paths under
 * /storage/emulated/0 are reachable; the shell user can't read /data/data anyway.
 */
class FileService : IFileService.Stub() {

    private val root = File("/storage/emulated/0")
    private val vfs = LocalVfs(root, "shell")

    override fun destroy() {
        exitProcess(0)
    }

    override fun stat(path: String): String? = guarded { vfs.stat(RelPath.of(path))?.let(::encode) }

    override fun list(path: String): Array<String> = guarded {
        vfs.list(RelPath.of(path)).map(::encode).toTypedArray()
    }

    override fun openRead(path: String): ParcelFileDescriptor = guarded {
        val rel = RelPath.of(path)
        vfs.openRead(rel).close() // the symlink and existence checks
        ParcelFileDescriptor.open(File(root, rel.value), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun openWrite(path: String): ParcelFileDescriptor = guarded {
        val rel = RelPath.of(path)
        vfs.openWrite(rel).close() // creates or truncates, with the symlink and parent checks
        ParcelFileDescriptor.open(
            File(root, rel.value),
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE,
        )
    }

    override fun mkdirs(path: String) = guarded { vfs.mkdirs(RelPath.of(path)) }

    override fun delete(path: String) = guarded { vfs.delete(RelPath.of(path)) }

    /** True when any process of [packageName] runs (its main process or a ":suffix" one). */
    override fun isRunning(packageName: String): Boolean = guarded {
        requirePackage(packageName)
        val process = ProcessBuilder("ps", "-A", "-o", "NAME").redirectErrorStream(true).start()
        val names = process.inputStream.bufferedReader().readLines()
        process.waitFor()
        names.any { it.trim() == packageName || it.trim().startsWith("$packageName:") }
    }

    override fun forceStop(packageName: String) = guarded {
        requirePackage(packageName)
        val process = ProcessBuilder("am", "force-stop", packageName).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "am force-stop failed: $output" }
    }

    private fun requirePackage(name: String) {
        require(PACKAGE.matches(name)) { "Not a package name: $name" }
    }

    /** Binder only carries a few exception types; turn everything into one of them. */
    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: IllegalStateException) {
        throw e
    } catch (e: Exception) {
        throw IllegalStateException(e.message ?: e.javaClass.simpleName)
    }

    companion object {
        private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

        fun encode(e: Entry): String =
            "${if (e.isDirectory) 'd' else 'f'}${if (e.isSymlink) 'l' else '-'}\u0000${e.size}\u0000${e.lastModified}\u0000${e.name}"

        /** An entry from a [list] reply, named by its encoded name. */
        fun decode(parent: RelPath, raw: String): Entry {
            val name = raw.split('\u0000', limit = 4).getOrNull(3) ?: error("Bad entry from the file service")
            return decodeAt(parent.child(name), raw)
        }

        /** An entry from a [stat] reply, placed at [path] (the encoded name is ignored). */
        fun decodeAt(path: RelPath, raw: String): Entry {
            val parts = raw.split('\u0000', limit = 4)
            check(parts.size == 4 && parts[0].length == 2) { "Bad entry from the file service" }
            return Entry(
                path = path,
                isDirectory = parts[0][0] == 'd',
                size = parts[1].toLong(),
                lastModified = parts[2].toLong(),
                isSymlink = parts[0][1] == 'l',
            )
        }
    }
}
