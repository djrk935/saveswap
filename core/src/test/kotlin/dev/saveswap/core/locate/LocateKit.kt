package dev.saveswap.core.locate

import dev.saveswap.core.catalog.Catalog
import dev.saveswap.core.catalog.EmulatorEntry
import dev.saveswap.core.fs.LocalVfs
import java.io.File
import java.nio.file.Files

/** Catalog entries and byte helpers for the locate tests. */
internal object LocateKit {
    fun entry(id: String): EmulatorEntry = Catalog.bundled().emulators.single { it.id == id }

    fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun bytes(n: Int) = ByteArray(n) { it.toByte() }
}

/**
 * Files and folders under [root], seen through a [LocalVfs]. Names in one folder must not differ only by case:
 * the temporary folder can be case-insensitive (macOS).
 */
internal class Tree(val root: File) {
    val vfs = LocalVfs(root)

    init {
        root.mkdirs()
    }

    fun dir(path: String, modified: Long? = null) = apply {
        val f = File(root, path)
        f.mkdirs()
        if (modified != null) f.setLastModified(modified)
    }

    fun file(path: String, bytes: ByteArray = byteArrayOf(1), modified: Long? = null) = apply {
        val f = File(root, path)
        f.parentFile.mkdirs()
        f.writeBytes(bytes)
        if (modified != null) f.setLastModified(modified)
    }

    fun text(path: String, text: String) = file(path, text.toByteArray())

    fun link(path: String, target: File) = apply {
        val f = File(root, path)
        f.parentFile.mkdirs()
        Files.createSymbolicLink(f.toPath(), target.toPath())
    }
}
