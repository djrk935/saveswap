package dev.saveswap.core.fs

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelPathTest {
    @Test
    fun rejectsEveryEscape() {
        for (bad in listOf("/abs", "a/../b", "..", ".", "a//b", "a/", "a\\b", "a/\u0000")) {
            assertFailsWith<IllegalArgumentException>(bad) { RelPath.of(bad) }
            assertNull(RelPath.parseOrNull(bad))
        }
    }

    @Test
    fun navigation() {
        val p = RelPath.of("user/save/0000000000000000")
        assertEquals("0000000000000000", p.name)
        assertEquals(RelPath.of("user/save"), p.parent)
        assertEquals(RelPath.ROOT, RelPath.of("user").parent)
        assertTrue(p.isInside(RelPath.of("user")))
        assertFalse(RelPath.of("user2/x").isInside(RelPath.of("user")))
        assertEquals(RelPath.of("save/0000000000000000"), p.relativeTo(RelPath.of("user")))
        assertEquals(RelPath.of("a/b/c"), RelPath.of("a").resolve(RelPath.of("b/c")))
        assertFailsWith<IllegalArgumentException> { RelPath.ROOT.child("..") }
    }
}

class LocalVfsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun writeTruncatesAndReadsBack() {
        val vfs = LocalVfs(tmp.root)
        vfs.mkdirs(RelPath.of("a/b"))
        vfs.mkdirs(RelPath.of("a/b")) // reused, not duplicated
        val f = RelPath.of("a/b/save.bin")
        vfs.writeBytes(f, ByteArray(100) { 1 })
        vfs.writeBytes(f, byteArrayOf(7, 8))
        assertContentEquals(byteArrayOf(7, 8), vfs.readBytes(f))
        assertEquals(2L, vfs.stat(f)!!.size)
        assertEquals(listOf("b"), vfs.list(RelPath.of("a")).map { it.name })
        assertFailsWith<VfsException> { vfs.readBytes(f, maxBytes = 1) }
    }

    @Test
    fun walkAndDelete() {
        val vfs = LocalVfs(tmp.root)
        vfs.mkdirs(RelPath.of("u/x/y"))
        vfs.writeBytes(RelPath.of("u/x/y/1"), byteArrayOf(1))
        vfs.writeBytes(RelPath.of("u/2"), byteArrayOf(2))
        assertEquals(setOf("u/2", "u/x/y/1"), vfs.walkFiles(RelPath.of("u")).map { it.path.value }.toSet())
        vfs.delete(RelPath.of("u"))
        assertNull(vfs.stat(RelPath.of("u")))
        vfs.delete(RelPath.of("missing"))
        assertFailsWith<IllegalArgumentException> { vfs.delete(RelPath.ROOT) }
    }

    @Test
    fun refusesFoldersItCannotFullySee() {
        File(tmp.root, "odd").mkdir()
        File(tmp.root, "odd/a\\b.sav").writeText("x")
        val vfs = LocalVfs(tmp.root)
        assertFailsWith<VfsException> { vfs.list(RelPath.of("odd")) }
        assertFailsWith<VfsException> { vfs.walk(RelPath.ROOT).toList() }
    }

    @Test
    fun specialFilesAreNeverRead() {
        val fifo = File(tmp.root, "pipe")
        val made = runCatching { ProcessBuilder("mkfifo", fifo.path).start().waitFor() == 0 }.getOrDefault(false)
        org.junit.Assume.assumeTrue("mkfifo not available", made)
        val vfs = LocalVfs(tmp.root)
        val entry = vfs.stat(RelPath.of("pipe"))!!
        assertTrue(entry.isSymlink)
        assertEquals(emptyList(), vfs.walkFiles(RelPath.ROOT).toList())
        assertFailsWith<VfsException> { vfs.openRead(RelPath.of("pipe")) }
    }

    @Test
    fun neverGoesThroughSymlinks() {
        val outside = tmp.newFolder("outside")
        File(outside, "secret").writeText("keep")
        val root = tmp.newFolder("bottle")
        Files.createSymbolicLink(File(root, "dosdevices").toPath(), outside.toPath())
        val vfs = LocalVfs(root)

        val link = vfs.stat(RelPath.of("dosdevices"))!!
        assertTrue(link.isSymlink)
        assertFalse(link.isDirectory)
        assertEquals(emptyList(), vfs.walk(RelPath.ROOT).filter { !it.isSymlink }.toList())
        assertFailsWith<VfsException> { vfs.list(RelPath.of("dosdevices")) }
        assertFailsWith<VfsException> { vfs.readBytes(RelPath.of("dosdevices/secret")) }
        assertFailsWith<VfsException> { vfs.writeBytes(RelPath.of("dosdevices/new"), byteArrayOf(1)) }
        assertFailsWith<VfsException> { vfs.mkdirs(RelPath.of("dosdevices/x")) }

        vfs.delete(RelPath.of("dosdevices")) // removes the link only
        assertTrue(File(outside, "secret").exists())
        assertNull(vfs.stat(RelPath.of("dosdevices")))
    }
}
