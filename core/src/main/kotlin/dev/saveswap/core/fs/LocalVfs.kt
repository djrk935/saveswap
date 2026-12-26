package dev.saveswap.core.fs

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/**
 * Plain files under [root]: All files access on the device, the Shizuku service, and tests.
 * The root itself is trusted; any path that goes through a symlink below it is refused.
 */
class LocalVfs(private val root: File, override val label: String = root.path) : Vfs {

    private fun file(path: RelPath): File = if (path.isRoot) root else File(root, path.value)

    /** Throws when a folder on the way to [path] is a symlink; also checks [path] itself when [includingLast]. */
    private fun checkNoLinks(path: RelPath, includingLast: Boolean) {
        val segments = path.segments
        var current = RelPath.ROOT
        for ((index, segment) in segments.withIndex()) {
            current = current.child(segment)
            if (index == segments.lastIndex && !includingLast) break
            if (Files.isSymbolicLink(file(current).toPath())) {
                throw VfsException("Refusing to go through a symlink: $current")
            }
        }
    }

    private fun attributes(path: RelPath): BasicFileAttributes? = try {
        Files.readAttributes(file(path).toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (e: NoSuchFileException) {
        null
    } catch (e: IOException) {
        throw VfsException("Can't read $path: ${e.message}", e)
    }

    private fun entry(path: RelPath, attrs: BasicFileAttributes) = Entry(
        path = path,
        isDirectory = attrs.isDirectory,
        size = if (attrs.isRegularFile) attrs.size() else 0L,
        lastModified = attrs.lastModifiedTime().toMillis(),
        isSymlink = attrs.isSymbolicLink || attrs.isOther,
    )

    override fun stat(path: RelPath): Entry? {
        checkNoLinks(path, includingLast = false)
        return attributes(path)?.let { entry(path, it) }
    }

    override fun list(dir: RelPath): List<Entry> {
        checkNoLinks(dir, includingLast = true)
        val folder = file(dir)
        if (!folder.isDirectory) throw VfsException("Not a folder: $dir")
        val names = folder.list() ?: throw VfsException("Can't list $dir")
        return names.mapNotNull { name ->
            val child = RelPath.parseOrNull(name)?.takeIf { it.segments.size == 1 }?.let { dir.resolve(it) }
                ?: throw VfsException("$dir holds a file named \"$name\" that SaveSwap can't handle safely; rename it")
            attributes(child)?.let { entry(child, it) }
        }
    }

    override fun openRead(path: RelPath): InputStream {
        checkNoLinks(path, includingLast = true)
        val attrs = attributes(path) ?: throw VfsException("File missing: $path")
        if (!attrs.isRegularFile) throw VfsException("Not a regular file: $path")
        return try {
            FileInputStream(file(path))
        } catch (e: IOException) {
            throw VfsException("Can't read $path: ${e.message}", e)
        }
    }

    override fun openWrite(path: RelPath): OutputStream {
        require(!path.isRoot) { "Can't write to the root" }
        checkNoLinks(path, includingLast = true)
        val parent = path.parent!!
        if (attributes(parent)?.isDirectory != true) throw VfsException("Folder missing: $parent")
        if (attributes(path)?.isDirectory == true) throw VfsException("A folder is in the way: $path")
        return try {
            FileOutputStream(file(path), false)
        } catch (e: IOException) {
            throw VfsException("Can't write $path: ${e.message}", e)
        }
    }

    override fun mkdirs(dir: RelPath) {
        var current = RelPath.ROOT
        for (segment in dir.segments) {
            current = current.child(segment)
            val attrs = attributes(current)
            when {
                attrs == null -> if (!file(current).mkdir() && attributes(current)?.isDirectory != true) {
                    throw VfsException("Can't create folder $current")
                }
                attrs.isSymbolicLink -> throw VfsException("Refusing to go through a symlink: $current")
                !attrs.isDirectory -> throw VfsException("A file is in the way: $current")
            }
        }
    }

    override fun delete(path: RelPath) {
        require(!path.isRoot) { "Refusing to delete the root" }
        checkNoLinks(path, includingLast = false)
        val attrs = attributes(path) ?: return
        if (attrs.isDirectory && !attrs.isSymbolicLink) {
            for (child in list(path)) delete(child.path)
        }
        try {
            Files.delete(file(path).toPath())
        } catch (e: NoSuchFileException) {
            // already gone
        } catch (e: IOException) {
            throw VfsException("Can't delete $path: ${e.message}", e)
        }
    }
}
