package dev.saveswap.core.convert.sony

import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.applyForTest
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.UnitKind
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

private const val ECC_8MB = 8_650_752
private const val ECC_16MB = 17_301_504
private const val RAW_8MB = 8_388_608

/** A formatted PS2 card of [size] bytes: the superblock magic, then a pattern that differs per [seed]. */
private fun ps2Card(size: Int, seed: Int = 1): ByteArray =
    ByteArray(size) { (it * seed + 3).toByte() }.also { "Sony PS2 Memory Card Format 1.2.0.0".toByteArray().copyInto(it) }

class Ps2CardConverterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val box by lazy { Sandbox(tmp) }
    private val converter = Ps2CardConverter()

    @Test
    fun aWholeCardReplaceWarnsAndCopiesTheCardByteForByte() {
        val card = ps2Card(ECC_8MB)
        box.put(box.src, "Mcd001.ps2", card)
        box.put(box.thor, "memcards/Mcd001.ps2", ps2Card(ECC_8MB, seed = 5))

        val found = assertNotNull(converter.detect(box.source("Mcd001.ps2")))
        assertEquals(ConverterIds.PS2_CARD, found.converterId)
        assertEquals("PS2 memory card, 8 MB", found.summary)
        assertEquals("Mcd001.ps2", found.gameKey)
        assertEquals(ECC_8MB.toLong(), found.totalBytes)

        val plan = converter.plan(box.source("Mcd001.ps2"), box.target(UnitKind.CARD, "memcards/Mcd001.ps2", exists = true, key = "Mcd001.ps2"))
        assertEquals(listOf(WHOLE_CARD_WARNING), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
        assertEquals(-1L, (plan.writes.single().content as Content.FromSource).length)
        plan.applyForTest()
        assertContentEquals(card, box.read("memcards/Mcd001.ps2"))
    }

    @Test
    fun aPerGameCardIsKeyedByTheSerialInItsName() {
        val card = ps2Card(ECC_8MB)
        box.put(box.src, "God of War (slus-21274).ps2", card)
        box.put(box.thor, "memcards/SLUS-21274.ps2", ps2Card(ECC_8MB, seed = 7))
        val source = box.source("God of War (slus-21274).ps2")
        assertEquals("SLUS-21274", converter.detect(source)?.gameKey)

        val plan = converter.plan(source, box.target(UnitKind.FILE, "memcards/SLUS-21274.ps2", exists = true, key = "SLUS-21274"))
        assertEquals(emptyList(), plan.warnings)
        assertFalse(plan.needsSecondConfirm)
        plan.applyForTest()
        assertContentEquals(card, box.read("memcards/SLUS-21274.ps2"))

        box.put(box.src, "SCUS-97399.ps2", card)
        val other = converter.plan(box.source("SCUS-97399.ps2"), box.target(UnitKind.FILE, "memcards/SLUS-21274.ps2", exists = true, key = "SLUS-21274"))
        assertEquals(listOf("This save is for SCUS-97399, but you picked SLUS-21274."), other.warnings)
        assertTrue(other.needsSecondConfirm)
    }

    @Test
    fun aDifferentEccFormIsRefusedAndADifferentCapacityWarns() {
        box.put(box.src, "card.bin", ps2Card(RAW_8MB))
        box.put(box.thor, "memcards/Mcd001.ps2", ps2Card(ECC_8MB))
        val card = box.target(UnitKind.CARD, "memcards/Mcd001.ps2", exists = true, key = "Mcd001.ps2")
        assertEquals("PS2 memory card without ECC, 8 MB", converter.detect(box.source("card.bin"))?.summary)
        val e = assertFailsWith<ConvertException> { converter.plan(box.source("card.bin"), card) }
        assertEquals("This card is 8 MB without ECC; the Thor's has ECC. Convert it on the PC first.", e.message)

        box.put(box.thor, "memcards/raw.ps2", ps2Card(RAW_8MB))
        box.put(box.src, "Mcd002.ps2", ps2Card(ECC_8MB))
        val noEcc = box.target(UnitKind.CARD, "memcards/raw.ps2", exists = true, key = "raw.ps2")
        val reverse = assertFailsWith<ConvertException> { converter.plan(box.source("Mcd002.ps2"), noEcc) }
        assertEquals("This card is 8 MB with ECC; the Thor's has no ECC. Convert it on the PC first.", reverse.message)

        val big = ps2Card(ECC_16MB)
        box.put(box.src, "Big.ps2", big)
        val plan = converter.plan(box.source("Big.ps2"), card)
        assertEquals(listOf(WHOLE_CARD_WARNING, "This card is 16 MB; the Thor's is 8 MB."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
        plan.applyForTest()
        assertContentEquals(big, box.read("memcards/Mcd001.ps2"))
    }

    @Test
    fun aCardWithoutEccGoesWhereTheThorsFormIsAlsoWithoutEcc() {
        val card = ps2Card(RAW_8MB)
        box.put(box.src, "card.mc2", card)
        box.put(box.thor, "memcards/raw.ps2", ps2Card(RAW_8MB, seed = 9))
        val replace = converter.plan(box.source("card.mc2"), box.target(UnitKind.CARD, "memcards/raw.ps2", exists = true, key = "raw.ps2"))
        assertEquals(listOf(WHOLE_CARD_WARNING), replace.warnings)
        replace.applyForTest()
        assertContentEquals(card, box.read("memcards/raw.ps2"))

        // A new card's form follows its name, as PCSX2 reads it: .bin and .mc2 carry no ECC.
        converter.plan(box.source("card.mc2"), box.target(UnitKind.CARD, "memcards/Mcd002.bin", exists = false, key = "Mcd002.bin")).applyForTest()
        assertContentEquals(card, box.read("memcards/Mcd002.bin"))
    }

    @Test
    fun aFolderCardWhereTheThorsCardFileShouldBeIsRefusedWithTheConvertAdvice() {
        box.put(box.src, "Mcd001.ps2", ps2Card(ECC_8MB))
        box.put(box.thor, "memcards/Mcd001.ps2/_pcsx2_superblock", ByteArray(16))
        val e = assertFailsWith<ConvertException> {
            converter.plan(box.source("Mcd001.ps2"), box.target(UnitKind.CARD, "memcards/Mcd001.ps2", exists = true, key = "Mcd001.ps2"))
        }
        assertTrue("folder card" in e.message!! && "Settings › Memory Cards › Convert" in e.message!!, e.message)
    }

    @Test
    fun anUpperCaseTargetExtensionIsRefused() {
        box.put(box.src, "Mcd001.ps2", ps2Card(ECC_8MB))
        box.put(box.thor, "memcards/Mcd001.PS2", ps2Card(ECC_8MB))
        val e = assertFailsWith<ConvertException> {
            converter.plan(box.source("Mcd001.ps2"), box.target(UnitKind.CARD, "memcards/Mcd001.PS2", exists = true, key = "Mcd001.PS2"))
        }
        assertTrue("lower-case" in e.message!!, e.message)
    }

    @Test
    fun refusesOddSizesBlankCardsAndPs1Cards() {
        val target = box.target(UnitKind.CARD, "memcards/Mcd001.ps2", exists = false, key = "Mcd001.ps2")
        val cases = listOf(
            Triple("odd.ps2", ByteArray(1_000_000).also { "Sony PS2 Memory Card Format".toByteArray().copyInto(it) }, "not a PS2 memory card"),
            Triple("blank.ps2", ByteArray(ECC_8MB) { 0xFF.toByte() }, "never formatted"),
            Triple("ps1.mcd", ByteArray(131072).also { "MC".toByteArray().copyInto(it) }, "not a PS2 memory card"),
        )
        for ((name, bytes, message) in cases) {
            box.put(box.src, name, bytes)
            assertNull(converter.detect(box.source(name)), name)
            val e = assertFailsWith<ConvertException>(name) { converter.plan(box.source(name), target) }
            assertTrue(message in e.message!!, e.message)
        }
    }

    @Test
    fun aPickedFolderMayHoldArmsx2ImportLeftoversButOneCardOnly() {
        val card = ps2Card(ECC_8MB)
        box.put(box.src, "pick/Mcd001.ps2", card)
        box.put(box.src, "pick/.import.part/partial", byteArrayOf(1, 2, 3))
        assertNotNull(converter.detect(box.source("pick")))
        val plan = converter.plan(box.source("pick"), box.target(UnitKind.CARD, "memcards/Mcd001.ps2", exists = false, key = "Mcd001.ps2"))
        plan.applyForTest()
        assertContentEquals(card, box.read("memcards/Mcd001.ps2"))

        box.put(box.src, "pick/Mcd002.ps2", card)
        assertNull(converter.detect(box.source("pick")))
        val e = assertFailsWith<ConvertException> {
            converter.plan(box.source("pick"), box.target(UnitKind.CARD, "memcards/Mcd002.ps2", exists = false, key = "Mcd002.ps2"))
        }
        assertTrue("2 items (Mcd001.ps2, Mcd002.ps2)" in e.message!!, e.message)
    }

    @Test
    fun aThorCardOfNoKnownCardSizeIsNotReplaced() {
        box.put(box.src, "Mcd001.ps2", ps2Card(ECC_8MB))
        box.put(box.thor, "memcards/Mcd001.ps2", ByteArray(1000))
        val e = assertFailsWith<ConvertException> {
            converter.plan(box.source("Mcd001.ps2"), box.target(UnitKind.CARD, "memcards/Mcd001.ps2", exists = true, key = "Mcd001.ps2"))
        }
        assertEquals("The Thor's card is 1,000 bytes, which isn't a PS2 memory card size, so SaveSwap won't replace it", e.message)
    }

    @Test
    fun addModeCreatesTheCardAndANewPs2CardNeedsEcc() {
        val card = ps2Card(ECC_8MB)
        box.put(box.src, "SLES-50330.ps2", card)
        val target = box.target(UnitKind.FILE, "memcards/SLES-50330.ps2", exists = false, key = "SLES-50330")
        val plan = converter.plan(box.source("SLES-50330.ps2"), target)
        assertEquals(listOf("memcards"), plan.mkdirs.map { it.value })
        assertEquals(emptyList(), plan.warnings)
        plan.applyForTest()
        assertContentEquals(card, box.read("memcards/SLES-50330.ps2"))

        box.put(box.src, "SLES-50331.bin", ps2Card(RAW_8MB))
        val fresh = box.target(UnitKind.FILE, "memcards/SLES-50331.ps2", exists = false, key = "SLES-50331")
        val e = assertFailsWith<ConvertException> { converter.plan(box.source("SLES-50331.bin"), fresh) }
        assertEquals("This card is 8 MB without ECC; a new .ps2 card needs ECC. Convert it on the PC first.", e.message)
    }

    @Test
    fun aFolderCardOrOneOfItsSavesIsRefusedWithTheConvertAdvice() {
        box.put(box.src, "Mcd001.ps2/_pcsx2_superblock", ByteArray(64))
        box.put(box.src, "Mcd001.ps2/BASLUS-21274GOW/_pcsx2_index", "{}".toByteArray())
        box.put(box.src, "Mcd001.ps2/BASLUS-21274GOW/data", byteArrayOf(1))
        val target = box.target(UnitKind.CARD, "memcards/Mcd001.ps2", exists = false, key = "Mcd001.ps2")
        for (pick in listOf("Mcd001.ps2", "Mcd001.ps2/BASLUS-21274GOW")) {
            assertNull(converter.detect(box.source(pick)), pick)
            val e = assertFailsWith<ConvertException>(pick) { converter.plan(box.source(pick), target) }
            assertTrue("Settings › Memory Cards › Convert" in e.message!!, e.message)
        }
        box.put(box.src, "Mcd009.ps2", ps2Card(ECC_8MB))
        val folder = box.target(UnitKind.FOLDER, "memcards/Mcd009.ps2/BASLUS-21274GOW", exists = false, key = null)
        assertFailsWith<ConvertException> { converter.plan(box.source("Mcd009.ps2"), folder) }
    }
}

class Ps2FolderCardConverterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val box by lazy { Sandbox(tmp) }
    private val converter = Ps2FolderCardConverter()
    private val save = "BASLUS-21274GOW"

    /** A PC folder card holding one save (with PCSX2's per-save metadata) and a deleted one. */
    private fun pcFolderCard() {
        box.put(box.src, "Mcd001.ps2/_pcsx2_superblock", ByteArray(0x2000) { 0x53 })
        box.put(box.src, "Mcd001.ps2/_pcsx2_index", "{\$ROOT: {timeCreated: 1, timeModified: 2}}".toByteArray())
        box.put(box.src, "Mcd001.ps2/$save/_pcsx2_index", "{\$ROOT: {timeCreated: 3}, icon.sys: {order: 1}}".toByteArray())
        box.put(box.src, "Mcd001.ps2/$save/_pcsx2_meta_directory", ByteArray(0x200) { 0x11 })
        box.put(box.src, "Mcd001.ps2/$save/_pcsx2_meta/icon.sys", ByteArray(0x200) { 0x22 })
        box.put(box.src, "Mcd001.ps2/$save/icon.sys", ByteArray(964) { 0x33 })
        box.put(box.src, "Mcd001.ps2/$save/$save", ByteArray(5000) { it.toByte() })
        box.put(box.src, "Mcd001.ps2/_pcsx2_deleted_BESLES-50330/old", byteArrayOf(9))
    }

    /** The Thor's folder card, with an older copy of the same save (one stale file) and another game's save. */
    private fun thorFolderCard() {
        box.put(box.thor, "memcards/Mcd001.ps2/_pcsx2_superblock", ByteArray(0x2000) { 0x54 })
        box.put(box.thor, "memcards/Mcd001.ps2/_pcsx2_index", "thor root".toByteArray())
        box.put(box.thor, "memcards/Mcd001.ps2/$save/_pcsx2_index", "old".toByteArray())
        box.put(box.thor, "memcards/Mcd001.ps2/$save/$save", ByteArray(100))
        box.put(box.thor, "memcards/Mcd001.ps2/$save/stale.bin", byteArrayOf(1))
        box.put(box.thor, "memcards/Mcd001.ps2/BESLES-50330/data", byteArrayOf(7))
    }

    private fun unit(exists: Boolean = true, key: String? = save) =
        box.target(UnitKind.FOLDER, "memcards/Mcd001.ps2/$save", exists, key)

    @Test
    fun aSaveFolderFromAPcFolderCardReplacesTheThorsCopyWithEveryFile() {
        pcFolderCard()
        thorFolderCard()
        val source = box.source("Mcd001.ps2/$save")
        val found = assertNotNull(converter.detect(source))
        assertEquals(ConverterIds.PS2_FOLDER_CARD_SAVE, found.converterId)
        assertEquals(save, found.gameKey)
        assertEquals(5, found.fileCount)
        assertEquals("PS2 save $save from a PCSX2 folder card, 5 files, 7 KB", found.summary)

        val plan = converter.plan(source, unit())
        assertEquals(emptyList(), plan.warnings)
        assertEquals(listOf(RelPath.of("memcards/Mcd001.ps2/$save/stale.bin")), plan.deletes)
        plan.applyForTest()
        assertEquals(box.sourceFiles("Mcd001.ps2/$save"), box.files("memcards/Mcd001.ps2/$save"))
        assertContentEquals(ByteArray(0x2000) { 0x54 }, box.read("memcards/Mcd001.ps2/_pcsx2_superblock"))
        assertContentEquals("thor root".toByteArray(), box.read("memcards/Mcd001.ps2/_pcsx2_index"))
        assertContentEquals(byteArrayOf(7), box.read("memcards/Mcd001.ps2/BESLES-50330/data"))
    }

    @Test
    fun aWholeFolderCardWithOneSaveGivesThatSaveAndNoCardLevelFiles() {
        pcFolderCard()
        thorFolderCard()
        assertEquals(save, converter.detect(box.source("Mcd001.ps2"))?.gameKey)
        val plan = converter.plan(box.source("Mcd001.ps2"), unit())
        assertTrue(plan.writes.none { it.dst.name == "_pcsx2_superblock" || it.dst.value.contains("_pcsx2_deleted_") })
        plan.applyForTest()
        assertEquals(box.sourceFiles("Mcd001.ps2/$save"), box.files("memcards/Mcd001.ps2/$save"))
    }

    @Test
    fun aFolderCardWithSeveralSavesOrNoneIsRefused() {
        pcFolderCard()
        box.put(box.src, "Mcd001.ps2/BESLES-50330/data", byteArrayOf(1))
        assertNull(converter.detect(box.source("Mcd001.ps2")))
        val e = assertFailsWith<ConvertException> { converter.plan(box.source("Mcd001.ps2"), unit(exists = false)) }
        assertTrue("2 saves ($save, BESLES-50330)" in e.message!!, e.message)

        box.put(box.src, "Empty.ps2/_pcsx2_superblock", ByteArray(16))
        val none = assertFailsWith<ConvertException> { converter.plan(box.source("Empty.ps2"), unit(exists = false)) }
        assertTrue("no saves" in none.message!!, none.message)

        box.put(box.src, "Husk/_pcsx2_index", "{}".toByteArray())
        val husk = assertFailsWith<ConvertException> { converter.plan(box.source("Husk"), unit(exists = false)) }
        assertTrue("no save files" in husk.message!!, husk.message)
    }

    @Test
    fun aCardFileForAFolderCardTargetIsRefusedWithTheConvertAdvice() {
        thorFolderCard()
        box.put(box.src, "Mcd001.ps2", ByteArray(ECC_8MB).also { "Sony PS2 Memory Card Format".toByteArray().copyInto(it) })
        box.put(box.src, "zip/Mcd001.ps2", ByteArray(ECC_8MB))
        for (pick in listOf("Mcd001.ps2", "zip")) {
            assertNull(converter.detect(box.source(pick)), pick)
            val e = assertFailsWith<ConvertException>(pick) { converter.plan(box.source(pick), unit()) }
            assertTrue("Settings › Memory Cards › Convert" in e.message!!, e.message)
        }
    }

    @Test
    fun addModeCreatesTheSaveFolderInsideTheThorsFolderCard() {
        pcFolderCard()
        box.put(box.thor, "memcards/Mcd001.ps2/_pcsx2_superblock", ByteArray(16))
        val plan = converter.plan(box.source("Mcd001.ps2/$save"), unit(exists = false))
        assertEquals(
            listOf("memcards/Mcd001.ps2/$save", "memcards/Mcd001.ps2/$save/_pcsx2_meta"),
            plan.mkdirs.map { it.value },
        )
        plan.applyForTest()
        assertEquals(box.sourceFiles("Mcd001.ps2/$save"), box.files("memcards/Mcd001.ps2/$save"))
    }

    @Test
    fun anotherGamesSaveWarnsAndAPlainFolderOrNonFolderCardIsRefused() {
        pcFolderCard()
        thorFolderCard()
        val other = box.target(UnitKind.FOLDER, "memcards/Mcd001.ps2/BESLES-50330", exists = true, key = "BESLES-50330")
        val plan = converter.plan(box.source("Mcd001.ps2/$save"), other)
        assertEquals(listOf("This save is for $save, but you picked BESLES-50330."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)

        box.put(box.thor, "plain/$save/x", byteArrayOf(1))
        val notACard = box.target(UnitKind.FOLDER, "plain/$save", exists = true, key = save)
        val e = assertFailsWith<ConvertException> { converter.plan(box.source("Mcd001.ps2/$save"), notACard) }
        assertTrue("isn't a PCSX2 folder card" in e.message!!, e.message)

        box.put(box.src, "random/file.txt", byteArrayOf(1))
        assertNull(converter.detect(box.source("random")))
        assertFailsWith<ConvertException> { converter.plan(box.source("random"), unit()) }
        assertFailsWith<ConvertException> {
            converter.plan(box.source("Mcd001.ps2/$save"), box.target(UnitKind.CARD, "memcards/Mcd002.ps2", exists = false, key = null))
        }
    }
}
