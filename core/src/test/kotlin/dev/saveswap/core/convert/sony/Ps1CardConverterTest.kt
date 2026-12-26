package dev.saveswap.core.convert.sony

import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.applyForTest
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

class Ps1CardConverterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val box by lazy { Sandbox(tmp) }
    private val converter = Ps1CardConverter()
    private val card = ParseFixtures.ps1Card()
    private val gme = ByteArray(3904).also { "123-456-STD".toByteArray().copyInto(it) } + card
    private val vgs = ByteArray(64).also { "VgsM".toByteArray().copyInto(it) } + card

    @Test
    fun aWindowsPerGameCardReplacesTheThorsCardUnderTheThorsName() {
        box.put(box.src, "Final Fantasy VII_ Disc 1_1.mcd", card)
        box.put(box.thor, "memcards/Final Fantasy VII: Disc 1_1.mcd", ByteArray(131072))
        val source = box.source("Final Fantasy VII_ Disc 1_1.mcd")

        val found = assertNotNull(converter.detect(source))
        assertEquals(ConverterIds.PS1_CARD, found.converterId)
        assertEquals("PS1 memory card, 128 KB", found.summary)
        assertEquals("Final Fantasy VII_ Disc 1", found.gameKey)
        assertEquals(1, found.fileCount)
        assertEquals(131072L, found.totalBytes)

        val target = box.target(UnitKind.FILE, "memcards/Final Fantasy VII: Disc 1_1.mcd", exists = true, key = "Final Fantasy VII: Disc 1")
        val plan = converter.plan(source, target)
        assertEquals(emptyList(), plan.warnings) // the names match once both sides are normalized
        assertFalse(plan.needsSecondConfirm)
        val content = plan.writes.single().content as Content.FromSource
        assertEquals(0L, content.offset)
        assertEquals(-1L, content.length)
        plan.applyForTest()
        assertContentEquals(card, box.read("memcards/Final Fantasy VII: Disc 1_1.mcd"))
    }

    @Test
    fun headeredCardsLoseExactlyTheirHeader() {
        val raw = ByteArray(131072).also { card.copyInto(it) } // a .gme that is really a raw card
        val cases = listOf(
            Triple("Spyro.gme", gme, 3904L),
            Triple("Spyro.mem", vgs, 64L),
            Triple("Tekken.VGS", vgs, 64L),
            Triple("Raw.gme", raw, 0L),
        )
        cases.forEachIndexed { i, (name, bytes, header) ->
            box.put(box.src, name, bytes)
            val found = assertNotNull(converter.detect(box.source(name)), name)
            if (header > 0) assertTrue(".${name.substringAfterLast('.').lowercase()}" in found.summary, found.summary)

            val path = "memcards/shared_card_${i + 1}.mcd"
            val plan = converter.plan(box.source(name), box.target(UnitKind.CARD, path, exists = false, key = "shared_card_${i + 1}"))
            val content = plan.writes.single().content as Content.FromSource
            assertEquals(header, content.offset, name)
            assertEquals(if (header > 0) 131072L else -1L, content.length, name)
            plan.applyForTest()
            assertContentEquals(card, box.read(path), name)
        }
    }

    @Test
    fun refusesFilesThatAreNotPs1Cards() {
        val target = box.target(UnitKind.FILE, "memcards/Game_1.mcd", exists = false, key = "Game")
        val cases = mapOf(
            "Pokemon.sav" to ByteArray(131072) { 0xFF.toByte() }, // the right size, but no "MC" header frame
            "Short.mcd" to card.copyOf(131071),
            "Long.mcr" to card + byteArrayOf(0),
            "Notes.txt" to card,
            "Card.psx" to ByteArray(256) + card,
            "Blank.gme" to ByteArray(3904) + ByteArray(131072),
            "Huge.mcd" to ByteArray(200_000),
        )
        for ((name, bytes) in cases) {
            box.put(box.src, name, bytes)
            assertNull(converter.detect(box.source(name)), name)
            val e = assertFailsWith<ConvertException>(name) { converter.plan(box.source(name), target) }
            assertTrue("not a PS1 memory card" in e.message!!, e.message)
        }
    }

    @Test
    fun aSharedCardReplaceWarnsThatEveryGameOnItChanges() {
        box.put(box.src, "epsxe000.mcr", card)
        box.put(box.thor, "memcards/shared_card_1.mcd", ByteArray(131072))
        val target = box.target(UnitKind.CARD, "memcards/shared_card_1.mcd", exists = true, key = "shared_card_1")
        val plan = converter.plan(box.source("epsxe000.mcr"), target)
        assertEquals(listOf(WHOLE_CARD_WARNING), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
        plan.applyForTest()
        assertContentEquals(card, box.read("memcards/shared_card_1.mcd"))
    }

    @Test
    fun anotherGamesCardAndAnOddSizedTargetNeedASecondConfirm() {
        box.put(box.src, "Crash Bandicoot_1.mcd", card)
        box.put(box.thor, "memcards/Spyro the Dragon_1.mcd", ByteArray(8192))
        val target = box.target(UnitKind.FILE, "memcards/Spyro the Dragon_1.mcd", exists = true, key = "Spyro the Dragon")
        val plan = converter.plan(box.source("Crash Bandicoot_1.mcd"), target)
        assertEquals(
            listOf(
                "This save is for Crash Bandicoot, but you picked Spyro the Dragon.",
                "The new file is 131,072 bytes, but the current one is 8,192 bytes.",
            ),
            plan.warnings,
        )
        assertTrue(plan.needsSecondConfirm)
    }

    @Test
    fun addModeTakesTheOnlyFileOfAPickedFolderAndCreatesTheMemcardsFolder() {
        box.put(box.src, "pick/Crash Bandicoot_1.mcd", card)
        val target = box.target(UnitKind.FILE, "memcards/Crash Bandicoot_1.mcd", exists = false, key = "Crash Bandicoot")
        assertEquals("Crash Bandicoot", converter.detect(box.source("pick"))?.gameKey)
        val plan = converter.plan(box.source("pick"), target)
        assertEquals(listOf("memcards"), plan.mkdirs.map { it.value })
        assertEquals(emptyList(), plan.warnings)
        plan.applyForTest()
        assertContentEquals(card, box.read("memcards/Crash Bandicoot_1.mcd"))
    }

    @Test
    fun refusesFoldersWithMoreThanOneFileAndFolderTargets() {
        box.put(box.src, "pick/a_1.mcd", card)
        box.put(box.src, "pick/b_1.mcd", card)
        val target = box.target(UnitKind.FILE, "memcards/a_1.mcd", exists = false, key = "a")
        assertNull(converter.detect(box.source("pick")))
        val e = assertFailsWith<ConvertException> { converter.plan(box.source("pick"), target) }
        assertTrue("2 items (a_1.mcd, b_1.mcd)" in e.message!!, e.message)

        box.put(box.src, "one_1.mcd", card)
        val folder = box.target(UnitKind.FOLDER, "memcards/one", exists = false, key = null)
        assertFailsWith<ConvertException> { converter.plan(box.source("one_1.mcd"), folder) }
    }
}
