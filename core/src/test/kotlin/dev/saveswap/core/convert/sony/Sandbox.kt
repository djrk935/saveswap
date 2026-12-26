package dev.saveswap.core.convert.sony

import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.fs.writeBytes
import dev.saveswap.core.model.UnitKind
import org.junit.rules.TemporaryFolder

/** Two plain folders standing in for the staged pick ([src]) and the Thor ([thor]), with the shortcuts converter tests share. */
class Sandbox(tmp: TemporaryFolder) {
    val src = LocalVfs(tmp.newFolder("src"))
    val thor = LocalVfs(tmp.newFolder("thor"))

    /** Writes [bytes] at [path] in [vfs], creating its folders. */
    fun put(vfs: LocalVfs, path: String, bytes: ByteArray) {
        val p = RelPath.of(path)
        p.parent?.let { vfs.mkdirs(it) }
        vfs.writeBytes(p, bytes)
    }

    /** The pick at [path] in [src], shown under its own name, as the pipeline stages it. */
    fun source(path: String) = Source(src, RelPath.of(path), path.substringAfterLast('/'))

    /** A unit at [path] on the Thor. */
    fun target(kind: UnitKind, path: String, exists: Boolean, key: String?) =
        Target(thor, "emu", kind, RelPath.of(path), exists, key)

    /** The bytes at [path] on the Thor. */
    fun read(path: String): ByteArray = thor.readBytes(RelPath.of(path))

    /** Every file under [folder] on the Thor, relative to it, with its bytes as a list (so maps compare by value). */
    fun files(folder: String): Map<String, List<Byte>> {
        val tree = Plans.sourceTree(Source(thor, RelPath.of(folder), folder))
        return tree.files.associate { tree.relative(it).value to thor.readBytes(it.path).toList() }
    }

    /** The same for [src]. */
    fun sourceFiles(folder: String): Map<String, List<Byte>> {
        val tree = Plans.sourceTree(Source(src, RelPath.of(folder), folder))
        return tree.files.associate { tree.relative(it).value to src.readBytes(it.path).toList() }
    }
}
