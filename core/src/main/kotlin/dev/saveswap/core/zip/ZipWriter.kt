package dev.saveswap.core.zip

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.VfsException
import dev.saveswap.core.fs.walk
import java.io.Closeable
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes a zip to [out]: backups and exports (design §5.4 step 5, §5.7). Every name must pass [SafeZip]'s rules,
 * so whatever this writes extracts again; a name that breaks them throws [UnsafeZipException]. Files are
 * deflated, and ZIP64 is used when needed (Android's ZipOutputStream always allows it [VERIFIED]).
 * [close] finishes the zip and closes [out]. After any failure, the caller discards the partial zip.
 */
class ZipWriter(out: OutputStream) : Closeable {
    private val zip = ZipOutputStream(out)
    private val names = ZipNames()

    /**
     * Adds the file at [path] in [vfs] as entry [name]; returns the bytes written. Throws [VfsException] when that
     * differs from the size [Vfs.stat] lists, so a read that ended early (a provider or Shizuku pipe that died)
     * or a file still being written never passes as a full backup.
     */
    fun addFile(name: String, vfs: Vfs, path: RelPath): Long = addFile(name, vfs, path, vfs.stat(path))

    private fun addFile(name: String, vfs: Vfs, path: RelPath, listed: Entry?): Long {
        zip.putNextEntry(ZipEntry(fileName(name)))
        val size = vfs.openRead(path).use { it.copyTo(zip, 64 * 1024) }
        zip.closeEntry()
        if (size != listed?.size) throw VfsException("$path changed while it was zipped: read $size bytes, listed ${listed?.size}")
        return size
    }

    /** Adds [data] as entry [name]. */
    fun addBytes(name: String, data: ByteArray) {
        zip.putNextEntry(ZipEntry(fileName(name)))
        zip.write(data)
        zip.closeEntry()
    }

    /** Adds the folder entry "[name]/", so the folder comes back on restore even when empty. */
    fun addDirectory(name: String) {
        val (path, _) = names.claim(name.removeSuffix("/") + "/")
        zip.putNextEntry(ZipEntry(path.value + "/"))
        zip.closeEntry()
    }

    /**
     * Adds every regular file and every folder under the folder [root], skipping symlinks, named relative to
     * [root] inside the folder [prefix] ("" for none, else a [RelPath] with an optional trailing '/', which then
     * gets its own folder entry). When [root] is a file, adds just that file, named [prefix]/its file name.
     * Returns entry name -> uncompressed size, folders included as "name/" -> 0, ready for [ZipVerifier.verify].
     * Throws [VfsException] when [root] is missing or a symlink, or when a file reads back another size than
     * listed (see [addFile]).
     */
    fun writeTree(vfs: Vfs, root: RelPath, prefix: String = ""): Map<String, Long> {
        val base = RelPath.of(prefix.removeSuffix("/"))
        val top = vfs.stat(root) ?: throw VfsException("Nothing to zip at $root")
        if (top.isSymlink) throw VfsException("Refusing to zip a symlink: $root")
        val sizes = LinkedHashMap<String, Long>()
        if (!top.isDirectory) {
            val name = base.child(root.name).value
            sizes[name] = addFile(name, vfs, root, top)
            return sizes
        }
        if (!base.isRoot) {
            addDirectory(base.value)
            sizes["${base.value}/"] = 0L
        }
        for (entry in vfs.walk(root)) {
            if (entry.isSymlink) continue
            val name = base.resolve(entry.path.relativeTo(root)).value
            if (entry.isDirectory) {
                addDirectory(name)
                sizes["$name/"] = 0L
            } else {
                sizes[name] = addFile(name, vfs, entry.path, entry)
            }
        }
        return sizes
    }

    /** Finishes the zip and closes the stream it writes to. */
    override fun close() = zip.close()

    private fun fileName(name: String): String {
        val (path, isDir) = names.claim(name)
        if (isDir) throw UnsafeZipException("Not a file name: \"$name\"")
        return path.value
    }
}
