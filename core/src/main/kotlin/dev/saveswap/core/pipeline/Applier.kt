package dev.saveswap.core.pipeline

import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.FileWrite
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.util.Hashes
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** One change to a unit, run like a [dev.saveswap.core.convert.WritePlan]: [deletes], then [mkdirs], then [writes]. */
internal class Change(val deletes: List<RelPath>, val mkdirs: List<RelPath>, val writes: List<FileWrite>) {
    val isEmpty: Boolean get() = deletes.isEmpty() && mkdirs.isEmpty() && writes.isEmpty()
}

private class Written(val path: RelPath, val size: Long, val sha256: String)

/**
 * Runs [change] on [vfs] and verifies it (design §5.4 steps 6 and 7): every delete must be gone, every folder there,
 * and every written file must read back with the size streamed into it and, when that is at most [hashCap] bytes, the
 * same SHA-256. Throws on the first failure; the caller restores. Before touching anything it refuses a delete or
 * write outside [unit], or a folder that is neither inside [unit] nor one of its ancestors (safety rule 2).
 */
internal fun applyChange(vfs: Vfs, unit: RelPath, change: Change, hashCap: Long) {
    val outside = (change.deletes + change.writes.map { it.dst }).filter { !it.isInside(unit) } +
        change.mkdirs.filter { !it.isInside(unit) && !unit.isInside(it) }
    if (outside.isNotEmpty()) throw IOException("Refusing to change ${outside.first()}: it is outside the save")
    change.deletes.forEach { vfs.delete(it) }
    change.deletes.firstOrNull { vfs.stat(it) != null }?.let { throw IOException("$it is still there after deleting it") }
    change.mkdirs.forEach { vfs.mkdirs(it) }
    val written = change.writes.map { write(vfs, it) }

    val problems = ArrayList<String>()
    for (d in change.mkdirs) {
        if (vfs.stat(d)?.let { it.isDirectory && !it.isSymlink } != true) problems += "$d is not a folder after creating it"
    }
    for (w in written) {
        val e = vfs.stat(w.path)
        when {
            e == null || e.isDirectory || e.isSymlink -> problems += "${w.path} is missing after writing it"
            e.size != w.size -> problems += "${w.path} is ${e.size} bytes after writing ${w.size}"
            w.size <= hashCap -> {
                val (size, sha256) = vfs.openRead(w.path).use { sizeAndSha256(it) }
                if (size != w.size || sha256 != w.sha256) problems += "${w.path} reads back different from what was written"
            }
        }
    }
    if (problems.isNotEmpty()) throw IOException("The save didn't verify: ${problems.take(3).joinToString("; ")}")
}

private fun write(vfs: Vfs, w: FileWrite): Written {
    val md = MessageDigest.getInstance("SHA-256")
    var size = 0L
    vfs.openWrite(w.dst).use { out ->
        stream(w.content, ByteArray(64 * 1024)) { b, off, len ->
            out.write(b, off, len)
            md.update(b, off, len)
            size += len
        }
    }
    return Written(w.dst, size, Hashes.toHex(md.digest()))
}

/** Feeds [content]'s bytes to [sink]. A [Content.FromSource] with a length must deliver all of it, else this throws. */
private fun stream(content: Content, buf: ByteArray, sink: (ByteArray, Int, Int) -> Unit) {
    when (content) {
        is Content.Bytes -> sink(content.data, 0, content.data.size)
        is Content.Concat -> content.parts.forEach { stream(it, buf, sink) }
        is Content.FromSource -> content.vfs.openRead(content.path).use { input ->
            skipFully(input, content.offset, content.path, buf)
            var left = content.length // < 0: to the end
            while (left != 0L) {
                val n = input.read(buf, 0, if (left < 0) buf.size else minOf(buf.size.toLong(), left).toInt())
                if (n < 0) {
                    if (left > 0) throw IOException("${content.path} ended $left bytes early")
                    break
                }
                sink(buf, 0, n)
                if (left > 0) left -= n
            }
        }
    }
}

// Reads instead of skip(): FileInputStream.skip() happily skips past the end, which made an offset beyond the
// file write an empty or short file that still verified.
private fun skipFully(input: InputStream, count: Long, path: RelPath, buf: ByteArray) {
    if (count < 0) throw IOException("Bad offset $count in $path")
    var left = count
    while (left > 0) {
        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
        if (n < 0) throw IOException("$path ends before offset $count")
        left -= n
    }
}

private fun sizeAndSha256(input: InputStream): Pair<Long, String> {
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(64 * 1024)
    var size = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        md.update(buf, 0, n)
        size += n
    }
    return size to Hashes.toHex(md.digest())
}
