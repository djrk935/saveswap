package dev.saveswap.core.fs

import java.io.InputStream
import java.io.OutputStream

/**
 * [vfs] seen from its folder [base]: every path is relative to [base], so an emulator's data root
 * (e.g. "nand" inside a provider) can be handed around as a root of its own. [base] itself can't be deleted.
 */
class SubVfs(private val vfs: Vfs, private val base: RelPath, override val label: String = vfs.label) : Vfs {
    private fun Entry.local() = copy(path = path.relativeTo(base))

    override fun stat(path: RelPath): Entry? = vfs.stat(base.resolve(path))?.local()

    override fun list(dir: RelPath): List<Entry> = vfs.list(base.resolve(dir)).map { it.local() }

    override fun openRead(path: RelPath): InputStream = vfs.openRead(base.resolve(path))

    override fun openWrite(path: RelPath): OutputStream = vfs.openWrite(base.resolve(path))

    override fun mkdirs(dir: RelPath) = vfs.mkdirs(base.resolve(dir))

    override fun delete(path: RelPath) {
        if (path.isRoot) throw VfsException("Refusing to delete the root of $label")
        vfs.delete(base.resolve(path))
    }
}
