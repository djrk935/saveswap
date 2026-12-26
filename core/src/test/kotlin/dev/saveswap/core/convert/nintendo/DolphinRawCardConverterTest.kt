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
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DolphinRawCardConverterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val src by lazy { LocalVfs(tmp.newFolder("src")) }
    private val dst by lazy { LocalVfs(tmp.newFolder("dst")) }
    private val raw = DolphinRawCardConverter()
    private val unit = "GC/MemoryCardA.USA.raw"
    private val everyGame = "This replaces every game on Memory Card A."

    private fun p(s: String) = RelPath.of(s)

    /** A raw card of [mbit] megabits: random bytes, with the header's big-endian size field at 0x22. */
    private fun card(mbit: Int, seed: Int = mbit) = Random(seed).nextBytes(mbit * 0x20000).also {
        it[0x22] = (mbit shr 8).toByte()
        it[0x23] = mbit.toByte()
    }

    private fun put(vfs: LocalVfs, path: String, bytes: ByteArray) {
        p(path).parent?.takeIf { !it.isRoot }?.let(vfs::mkdirs)
        vfs.writeBytes(p(path), bytes)
    }

    private fun pick(path: String, bytes: ByteArray): Source {
        put(src, path, bytes)
        return Source(src, p(path), p(path).name)
    }

    private fun current(bytes: ByteArray): Target {
        put(dst, unit, bytes)
        return Target(dst, "dolphin", UnitKind.CARD, p(unit), exists = true, gameKey = "MemoryCardA.USA.raw")
    }

    @Test
    fun everyDolphinCardSizeIsAccepted() {
        src.mkdirs(RelPath.ROOT)
        for ((mbit, blocks) in listOf(4 to 59, 8 to 123, 16 to 251, 32 to 507, 64 to 1019, 128 to 2043)) {
            val name = "MemoryCardA.$mbit.raw"
            RandomAccessFile(File(tmp.root, "src/$name"), "rw").use {
                it.seek(0x22)
                it.writeShort(mbit)
                it.setLength(mbit * 0x20000L)
            }
            val d = assertNotNull(raw.detect(Source(src, p(name), name)), name)
            assertEquals(ConverterIds.GC_RAW_CARD, d.converterId)
            assertNull(d.gameKey)
            assertEquals(1, d.fileCount)
            assertEquals(mbit * 0x20000L, d.totalBytes)
            assertTrue(d.summary.startsWith("GameCube memory card, $blocks blocks, "), d.summary)
        }
    }

    @Test
    fun replacingACardAlwaysWarnsAboutEveryGame() {
        val bytes = card(4)
        val plan = raw.plan(pick("MemoryCardA.USA.raw", bytes), current(card(4, seed = 1)))
        assertEquals(listOf(everyGame), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
        assertEquals(-1L, (plan.writes.single().content as Content.FromSource).length)
        plan.applyForTest()
        assertContentEquals(bytes, dst.readBytes(p(unit)))
    }

    @Test
    fun aCardOfAnotherSizeAlsoWarnsWithBothSizes() {
        val plan = raw.plan(pick("big.raw", card(8)), current(card(4)))
        assertEquals(listOf(everyGame, "The picked save is 1,048,576 bytes, but the current one is 524,288 bytes."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
    }

    @Test
    fun addModeCreatesTheGcFolder() {
        val bytes = card(4)
        put(src, "card/MemoryCardA.USA.raw", bytes)
        val target = Target(dst, "dolphin", UnitKind.CARD, p(unit), exists = false, gameKey = "MemoryCardA.USA.raw")
        val plan = raw.plan(Source(src, p("card"), "card.zip"), target)
        assertEquals(listOf("GC"), plan.mkdirs.map { it.value })
        assertEquals(listOf(everyGame), plan.warnings)
        plan.applyForTest()
        assertContentEquals(bytes, dst.readBytes(p(unit)))
    }

    @Test
    fun refusesOtherSizesAndHeaders() {
        val cases = mapOf(
            "not a card size" to pick("odd.raw", ByteArray(0x80000 + 0x2000)),
            "header says 8 Mbit" to pick("liar.raw", card(4).also { it[0x23] = 8 }),
            "empty" to pick("empty.raw", ByteArray(0)),
            "a PS2 card" to pick("Mcd001.ps2", ByteArray(8_650_752)),
            "missing" to Source(src, p("gone.raw"), "gone.raw"),
        )
        val target = current(card(4))
        for ((name, source) in cases) {
            assertNull(raw.detect(source), name)
            assertFailsWith<ConvertException>(name) { raw.plan(source, target) }
        }
    }

    @Test
    fun aGciPickedForACardTargetExplainsSlotA() {
        val source = pick("01-GALE-SuperSmashBros0110290334.gci", ParseFixtures.gci())
        assertNull(raw.detect(source))
        val e = assertFailsWith<ConvertException> { raw.plan(source, current(card(4))) }
        val message = e.message!!
        for (part in listOf("Settings › Config › GameCube › GameCube Slot A Device", "Options › Configuration › GameCube › Slot A")) {
            assertTrue(part in message, message)
        }
    }

    @Test
    fun refusesFileAndFolderTargets() {
        val source = pick("MemoryCardA.USA.raw", card(4))
        for (kind in listOf(UnitKind.FILE, UnitKind.FOLDER)) {
            val target = Target(dst, "dolphin", kind, p(unit), exists = false, gameKey = null)
            assertFailsWith<ConvertException>(kind.name) { raw.plan(source, target) }
        }
    }
}
