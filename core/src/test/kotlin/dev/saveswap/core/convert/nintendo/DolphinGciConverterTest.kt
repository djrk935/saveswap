package dev.saveswap.core.convert.nintendo

import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.applyForTest
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.fs.writeBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.ParseFixtures
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DolphinGciConverterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val src by lazy { LocalVfs(tmp.newFolder("src")) }
    private val dst by lazy { LocalVfs(tmp.newFolder("dst")) }
    private val gci = DolphinGciConverter()
    private val unit = "GC/USA/Card A/01-GALE-SuperSmashBros0110290334.gci"

    private fun p(s: String) = RelPath.of(s)

    private fun put(vfs: LocalVfs, path: String, bytes: ByteArray) {
        p(path).parent?.takeIf { !it.isRoot }?.let(vfs::mkdirs)
        vfs.writeBytes(p(path), bytes)
    }

    private fun pick(path: String, bytes: ByteArray): Source {
        put(src, path, bytes)
        return Source(src, p(path), p(path).name)
    }

    private fun current(bytes: ByteArray, key: String?): Target {
        put(dst, unit, bytes)
        return Target(dst, "dolphin", UnitKind.FILE, p(unit), exists = true, gameKey = key)
    }

    @Test
    fun gciReplacesTheCurrentFileWhole() {
        val bytes = ParseFixtures.gci()
        val source = pick("01-GALE-SuperSmashBros0110290334.gci", bytes)
        val d = assertNotNull(gci.detect(source))
        assertEquals(ConverterIds.GC_GCI, d.converterId)
        assertEquals("GALE01", d.gameKey)
        assertEquals("GameCube save for Super Smash Bros. Melee (GALE01), 1 block", d.summary)
        assertEquals(1, d.fileCount)
        assertEquals(bytes.size.toLong(), d.totalBytes)

        val plan = gci.plan(source, current(ParseFixtures.gci(comment2 = "Older"), "GALE01"))
        assertTrue(plan.warnings.isEmpty(), plan.warnings.toString())
        assertFalse(plan.needsSecondConfirm)
        assertEquals(-1L, (plan.writes.single().content as Content.FromSource).length)
        plan.applyForTest()
        assertContentEquals(bytes, dst.readBytes(p(unit)))
    }

    @Test
    fun theOnlyFileOfAPickedFolderInAddMode() {
        val bytes = ParseFixtures.gci(blocks = 3, comment1 = "")
        put(src, "melee/save.gci", bytes)
        val source = Source(src, p("melee"), "melee.zip")
        val d = assertNotNull(gci.detect(source))
        assertEquals("GALE01", d.gameKey)
        assertEquals("GameCube save GALE01, 3 blocks", d.summary)
        val plan = gci.plan(source, Target(dst, "dolphin", UnitKind.FILE, p(unit), exists = false, gameKey = "GALE01"))
        assertEquals(listOf("GC", "GC/USA", "GC/USA/Card A"), plan.mkdirs.map { it.value })
        assertFalse(plan.needsSecondConfirm)
        plan.applyForTest()
        assertContentEquals(bytes, dst.readBytes(p(unit)))
    }

    @Test
    fun anotherGameOrSizeNeedsASecondConfirm() {
        val plan = gci.plan(pick("a.gci", ParseFixtures.gci()), current(ParseFixtures.gci(gameCode = "GMSE"), "GMSE01"))
        assertEquals(listOf("This save is for GALE01, but you picked GMSE01."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)

        val resized = gci.plan(pick("b.gci", ParseFixtures.gci(blocks = 2)), current(ParseFixtures.gci(), "GALE01"))
        assertEquals(listOf("The picked save is 16,448 bytes, but the current one is 8,256 bytes."), resized.warnings)
        assertTrue(resized.needsSecondConfirm)
    }

    @Test
    fun anotherSaveFileOfTheSameGameNeedsASecondConfirm() {
        val plan = gci.plan(pick("a.gci", ParseFixtures.gci()), current(ParseFixtures.gci(fileName = "SmashSlot2"), "GALE01"))
        assertEquals(
            listOf(
                "This is GALE01's save file \"SuperSmashBros0110290334\", but the file you picked on the Thor is its save " +
                    "file \"SmashSlot2\"; Dolphin keeps these as two different saves.",
            ),
            plan.warnings,
        )
        assertTrue(plan.needsSecondConfirm)
        // The same save file (same game, same internal name) with other contents needs no extra tap.
        val same = gci.plan(pick("b.gci", ParseFixtures.gci(comment2 = "Newer")), current(ParseFixtures.gci(), "GALE01"))
        assertTrue(same.warnings.isEmpty(), same.warnings.toString())
    }

    @Test
    fun refusesBadHeadersSizesAndShapes() {
        val good = ParseFixtures.gci()
        put(src, "two/a.gci", good)
        put(src, "two/b.gci", good)
        val cases = mapOf(
            "lower-case game code" to pick("lower.gci", ParseFixtures.gci(gameCode = "gale")),
            "one byte too many" to pick("long.gci", good + byteArrayOf(0)),
            "one byte short" to pick("short.gci", good.copyOf(good.size - 1)),
            "no blocks" to pick("zero.gci", ParseFixtures.gci(blocks = 0)),
            "empty" to pick("empty.gci", ByteArray(0)),
            "two files" to Source(src, p("two"), "two"),
            "missing" to Source(src, p("gone.gci"), "gone.gci"),
        )
        val target = current(good, "GALE01")
        for ((name, source) in cases) {
            assertNull(gci.detect(source), name)
            assertFailsWith<ConvertException>(name) { gci.plan(source, target) }
        }
    }

    @Test
    fun aRawCardPickedForAGciTargetExplainsSlotA() {
        val card = ByteArray(0x80000).also { it[0x23] = 4 }
        val source = pick("MemoryCardA.USA.raw", card)
        assertNull(gci.detect(source))
        val e = assertFailsWith<ConvertException> { gci.plan(source, current(ParseFixtures.gci(), "GALE01")) }
        val message = e.message!!
        for (part in listOf("Tools › Memory Card Manager › Export as .gci", "Options › Configuration › GameCube › Slot A", "Settings › Config › GameCube › GameCube Slot A Device")) {
            assertTrue(part in message, message)
        }
    }

    @Test
    fun refusesCardAndFolderTargets() {
        val source = pick("a.gci", ParseFixtures.gci())
        for (kind in listOf(UnitKind.CARD, UnitKind.FOLDER)) {
            val target = Target(dst, "dolphin", kind, p(unit), exists = false, gameKey = "GALE01")
            assertFailsWith<ConvertException>(kind.name) { gci.plan(source, target) }
        }
    }
}
