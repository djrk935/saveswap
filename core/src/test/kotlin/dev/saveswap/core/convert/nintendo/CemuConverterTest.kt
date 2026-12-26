package dev.saveswap.core.convert.nintendo

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Plans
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

class CemuConverterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val src by lazy { LocalVfs(tmp.newFolder("src")) }
    private val dst by lazy { LocalVfs(tmp.newFolder("dst")) }
    private val cemu = CemuConverter()
    private val unit = "mlc01/usr/save/00050000/101c9500"
    private val key = "00050000101C9500"

    private fun p(s: String) = RelPath.of(s)

    private fun meta(titleId: String = "00050000101c9500", name: String = "Zelda BotW") = ParseFixtures.metaXml(
        "<title_id type=\"hexBinary\" length=\"8\">$titleId</title_id>\n" +
            "<shortname_en type=\"string\" length=\"256\">$name</shortname_en>",
    )

    private fun put(vfs: LocalVfs, path: String, bytes: ByteArray) {
        p(path).parent?.takeIf { !it.isRoot }?.let(vfs::mkdirs)
        vfs.writeBytes(p(path), bytes)
    }

    /** A save folder as Cemu on the PC leaves it: meta/meta.xml, user/common and one save file per account. */
    private fun pcSave(at: String, vararg accounts: String, withMeta: Boolean = true, titleId: String = "00050000101c9500") {
        if (withMeta) put(src, "$at/meta/meta.xml", meta(titleId))
        put(src, "$at/user/common/common.dat", "common from PC".toByteArray())
        for (a in accounts) put(src, "$at/user/$a/slot0.dat", "save of $a".toByteArray())
    }

    private fun pick(path: String) = Source(src, p(path), p(path).name)

    /** The Thor's current save: two meta files, an old common file and one old file per account. */
    private fun thorSave(vararg accounts: String): Target {
        put(dst, "$unit/meta/meta.xml", meta(name = "Thor copy"))
        put(dst, "$unit/meta/saveinfo.xml", "thor info".toByteArray())
        put(dst, "$unit/user/common/old.dat", "old".toByteArray())
        for (a in accounts) put(dst, "$unit/user/$a/old.dat", "old $a".toByteArray())
        return Target(dst, "cemu", UnitKind.FOLDER, p(unit), exists = true, gameKey = key)
    }

    private fun newUnit() = Target(dst, "cemu", UnitKind.FOLDER, p(unit), exists = false, gameKey = key)

    private fun files(): List<String> =
        Plans.sourceTree(Source(dst, p(unit), "unit")).let { t -> t.files.map { t.relative(it).value }.sorted() }

    private fun text(path: String) = String(dst.readBytes(p("$unit/$path")), Charsets.UTF_8)

    @Test
    fun tidFolderReplacesTheSaveUnderTheThorsAccount() {
        pcSave("101c9500", "80000002")
        val source = pick("101c9500")
        val d = assertNotNull(cemu.detect(source))
        assertEquals(ConverterIds.WIIU_CEMU, d.converterId)
        assertEquals(key, d.gameKey)
        assertEquals(3, d.fileCount)
        assertTrue(d.summary.startsWith("Cemu save for Zelda BotW, 3 files, "), d.summary)

        val plan = cemu.plan(source, thorSave("80000005"))
        assertTrue(plan.warnings.isEmpty(), plan.warnings.toString())
        assertFalse(plan.needsSecondConfirm)
        plan.applyForTest()
        assertEquals(listOf("meta/meta.xml", "user/80000005/slot0.dat", "user/common/common.dat"), files())
        assertEquals("save of 80000002", text("user/80000005/slot0.dat"))
        assertEquals("common from PC", text("user/common/common.dat"))
        assertContentEquals(meta(), dst.readBytes(p("$unit/meta/meta.xml")))
    }

    @Test
    fun defaultAccountWhenAddingOrWhenTheThorHasNone() {
        pcSave("101c9500", "80000002")
        val add = cemu.plan(pick("101c9500"), newUnit())
        assertEquals(
            listOf(
                "mlc01", "mlc01/usr", "mlc01/usr/save", "mlc01/usr/save/00050000", unit,
                "$unit/meta", "$unit/user", "$unit/user/80000001", "$unit/user/common",
            ),
            add.mkdirs.map { it.value },
        )
        assertTrue(add.deletes.isEmpty())
        add.applyForTest()
        assertEquals(listOf("meta/meta.xml", "user/80000001/slot0.dat", "user/common/common.dat"), files())
        assertEquals("save of 80000002", text("user/80000001/slot0.dat"))

        dst.delete(p(unit))
        cemu.plan(pick("101c9500"), thorSave()).applyForTest()
        assertEquals(listOf("meta/meta.xml", "user/80000001/slot0.dat", "user/common/common.dat"), files())
    }

    @Test
    fun severalPcAccountsAreRefused() {
        pcSave("101c9500", "80000001", "80000002")
        assertNull(cemu.detect(pick("101c9500")))
        val e = assertFailsWith<ConvertException> { cemu.plan(pick("101c9500"), thorSave("80000001")) }
        assertTrue("own account" in e.message!!, e.message)
        assertTrue("80000001, 80000002" in e.message!!, e.message)
    }

    @Test
    fun aSaveWithNoFilesInUserIsRefusedAndTheThorsSaveIsKept() {
        // What Cemu leaves when a game made its save folder but never saved: meta files and empty user folders.
        put(src, "101c9500/meta/meta.xml", meta())
        put(src, "101c9500/meta/iconTex.tga", "icon".toByteArray())
        src.mkdirs(p("101c9500/user/common"))
        src.mkdirs(p("101c9500/user/80000001"))
        put(src, "metaonly/101c9500/meta/meta.xml", meta())
        val target = thorSave("80000001")
        val otherNewUnit = Target(dst, "cemu", UnitKind.FOLDER, p("mlc01/usr/save/00050000/10143500"), exists = false, gameKey = null)
        for (path in listOf("101c9500", "metaonly/101c9500")) {
            assertNull(cemu.detect(pick(path)), path)
            for (t in listOf(target, otherNewUnit)) {
                val e = assertFailsWith<ConvertException>(path) { cemu.plan(pick(path), t) }
                assertTrue("no save data" in e.message!!, e.message)
            }
        }
        assertEquals(listOf("meta/meta.xml", "meta/saveinfo.xml", "user/80000001/old.dat", "user/common/old.dat"), files())
    }

    @Test
    fun otherThorAccountsKeepTheirSaves() {
        pcSave("101c9500", "80000004")
        val plan = cemu.plan(pick("101c9500"), thorSave("80000001", "80000003"))
        assertTrue(plan.needsSecondConfirm)
        assertTrue("80000001" in plan.warnings.single(), plan.warnings.toString())
        plan.applyForTest()
        assertEquals(
            listOf("meta/meta.xml", "user/80000001/slot0.dat", "user/80000003/old.dat", "user/common/common.dat"),
            files(),
        )
        assertEquals("save of 80000004", text("user/80000001/slot0.dat"))
    }

    @Test
    fun severalThorAccountsWithoutTheDefaultAreRefused() {
        pcSave("101c9500", "80000001")
        val e = assertFailsWith<ConvertException> { cemu.plan(pick("101c9500"), thorSave("80000002", "80000003")) }
        assertEquals(
            "This game's save on the Thor has 2 Cemu accounts (80000002, 80000003) and none is Cemu's default, 80000001, " +
                "so SaveSwap can't tell which one is yours. On the Thor, move the other accounts' folders out of user/ in " +
                "this save, then replace again.",
            e.message,
        )
    }

    @Test
    fun findsTheOneSaveInACopiedMlcFolder() {
        pcSave("mlc01/usr/save/00050000/101c9500", "80000001")
        put(src, "mlc01/usr/title/00050000/101c9500/code/app.xml", "code".toByteArray())
        put(src, "mlc01/usr/title/00050000/101c9500/meta/meta.xml", meta())
        put(src, "mlc01/usr/boss/00050000/101c9500/user/80000001/boss.dat", "spotpass".toByteArray())
        val d = assertNotNull(cemu.detect(pick("mlc01")))
        assertEquals(key, d.gameKey)
        assertEquals(3, d.fileCount)
        cemu.plan(pick("mlc01"), thorSave("80000001")).applyForTest()
        assertEquals(listOf("meta/meta.xml", "user/80000001/slot0.dat", "user/common/common.dat"), files())
        assertEquals("save of 80000001", text("user/80000001/slot0.dat"))
    }

    @Test
    fun aPicked00050000FolderWithOneGameIsTakenAndTwoGamesAreRefused() {
        pcSave("00050000/101c9500", "80000001")
        assertEquals(key, assertNotNull(cemu.detect(pick("00050000"))).gameKey)
        pcSave("00050000/10143500", "80000001", titleId = "0005000010143500")
        assertNull(cemu.detect(pick("00050000")))
        val e = assertFailsWith<ConvertException> { cemu.plan(pick("00050000"), thorSave("80000001")) }
        assertTrue("2 Wii U games" in e.message!!, e.message)
    }

    @Test
    fun aFolderHoldingUserTakesTheGameFromMetaXml() {
        pcSave("zelda save", "80000001")
        assertEquals(key, assertNotNull(cemu.detect(pick("zelda save"))).gameKey)
        pcSave("no meta", "80000001", withMeta = false)
        val d = assertNotNull(cemu.detect(pick("no meta")))
        assertNull(d.gameKey)
        assertTrue(d.summary.startsWith("Cemu save, 2 files, "), d.summary)
        cemu.plan(pick("zelda save"), newUnit()).applyForTest()
        assertEquals(listOf("meta/meta.xml", "user/80000001/slot0.dat", "user/common/common.dat"), files())
    }

    @Test
    fun aSaveWithoutMetaKeepsTheThorsMeta() {
        pcSave("101c9500", "80000001", withMeta = false)
        cemu.plan(pick("101c9500"), thorSave("80000001")).applyForTest()
        assertEquals(
            listOf("meta/meta.xml", "meta/saveinfo.xml", "user/80000001/slot0.dat", "user/common/common.dat"),
            files(),
        )
        assertEquals("thor info", text("meta/saveinfo.xml"))
    }

    @Test
    fun anotherGameNeedsASecondConfirm() {
        pcSave("10143500", "80000001", titleId = "0005000010143500")
        val plan = cemu.plan(pick("10143500"), thorSave("80000001"))
        assertEquals(listOf("This save is for 0005000010143500, but you picked 00050000101C9500."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
    }

    @Test
    fun refusesWhatIsNotACemuSave() {
        put(src, "file.dat", "x".toByteArray())
        put(src, "random/notes.txt", "x".toByteArray())
        put(src, "101c9500/code/app.xml", "install".toByteArray()) // the game's install folder, not its save
        put(src, "101c9500/content/x.bin", "install".toByteArray())
        put(src, "101c9500/meta/meta.xml", meta())
        src.mkdirs(p("hollow/101c9500/user/80000001")) // a save folder without a single file
        val target = thorSave("80000001")
        for (path in listOf("file.dat", "random", "101c9500", "hollow/101c9500", "missing")) {
            assertNull(cemu.detect(pick(path)), path)
            assertFailsWith<ConvertException>(path) { cemu.plan(pick(path), target) }
        }
    }

    @Test
    fun refusesFileTargets() {
        pcSave("101c9500", "80000001")
        val target = Target(dst, "cemu", UnitKind.FILE, p(unit), exists = false, gameKey = key)
        assertFailsWith<ConvertException> { cemu.plan(pick("101c9500"), target) }
    }
}
