package dev.saveswap.core.convert

import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.SubVfs
import dev.saveswap.core.fs.VfsException
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.fs.writeBytes
import dev.saveswap.core.model.UnitKind
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlansTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun vfs(name: String) = LocalVfs(tmp.newFolder(name))
    private fun p(s: String) = RelPath.of(s)

    @Test
    fun replaceWritesEverythingDeletesStaleKeepsKept() {
        val src = vfs("src"); val dst = vfs("dst")
        src.mkdirs(p("pick/sub")); src.mkdirs(p("pick/empty"))
        src.writeBytes(p("pick/a.bin"), byteArrayOf(1))
        src.writeBytes(p("pick/sub/b.bin"), byteArrayOf(2, 2))
        dst.mkdirs(p("unit/old")); dst.mkdirs(p("unit/k")); dst.mkdirs(p("unit/empty"))
        dst.writeBytes(p("unit/a.bin"), byteArrayOf(9))
        dst.writeBytes(p("unit/old/stale.bin"), byteArrayOf(9))
        dst.writeBytes(p("unit/.yuzu_save_size"), byteArrayOf(9))
        dst.writeBytes(p("unit/k/.yuzu_save_size"), byteArrayOf(9))
        dst.writeBytes(p("unit/sub"), byteArrayOf(9)) // a file where the source has a folder

        val source = Source(src, p("pick"), "pick")
        val target = Target(dst, "eden", UnitKind.FOLDER, p("unit"), exists = true, gameKey = null)
        val plan = Plans.folderPlan(source, Plans.sourceTree(source), target, keep = { it.name == ".yuzu_save_size" })

        assertEquals(listOf("unit/old", "unit/sub"), plan.deletes.map { it.value }.sorted())
        assertEquals(listOf("unit/sub"), plan.mkdirs.map { it.value }) // unit/empty already exists
        assertEquals(listOf("unit/a.bin", "unit/sub/b.bin"), plan.writes.map { it.dst.value })
        assertTrue(plan.writes.all { (it.content as Content.FromSource).length < 0 })

        plan.applyForTest()
        val tree = Plans.sourceTree(Source(dst, p("unit"), "unit"))
        assertEquals(
            listOf(".yuzu_save_size", "a.bin", "k/.yuzu_save_size", "sub/b.bin"),
            tree.files.map { tree.relative(it).value }.sorted(),
        )
        assertEquals(listOf("empty", "k", "sub"), tree.folders.map { it.value }.sorted())
        assertEquals(listOf<Byte>(2, 2), dst.readBytes(p("unit/sub/b.bin")).toList())
    }

    @Test
    fun subVfsIsRootedAtItsFolder() {
        val dst = vfs("dst")
        dst.mkdirs(p("nand/user"))
        val sub = SubVfs(dst, p("nand"))
        sub.writeBytes(p("user/x"), byteArrayOf(7))
        assertEquals("user/x", sub.list(p("user")).single().path.value)
        assertEquals(RelPath.ROOT, sub.stat(RelPath.ROOT)!!.path)
        assertEquals(listOf<Byte>(7), dst.readBytes(p("nand/user/x")).toList())
        assertFailsWith<VfsException> { sub.delete(RelPath.ROOT) }
    }

    @Test
    fun addCreatesMissingAncestorsAndRefusesEmptyOccupiedOrLinkedSources() {
        val src = vfs("src"); val dst = vfs("dst")
        src.mkdirs(p("pick"))
        val source = Source(src, p("pick"), "pick")
        val target = Target(dst, "eden", UnitKind.FOLDER, p("user/save/P/T"), exists = false, gameKey = "T")
        assertFailsWith<ConvertException> { Plans.folderPlan(source, Plans.sourceTree(source), target) }

        src.writeBytes(p("pick/x"), byteArrayOf(1))
        dst.mkdirs(p("user"))
        val plan = Plans.folderPlan(source, Plans.sourceTree(source), target)
        assertEquals(listOf("user/save", "user/save/P", "user/save/P/T"), plan.mkdirs.map { it.value })

        dst.mkdirs(p("user/save/P/T"))
        assertFailsWith<ConvertException> { Plans.folderPlan(source, Plans.sourceTree(source), target) }

        val outside = tmp.newFolder("outside")
        Files.createSymbolicLink(File(tmp.root, "src/pick/link").toPath(), outside.toPath())
        assertFailsWith<ConvertException> { Plans.sourceTree(source) }
    }

    @Test
    fun replaceRefusesTargetsHoldingLinks() {
        val src = vfs("src"); val dst = vfs("dst")
        src.writeBytes(p("x"), byteArrayOf(1))
        dst.mkdirs(p("unit"))
        Files.createSymbolicLink(File(tmp.root, "dst/unit/link").toPath(), tmp.newFolder("elsewhere").toPath())
        val source = Source(src, RelPath.ROOT, "pick")
        val target = Target(dst, "eden", UnitKind.FOLDER, p("unit"), exists = true, gameKey = null)
        assertFailsWith<ConvertException> { Plans.folderPlan(source, Plans.sourceTree(source), target) }
    }

    @Test
    fun filePlanCreatesParentsOnlyForNewUnits() {
        val dst = vfs("dst")
        val target = Target(dst, "drastic", UnitKind.FILE, p("backup/game.dsv"), exists = false, gameKey = "game")
        val plan = Plans.filePlan(target, Content.Bytes(byteArrayOf(1)))
        assertEquals(listOf("backup"), plan.mkdirs.map { it.value })
        assertTrue(plan.deletes.isEmpty())
        val missing = Target(dst, "drastic", UnitKind.FILE, p("backup/game.dsv"), exists = true, gameKey = "game")
        assertFailsWith<ConvertException> { Plans.filePlan(missing, Content.Bytes(byteArrayOf(1))) }
        dst.mkdirs(p("backup")); dst.writeBytes(p("backup/game.dsv"), byteArrayOf(5))
        assertFailsWith<ConvertException> { Plans.filePlan(target, Content.Bytes(byteArrayOf(1))) } // add onto an existing file
    }
}
