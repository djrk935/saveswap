package dev.saveswap.core.fs

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * One file or folder as a [Vfs] sees it. [lastModified] is epoch millis, 0 when unknown.
 * [isSymlink] marks a symlink or any other special file (FIFO, socket, device): such an entry is
 * never read, followed or walked into.
 */
data class Entry(
    val path: RelPath,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val isSymlink: Boolean = false,
) {
    val name: String get() = path.name
}

class VfsException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * File access rooted at one folder. Implementations: plain files (All files access, tests),
 * a DocumentsProvider tree (SAF), and a Shizuku service running as the shell user.
 * Every implementation refuses to go through a symlink (safety rule 3).
 */
interface Vfs {
    /** Short description for logs and the UI, e.g. "Eden (provider)". */
    val label: String

    /** The entry at [path], or null when nothing is there. Does not follow a symlink at [path]. */
    fun stat(path: RelPath): Entry?

    /**
     * Direct children of the folder [dir], in no particular order. Throws [VfsException] if [dir] is
     * not a folder, or if it holds a name that can't be a [RelPath] segment (e.g. one containing '\'):
     * a folder SaveSwap can't fully see is refused rather than half-handled.
     */
    fun list(dir: RelPath): List<Entry>

    fun openRead(path: RelPath): InputStream

    /** Creates the file or truncates it (mode "wt"). The parent folder must already exist. */
    fun openWrite(path: RelPath): OutputStream

    /** Creates [dir] and any missing parents. Existing folders are reused, never duplicated. */
    fun mkdirs(dir: RelPath)

    /**
     * Deletes a file, or a folder with everything inside it (children first). A symlink is removed
     * itself, never followed. A missing path is ignored. Deleting the root is refused.
     */
    fun delete(path: RelPath)
}

fun Vfs.exists(path: RelPath): Boolean = stat(path) != null

fun Vfs.isDirectory(path: RelPath): Boolean = stat(path)?.isDirectory == true

/** Reads the whole file. Throws [VfsException] when it is larger than [maxBytes]. */
fun Vfs.readBytes(path: RelPath, maxBytes: Long = Long.MAX_VALUE): ByteArray =
    openRead(path).use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw VfsException("$path is larger than $maxBytes bytes")
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }

fun Vfs.writeBytes(path: RelPath, data: ByteArray) {
    openWrite(path).use { it.write(data) }
}

/**
 * Every entry under [dir] (not [dir] itself), depth-first, parents before children.
 * Never descends into a symlink; symlinks are reported with [Entry.isSymlink] set.
 */
fun Vfs.walk(dir: RelPath): Sequence<Entry> = sequence {
    val stack = ArrayDeque<RelPath>()
    stack.addLast(dir)
    while (stack.isNotEmpty()) {
        val current = stack.removeLast()
        for (entry in list(current).sortedBy { it.name }) {
            yield(entry)
            if (entry.isDirectory && !entry.isSymlink) stack.addLast(entry.path)
        }
    }
}

/** Regular files under [dir], skipping symlinks. */
fun Vfs.walkFiles(dir: RelPath): Sequence<Entry> = walk(dir).filter { !it.isDirectory && !it.isSymlink }

/** Copies one file between two file systems; the destination's parent must exist. */
fun copyFile(from: Vfs, fromPath: RelPath, to: Vfs, toPath: RelPath) {
    from.openRead(fromPath).use { input -> to.openWrite(toPath).use { output -> input.copyTo(output, 64 * 1024) } }
}
