package dev.saveswap.core.zip

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.VfsException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** A fast, case-sensitive in-memory [Vfs] for tests. A file exists from the moment it is opened for writing. */
class MemoryVfs : Vfs {
    override val label = "memory"
    val files = HashMap<RelPath, ByteArray>()
    val dirs = hashSetOf(RelPath.ROOT)

    override fun stat(path: RelPath): Entry? = when (path) {
        in dirs -> Entry(path, isDirectory = true, size = 0, lastModified = 0)
        else -> files[path]?.let { Entry(path, isDirectory = false, size = it.size.toLong(), lastModified = 0) }
    }

    override fun list(dir: RelPath): List<Entry> {
        if (dir !in dirs) throw VfsException("Not a folder: $dir")
        return (dirs + files.keys).filter { !it.isRoot && it.parent == dir }.map { stat(it)!! }
    }

    override fun openRead(path: RelPath): InputStream =
        ByteArrayInputStream(files[path] ?: throw VfsException("Missing: $path"))

    override fun openWrite(path: RelPath): OutputStream {
        if (path.parent !in dirs) throw VfsException("Folder missing: ${path.parent}")
        if (path in dirs) throw VfsException("A folder is in the way: $path")
        files[path] = ByteArray(0)
        return object : ByteArrayOutputStream() {
            override fun close() {
                files[path] = toByteArray()
            }
        }
    }

    override fun mkdirs(dir: RelPath) {
        var current = RelPath.ROOT
        for (segment in dir.segments) {
            current = current.child(segment)
            if (current in files) throw VfsException("A file is in the way: $current")
            dirs += current
        }
    }

    override fun delete(path: RelPath) {
        require(!path.isRoot) { "Refusing to delete the root" }
        files.keys.removeAll { it.isInside(path) }
        dirs.removeAll { it.isInside(path) }
    }
}
