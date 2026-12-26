package dev.saveswap.core.pipeline

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Source
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.walk
import dev.saveswap.core.zip.SafeZip
import dev.saveswap.core.zip.ZipLimits
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.UUID

/**
 * Copies what the user picked into the app's cache before anything reads it (design §5.4 step 1), so detection,
 * planning and writing all see one stable local copy. Each [stage] call works in a new empty folder under [cacheDir].
 */
class Stager(private val cacheDir: File) {

    /**
     * Stages the file or folder at [path] in [from]. Everything picked is untrusted (safety rule 5):
     * - A folder is copied as it is under its own name: regular files and folders only (a link or special file
     *   anywhere refuses the pick), at most [ZipLimits.maxEntries] files and folders, [ZipLimits.maxEntryBytes] per
     *   file and [ZipLimits.maxTotalBytes] in all, counting the bytes actually copied, never the listed sizes.
     * - A file is copied under its own name. One whose name ends in ".zip" (any case) must start with a zip's local
     *   header (50 4B 03 04) and is unpacked by [SafeZip] into a folder named after it without ".zip"; when that folder
     *   holds exactly one folder and nothing else, the source's root is that folder. ".7z" and ".rar" are refused.
     * - A name that can't be a [RelPath] segment is replaced by a safe one. When [path] is a Vfs root (a picked tree),
     *   the copy is named after [displayName]. [Source.displayName] is always [displayName].
     *
     * Throws [ConvertException] with a message for the user when the pick is refused or can't be read; nothing is
     * left in the cache then.
     */
    fun stage(from: Vfs, path: RelPath, displayName: String, limits: ZipLimits = ZipLimits()): StagedSource {
        val folder = try {
            newFolder(cacheDir, "stage")
        } catch (e: IOException) {
            throw ConvertException("Can't open $displayName: ${e.message}")
        }
        try {
            val vfs = LocalVfs(folder)
            val root = copyIn(from, path, displayName, folder, vfs, limits)
            return StagedSource(Source(vfs, root, displayName), folder)
        } catch (e: Exception) {
            try {
                deleteFolder(folder)
            } catch (cleanup: Exception) {
                e.addSuppressed(cleanup)
            }
            throw e as? ConvertException ?: ConvertException("Can't open $displayName: ${e.message}")
        }
    }

    private fun copyIn(from: Vfs, path: RelPath, displayName: String, folder: File, to: Vfs, limits: ZipLimits): RelPath {
        val top = from.stat(path) ?: throw ConvertException("$displayName is gone; pick it again")
        if (top.isSymlink) throw ConvertException("$displayName is a link or special file; pick the real file or folder")
        val raw = path.name.ifEmpty { displayName }
        val name = RelPath.of(safeSegment(raw))
        val tooLarge = {
            ConvertException(
                "$displayName is too large: SaveSwap opens at most ${amount(limits.maxTotalBytes)}, " +
                    "and ${amount(limits.maxEntryBytes)} per file",
            )
        }
        if (top.isDirectory) {
            to.mkdirs(name)
            var entries = 0
            var total = 0L
            for (e in from.walk(path)) {
                if (e.isSymlink) throw ConvertException("$displayName holds a link or special file (${e.name}); copy the real files instead")
                if (++entries > limits.maxEntries) throw ConvertException("$displayName has more than ${limits.maxEntries} files and folders")
                val dst = name.resolve(e.path.relativeTo(path))
                if (e.isDirectory) {
                    to.mkdirs(dst)
                } else {
                    total += copy(from, e.path, to, dst, minOf(limits.maxEntryBytes, limits.maxTotalBytes - total), tooLarge)
                }
            }
            return name
        }
        val lower = raw.lowercase()
        if (lower.endsWith(".7z") || lower.endsWith(".rar")) {
            throw ConvertException("$displayName: SaveSwap opens .zip files; extract it first")
        }
        if (!lower.endsWith(".zip")) {
            copy(from, path, to, name, minOf(limits.maxEntryBytes, limits.maxTotalBytes), tooLarge)
            return name
        }
        copy(from, path, to, name, limits.maxTotalBytes, tooLarge)
        val zip = File(folder, name.value)
        if (!startsWithZipHeader(zip)) throw ConvertException("$displayName is damaged or not a zip")
        val unpacked = RelPath.of(safeSegment(name.value.dropLast(4)))
        SafeZip.extract(zip, to, unpacked, limits)
        to.delete(name)
        val only = to.list(unpacked).singleOrNull()
        return if (only != null && only.isDirectory && !only.isSymlink) only.path else unpacked
    }

    /** Copies one file, counting what is read; throws [tooLarge] past [cap] bytes. Returns the bytes copied. */
    private fun copy(from: Vfs, src: RelPath, to: Vfs, dst: RelPath, cap: Long, tooLarge: () -> ConvertException): Long {
        var size = 0L
        from.openRead(src).use { input ->
            to.openWrite(dst).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    size += n
                    if (size > cap) throw tooLarge()
                    out.write(buf, 0, n)
                }
            }
        }
        return size
    }

    private fun startsWithZipHeader(file: File): Boolean {
        if (file.length() < 4) return false
        val head = ByteArray(4)
        DataInputStream(FileInputStream(file)).use { it.readFully(head) }
        return head.contentEquals(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
    }

    private fun amount(bytes: Long) = if (bytes >= 1L shl 20) "${bytes shr 20} MB" else "$bytes bytes"

    private fun safeSegment(raw: String): String {
        val s = raw.replace('/', '_').replace('\\', '_').replace('\u0000', '_')
        return if (s.isEmpty() || s == "." || s == "..") "picked" else s
    }
}

/** A staged pick: [source] reads the local copy, and [close] deletes it. */
class StagedSource internal constructor(val source: Source, private val folder: File) : Closeable {
    /** Deletes the staged copy; safe to call twice. */
    override fun close() = deleteFolder(folder)
}

/** A new, empty folder named "[prefix]-<random>" inside [parent], which is created when missing. */
internal fun newFolder(parent: File, prefix: String): File {
    if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) throw IOException("Can't create $parent")
    repeat(100) {
        val dir = File(parent, "$prefix-${UUID.randomUUID()}")
        if (dir.mkdir()) return dir
    }
    throw IOException("Can't create a folder in $parent")
}

/** Deletes [folder] and everything in it without following links (see [LocalVfs.delete]). */
internal fun deleteFolder(folder: File) = LocalVfs(folder.absoluteFile.parentFile).delete(RelPath.of(folder.name))
