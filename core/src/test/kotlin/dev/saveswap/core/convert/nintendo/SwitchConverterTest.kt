package dev.saveswap.core.convert.nintendo

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.applyForTest
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.fs.walkFiles
import dev.saveswap.core.fs.writeBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pipeline.Stager
import dev.saveswap.core.zip.ZipFixtures
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SwitchConverterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val converter = SwitchConverter()
    private val src by lazy { LocalVfs(tmp.newFolder("src")) }
    private val dst by lazy { LocalVfs(tmp.newFolder("dst")) }

    private fun p(s: String) = RelPath.of(s)

    /** Writes each path with its text or bytes, creating folders; a path ending in "/" is an empty folder. */
    private fun put(vfs: LocalVfs, vararg files: Pair<String, Any>) {
        for ((path, content) in files) {
            if (path.endsWith("/")) {
                vfs.mkdirs(p(path.dropLast(1)))
                continue
            }
            p(path).parent?.takeIf { !it.isRoot }?.let { vfs.mkdirs(it) }
            vfs.writeBytes(p(path), content as? ByteArray ?: content.toString().toByteArray())
        }
    }

    /** Every file under [dir], by its path relative to [dir], with its text. */
    private fun texts(vfs: Vfs, dir: String): Map<String, String> =
        vfs.walkFiles(p(dir)).associate { it.path.relativeTo(p(dir)).value to String(vfs.readBytes(it.path)) }.toSortedMap()

    /** A Ryujinx ExtraData file: SaveDataExtraData, whose first u64 (little-endian) is the program ID. */
    private fun extraData(titleId: Long) = ByteBuffer.allocate(0x200).order(ByteOrder.LITTLE_ENDIAN).putLong(titleId).array()

    private fun source(root: String) = Source(src, p(root), p(root).name)

    private fun target(path: String = UNIT, exists: Boolean = true, key: String? = TITLE) =
        Target(dst, "eden", UnitKind.FOLDER, p(path), exists, key)

    @Test
    fun registryHoldsTheSwitchAnd3dsConverters() {
        assertEquals(
            listOf(ConverterIds.SWITCH_EDEN, ConverterIds.N3DS_SAVE, ConverterIds.N3DS_EXTDATA),
            SwitchAnd3dsConverters.all.map { it.id },
        )
    }

    @Test
    fun ryujinxSaveDataFolderCopiesOnlyItsZeroFolder() {
        put(
            src,
            "0000000000000001/0/main.sav" to "new",
            "0000000000000001/0/slots/1.bin" to "s1",
            "0000000000000001/1/main.sav" to "working",
            "0000000000000001/1/extra.bin" to "w",
            "0000000000000001/_/main.sav" to "temp",
            "0000000000000001/.lock" to "",
            "0000000000000001/ExtraData0" to extraData(0x0100F2C0115B6000),
            "0000000000000001/ExtraData1" to extraData(0x01007EF00011E000),
            "0000000000000001/ExtraData_" to extraData(0x01007EF00011E000),
        )
        put(dst, "$UNIT/main.sav" to "old", "$UNIT/stale.bin" to "x", "$UNIT/.yuzu_save_size" to "size")
        val source = source("0000000000000001")

        val found = assertNotNull(converter.detect(source))
        assertEquals(ConverterIds.SWITCH_EDEN, found.converterId)
        assertEquals(TITLE, found.gameKey)
        assertEquals(2, found.fileCount)
        assertEquals(5L, found.totalBytes)
        assertEquals("Ryujinx save, 2 files, 5 B", found.summary)

        val plan = converter.plan(source, target())
        assertEquals(listOf("$UNIT/main.sav", "$UNIT/slots/1.bin"), plan.writes.map { it.dst.value })
        assertEquals(listOf("$UNIT/stale.bin"), plan.deletes.map { it.value })
        assertTrue(plan.warnings.isEmpty())
        assertFalse(plan.needsSecondConfirm)
        plan.applyForTest()
        assertEquals(mapOf(".yuzu_save_size" to "size", "main.sav" to "new", "slots/1.bin" to "s1"), texts(dst, UNIT))
    }

    @Test
    fun osClutterBesideARyujinxSaveIsIgnoredAndNotCopied() {
        put(
            src,
            "0000000000000005/0/main.sav" to "new",
            "0000000000000005/0/.DS_Store" to "mac",
            "0000000000000005/1/main.sav" to "working",
            "0000000000000005/ExtraData0" to extraData(0x0100F2C0115B6000),
            "0000000000000005/.DS_Store" to "mac",
            "0000000000000005/__MACOSX/0/._main.sav" to "fork",
            "0000000000000005/Thumbs.db" to "win",
            "0000000000000005/desktop.ini" to "win",
        )
        put(dst, "$UNIT/main.sav" to "old")
        val source = source("0000000000000005")

        val found = assertNotNull(converter.detect(source))
        assertEquals(TITLE, found.gameKey)
        assertEquals("Ryujinx save, 1 file, 3 B", found.summary)
        converter.plan(source, target()).applyForTest()
        assertEquals(mapOf("main.sav" to "new"), texts(dst, UNIT))
    }

    @Test
    fun ryujinxFolderWithoutZeroTakesOneAndItsExtraData1() {
        put(src, "0000000000000002/1/a.bin" to "one", "0000000000000002/ExtraData1" to extraData(0x0100F2C0115B6000))
        val source = source("0000000000000002")
        assertEquals(TITLE, converter.detect(source)?.gameKey)

        val plan = converter.plan(source, target(exists = false))
        val chain = UNIT.split('/').runningReduce { a, b -> "$a/$b" }
        assertEquals(chain, plan.mkdirs.map { it.value })
        assertTrue(plan.deletes.isEmpty())
        plan.applyForTest()
        assertEquals(mapOf("a.bin" to "one"), texts(dst, UNIT))
    }

    @Test
    fun emptyCommitFolderMeansRyujinxHasNoSaveYet() {
        put(
            src,
            "0000000000000003/0/" to "",
            "0000000000000003/1/a.bin" to "working",
            "0000000000000003/ExtraData0" to extraData(0x0100F2C0115B6000),
            "1/" to "",
            "0000000000000004/ExtraData0" to extraData(0x0100F2C0115B6000),
        )
        for (root in listOf("0000000000000003", "1", "0000000000000004")) {
            val source = source(root)
            assertEquals(0, assertNotNull(converter.detect(source), root).fileCount)
            val e = assertFailsWith<ConvertException>(root) { converter.plan(source, target()) }
            assertEquals("Ryujinx has no saved data in this folder yet: play and save on the PC first", e.message)
        }
    }

    @Test
    fun ryujinxSaveFoldersFurtherDownAreFoundOrRefused() {
        put(
            src,
            "save/0000000000000001/0/main.sav" to "new",
            "save/0000000000000001/1/main.sav" to "working",
            "save/0000000000000001/ExtraData0" to extraData(0x0100F2C0115B6000),
            "save/0000000000000001/.lock" to "",
            "Zelda backup/0000000000000005/1/a.bin" to "one",
        )
        put(dst, "$UNIT/main.sav" to "old", "$UNIT/.yuzu_save_size" to "size")

        // Ryujinx's bis/user/save holding one game: that game's 0/, never the save-data folder as it is.
        val found = assertNotNull(converter.detect(source("save")))
        assertEquals(TITLE, found.gameKey)
        assertEquals("Ryujinx save, 1 file, 3 B", found.summary)
        val plan = converter.plan(source("save"), target())
        assertEquals(listOf("$UNIT/main.sav"), plan.writes.map { it.dst.value })
        plan.applyForTest()
        assertEquals(mapOf(".yuzu_save_size" to "size", "main.sav" to "new"), texts(dst, UNIT))

        // A folder around a 16-digit save-data folder: its 1/, game unknown.
        val wrapped = assertNotNull(converter.detect(source("Zelda backup")))
        assertNull(wrapped.gameKey)
        assertEquals("Ryujinx save, 1 file, 3 B", wrapped.summary)

        // Several games: refused, never copied as they are.
        put(src, "save/0000000000000002/0/b.bin" to "b", "save/0000000000000002/ExtraData0" to extraData(0x01007EF00011E000))
        val e = assertFailsWith<ConvertException> { converter.plan(source("save"), target()) }
        assertEquals(
            "This folder holds 2 Switch saves (0000000000000001, 0000000000000002): copy just the one game's folder.",
            e.message,
        )
    }

    @Test
    fun ryujinxTitleFromExtraDataWarnsOnAnotherGame() {
        put(src, "0000000000000007/0/a.bin" to "a", "0000000000000007/ExtraData0" to extraData(0x01007EF00011E000))
        put(dst, "$UNIT/a.bin" to "old")
        val plan = converter.plan(source("0000000000000007"), target())
        assertEquals(listOf("This save is for 01007EF00011E000, but you picked $TITLE."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
    }

    @Test
    fun malformedExtraDataNeverBreaksDetection() {
        put(
            src,
            "0000000000000008/0/a.bin" to "a",
            "0000000000000008/ExtraData0" to byteArrayOf(1, 2, 3), // too short for a program ID
            "0000000000000008/ExtraData1" to extraData(0x0100F2C0115B6000),
            "0000000000000009/0/a.bin" to "a",
            "0000000000000009/ExtraData0" to ByteArray(64 * 1024 + 1), // over the read cap
            "0000000000000009/ExtraData1" to ByteArray(0x200), // a zero program ID
        )
        assertEquals(TITLE, converter.detect(source("0000000000000008"))?.gameKey)
        val unknown = assertNotNull(converter.detect(source("0000000000000009")))
        assertNull(unknown.gameKey)
        assertTrue(converter.plan(source("0000000000000009"), target(exists = false)).warnings.isEmpty())
    }

    @Test
    fun namesThatCantBePathsAreRefusedNotCrashed() {
        put(src, "$TITLE/save.dat" to "s")
        File(tmp.root, "src/$TITLE/back\\slash").writeText("x")
        assertNull(converter.detect(source(TITLE)))
        assertFailsWith<ConvertException> { converter.plan(source(TITLE), target()) }
    }

    @Test
    fun oneFolderAloneIsTheSaveToo() {
        put(src, "1/main.sav" to "work")
        val found = assertNotNull(converter.detect(source("1")))
        assertNull(found.gameKey)
        assertEquals("Ryujinx save, 1 file, 4 B", found.summary)
        converter.plan(source("1"), target(exists = false)).applyForTest()
        assertEquals(mapOf("main.sav" to "work"), texts(dst, UNIT))
    }

    @Test
    fun zeroFolderIsTheSaveItselfWithTheGameUnknown() {
        put(src, "0/main.sav" to "new", "0/dir/b.sav" to "b")
        val source = source("0")
        val found = assertNotNull(converter.detect(source))
        assertNull(found.gameKey)
        assertEquals("Ryujinx save, 2 files, 4 B", found.summary)

        // A new account-layout save: the plan creates the folders the unit is missing.
        val account = "user/save/account/8b1e6f2b8c1d1f4a82716f5e3e7d0c9a/0100F2C0115B6000/0"
        put(dst, "user/save/" to "")
        val plan = converter.plan(source, target(account, exists = false))
        assertEquals(
            listOf(
                "user/save/account",
                "user/save/account/8b1e6f2b8c1d1f4a82716f5e3e7d0c9a",
                "user/save/account/8b1e6f2b8c1d1f4a82716f5e3e7d0c9a/0100F2C0115B6000",
                account,
                "$account/dir",
            ),
            plan.mkdirs.map { it.value },
        )
        assertTrue(plan.warnings.isEmpty())
        plan.applyForTest()
        assertEquals(mapOf("dir/b.sav" to "b", "main.sav" to "new"), texts(dst, account))
    }

    @Test
    fun yuzuTitleFolderNeverCopiesOrDeletesTheSaveSizeFile() {
        put(
            src,
            "$TITLE/save.dat" to "new",
            "$TITLE/.yuzu_save_size" to "pc-size",
            "$TITLE/sub/.yuzu_save_size" to "game",
        )
        put(dst, "$UNIT/save.dat" to "old", "$UNIT/.yuzu_save_size" to "thor-size", "$UNIT/old.dat" to "x")
        val source = source(TITLE)
        val found = assertNotNull(converter.detect(source))
        assertEquals(TITLE, found.gameKey)
        assertEquals("Eden/yuzu save, 2 files, 7 B", found.summary)

        val plan = converter.plan(source, target())
        // Only the top-level size file is the emulator's; one deeper down is the game's own.
        assertEquals(listOf("$UNIT/save.dat", "$UNIT/sub/.yuzu_save_size"), plan.writes.map { it.dst.value })
        assertEquals(listOf("$UNIT/old.dat"), plan.deletes.map { it.value })
        plan.applyForTest()
        assertEquals(
            mapOf(".yuzu_save_size" to "thor-size", "save.dat" to "new", "sub/.yuzu_save_size" to "game"),
            texts(dst, UNIT),
        )
    }

    @Test
    fun citronTitleFolderLeavesItsExtraDataOutAndKeepsTheTargets() {
        put(
            src,
            "$TITLE/save.dat" to "new",
            "$TITLE/ExtraData0" to extraData(0x0100F2C0115B6000),
            "$TITLE/ExtraData1" to extraData(0x0100F2C0115B6000),
            "$TITLE/.citron_save_size" to "pc",
        )
        put(dst, "$UNIT/save.dat" to "old", "$UNIT/ExtraData0" to "thor0", "$UNIT/.citron_save_size" to "thor")
        val found = assertNotNull(converter.detect(source(TITLE)))
        assertEquals(TITLE, found.gameKey)
        assertEquals("Eden/yuzu save, 1 file, 3 B", found.summary)

        val plan = converter.plan(source(TITLE), target())
        assertEquals(listOf("$UNIT/save.dat"), plan.writes.map { it.dst.value })
        assertTrue(plan.deletes.isEmpty())
        plan.applyForTest()
        assertEquals(mapOf(".citron_save_size" to "thor", "ExtraData0" to "thor0", "save.dat" to "new"), texts(dst, UNIT))
    }

    @Test
    fun nestedYuzuTreeFindsItsOneTitleFolder() {
        val title = "eden/nand/user/save/0000000000000000/$PROFILE/$TITLE"
        put(
            src,
            "$title/save.dat" to "new",
            "$title/.yuzu_save_size" to "size",
            "eden/nand/system/save/8000000000000010/su/avators/profiles.dat" to "p",
            "eden/config/qt-config.ini" to "c",
        )
        val found = assertNotNull(converter.detect(source("eden")))
        assertEquals(TITLE, found.gameKey)
        assertEquals(1, found.fileCount)
        converter.plan(source("eden"), target(exists = false)).applyForTest()
        assertEquals(mapOf("save.dat" to "new"), texts(dst, UNIT))

        // Picked at the all-zeros folder, below "save": the chain still shows.
        assertEquals(TITLE, converter.detect(source("eden/nand/user/save/0000000000000000"))?.gameKey)
    }

    @Test
    fun severalTitlesAreRefusedWithTheirIds() {
        put(
            src,
            "save/0000000000000000/$PROFILE/$TITLE/a" to "1",
            "save/0000000000000000/00000000000000000000000000000000/01007EF00011E000/b" to "2",
        )
        val found = assertNotNull(converter.detect(source("save")))
        assertNull(found.gameKey)
        val e = assertFailsWith<ConvertException> { converter.plan(source("save"), target()) }
        assertEquals(
            "This folder holds 2 Switch saves (01007EF00011E000, 0100F2C0115B6000): copy just the one game's folder.",
            e.message,
        )
    }

    @Test
    fun plainFolderIsCopiedWithTheGameUnknown() {
        put(src, "Zelda save/progress.bin" to "p", "Zelda save/ExtraData0" to extraData(0x0100F2C0115B6000))
        put(dst, "$UNIT/progress.bin" to "old")
        val found = assertNotNull(converter.detect(source("Zelda save")))
        assertNull(found.gameKey)
        assertEquals("Switch save folder, 1 file, 1 B", found.summary)

        val plan = converter.plan(source("Zelda save"), target())
        assertTrue(plan.warnings.isEmpty())
        plan.applyForTest()
        assertEquals(mapOf("progress.bin" to "p"), texts(dst, UNIT))
    }

    @Test
    fun titleFolderWithSlotFoldersBesideItsOtherFilesIsCopiedWhole() {
        // BotW keeps numbered slot folders beside option.sav: a title folder, not a Ryujinx save-data folder.
        put(src, *BOTW_SAVE.map { (path, text) -> "$BOTW/$path" to text }.toTypedArray())
        put(dst, "$BOTW_UNIT/0/game_data.sav" to "old", "$BOTW_UNIT/option.sav" to "old", "$BOTW_UNIT/.yuzu_save_size" to "size")
        val found = assertNotNull(converter.detect(source(BOTW)))
        assertEquals(BOTW, found.gameKey)
        assertEquals("Eden/yuzu save, 5 files, 20 B", found.summary)

        val plan = converter.plan(source(BOTW), target(BOTW_UNIT, key = BOTW))
        assertTrue(plan.warnings.isEmpty())
        assertTrue(plan.deletes.isEmpty())
        plan.applyForTest()
        assertEquals(BOTW_SAVE + (".yuzu_save_size" to "size"), texts(dst, BOTW_UNIT))

        // Its name gives the game, so another game's target warns.
        val other = converter.plan(source(BOTW), target(exists = false))
        assertEquals(listOf("This save is for $BOTW, but you picked $TITLE."), other.warnings)
        assertTrue(other.needsSecondConfirm)
    }

    @Test
    fun zippedTitleFolderWithSlotFoldersIsCopiedWholeToo() {
        val zips = tmp.newFolder("zips")
        val entries = BOTW_SAVE.map { (path, text) -> path to text.toByteArray() }
        // The folder zipped as it is, and its contents zipped under its name.
        ZipFixtures.zip(File(zips, "botw.zip"), *entries.map { (path, data) -> "$BOTW/$path" to data }.toTypedArray())
        ZipFixtures.zip(File(zips, "$BOTW.zip"), *entries.toTypedArray())
        val stager = Stager(tmp.newFolder("cache"))
        for (zip in listOf("botw.zip", "$BOTW.zip")) {
            stager.stage(LocalVfs(zips), p(zip), zip).use { staged ->
                val found = assertNotNull(converter.detect(staged.source), zip)
                assertEquals(BOTW, found.gameKey, zip)
                assertEquals("Eden/yuzu save, 5 files, 20 B", found.summary, zip)
                val plan = converter.plan(staged.source, target(BOTW_UNIT, exists = false, key = BOTW))
                assertEquals(BOTW_SAVE.keys.sorted().map { "$BOTW_UNIT/$it" }, plan.writes.map { it.dst.value }, zip)
            }
        }
    }

    @Test
    fun edenAccountFolderPickedWholeStillCopiesOnlyItsZeroFolder() {
        // Eden's account layout keeps the save in <title>/0, with nothing beside it.
        put(src, "$TITLE/0/save.dat" to "new", "$TITLE/0/sub/b.dat" to "b")
        val account = "user/save/account/8b1e6f2b8c1d1f4a82716f5e3e7d0c9a/$TITLE/0"
        put(dst, "$account/save.dat" to "old")
        // Its name gives the game, so another game's target warns.
        assertEquals(TITLE, converter.detect(source(TITLE))?.gameKey)
        val other = converter.plan(source(TITLE), target(account, key = BOTW))
        assertEquals(listOf("This save is for $TITLE, but you picked $BOTW."), other.warnings)
        assertTrue(other.needsSecondConfirm)
        converter.plan(source(TITLE), target(account)).applyForTest()
        assertEquals(mapOf("save.dat" to "new", "sub/b.dat" to "b"), texts(dst, account))
    }

    @Test
    fun titleFolderInsideAnotherFolderIsTheSaveNotNestedInIt() {
        // A transfer folder holding the title folder, without 0000000000000000/<profile> above it.
        put(src, "Switch saves/$TITLE/save.dat" to "new", "Switch saves/$TITLE/.yuzu_save_size" to "pc")
        put(dst, "$UNIT/save.dat" to "old", "$UNIT/.yuzu_save_size" to "size")
        val found = assertNotNull(converter.detect(source("Switch saves")))
        assertEquals(TITLE, found.gameKey)
        assertEquals("Eden/yuzu save, 1 file, 3 B", found.summary)

        // Its name gives the game, so another game's target warns.
        val other = converter.plan(source("Switch saves"), target(key = BOTW))
        assertEquals(listOf("This save is for $TITLE, but you picked $BOTW."), other.warnings)
        assertTrue(other.needsSecondConfirm)

        val plan = converter.plan(source("Switch saves"), target())
        assertEquals(listOf("$UNIT/save.dat"), plan.writes.map { it.dst.value })
        assertTrue(plan.deletes.isEmpty())
        plan.applyForTest()
        assertEquals(mapOf(".yuzu_save_size" to "size", "save.dat" to "new"), texts(dst, UNIT))
    }

    @Test
    fun profileFolderHoldingTwoTitleFoldersIsRefused() {
        // The empty title folder beside them holds no save, so it isn't counted.
        put(src, "$PROFILE/$TITLE/a" to "1", "$PROFILE/$BOTW/b" to "2", "$PROFILE/0100000000010000/" to "")
        assertNull(assertNotNull(converter.detect(source(PROFILE))).gameKey)
        val e = assertFailsWith<ConvertException> { converter.plan(source(PROFILE), target()) }
        assertEquals("This folder holds 2 Switch saves ($BOTW, $TITLE): copy just the one game's folder.", e.message)
    }

    @Test
    fun zipHoldingATitleFolderAndAReadmeCopiesOnlyTheTitleFolder() {
        val zips = tmp.newFolder("zips")
        ZipFixtures.zip(File(zips, "totk.zip"), "$TITLE/save.dat" to "new".toByteArray(), "readme.txt" to "hi".toByteArray())
        put(dst, "$UNIT/save.dat" to "old")
        Stager(tmp.newFolder("cache")).stage(LocalVfs(zips), p("totk.zip"), "totk.zip").use { staged ->
            assertEquals(TITLE, converter.detect(staged.source)?.gameKey)
            converter.plan(staged.source, target()).applyForTest()
        }
        assertEquals(mapOf("save.dat" to "new"), texts(dst, UNIT))
    }

    @Test
    fun folderHoldingOnlyIdFoldersWithNoGameSaveIsRefused() {
        // Eden's system saves, picked by mistake: copied as they are, they would end up inside the title folder.
        put(src, "save/8000000000000010/su/avators/profiles.dat" to "p")
        val e = assertFailsWith<ConvertException> { converter.plan(source("save"), target()) }
        assertEquals("This folder holds only folders named by IDs, not a game's save: copy just the one game's folder.", e.message)
    }

    @Test
    fun extractedZipShapedRoots() {
        // The inside of a Ryujinx save-data folder, zipped and unpacked into a folder named after the zip.
        put(
            src,
            "Zelda/0/main.sav" to "new",
            "Zelda/1/main.sav" to "w",
            "Zelda/ExtraData0" to extraData(0x0100F2C0115B6000),
            "Zelda/.lock" to "",
            "$TITLE.zip/save.dat" to "s",
            "0.zip/main.sav" to "m",
        )
        val ryujinx = assertNotNull(converter.detect(source("Zelda")))
        assertEquals(TITLE, ryujinx.gameKey)
        assertEquals("Ryujinx save, 1 file, 3 B", ryujinx.summary)
        converter.plan(source("Zelda"), target(exists = false)).applyForTest()
        assertEquals(mapOf("main.sav" to "new"), texts(dst, UNIT))

        // A folder that kept the zip's name still names the game.
        assertEquals(TITLE, converter.detect(source("$TITLE.zip"))?.gameKey)
        assertEquals("Ryujinx save, 1 file, 1 B", converter.detect(source("0.zip"))?.summary)
        // The picked folder as the file system's root: only the display name names it.
        val atRoot = Source(LocalVfs(File(tmp.root, "src/0.zip")), RelPath.ROOT, "0.zip")
        assertEquals("Ryujinx save, 1 file, 1 B", converter.detect(atRoot)?.summary)
    }

    @Test
    fun anotherTitleWarnsAndAsksForASecondConfirm() {
        put(src, "$TITLE/save.dat" to "s", "0100F2C0115B6001/save.dat" to "s", "0100F2C0115B6101/save.dat" to "s")
        put(dst, "$UNIT/save.dat" to "old")

        val plan = converter.plan(source(TITLE), target(key = "01007EF00011E000"))
        assertEquals(listOf("This save is for $TITLE, but you picked 01007EF00011E000."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)

        assertTrue(converter.plan(source(TITLE), target(key = TITLE.lowercase())).warnings.isEmpty())
        // An account-layout unit is keyed by its folder: the title ID with its low byte cleared.
        assertTrue(converter.plan(source("0100F2C0115B6001"), target(key = TITLE)).warnings.isEmpty())
        assertEquals(
            listOf("This save is for 0100F2C0115B6101, but you picked $TITLE."),
            converter.plan(source("0100F2C0115B6101"), target(key = TITLE)).warnings,
        )
    }

    @Test
    fun refusesSingleFilesEmptyFoldersAndFileTargets() {
        put(src, "main.sav" to "x", "empty/" to "", "$TITLE/save.dat" to "s")
        assertNull(converter.detect(source("main.sav")))
        val single = assertFailsWith<ConvertException> { converter.plan(source("main.sav"), target()) }
        assertTrue(single.message!!.startsWith("This doesn't look like a Switch save. Expected "), single.message)
        assertTrue(single.message!!.endsWith("found a single file (main.sav)."), single.message)

        assertNull(converter.detect(source("empty")))
        assertFailsWith<ConvertException> { converter.plan(source("empty"), target()) }
        assertNull(converter.detect(source("gone")))

        val file = Target(dst, "eden", UnitKind.FILE, p("x.sav"), exists = true, gameKey = TITLE)
        assertFailsWith<ConvertException> { converter.plan(source(TITLE), file) }
    }

    @Test
    fun aLinkInTheSourceIsNeitherDetectedNorPlanned() {
        put(src, "$TITLE/save.dat" to "s")
        Files.createSymbolicLink(File(tmp.root, "src/$TITLE/link").toPath(), tmp.newFolder("elsewhere").toPath())
        assertNull(converter.detect(source(TITLE)))
        assertFailsWith<ConvertException> { converter.plan(source(TITLE), target()) }
    }

    private companion object {
        const val TITLE = "0100F2C0115B6000"
        const val PROFILE = "2B6F1E8B1D8C4A1F9A0C7D3E5F607182"
        const val UNIT = "user/save/0000000000000000/$PROFILE/$TITLE"
        const val BOTW = "01007EF00011E000"
        const val BOTW_UNIT = "user/save/0000000000000000/$PROFILE/$BOTW"

        /** BotW's save as Eden keeps it in its title folder: numbered slot folders beside option.sav. */
        val BOTW_SAVE = mapOf(
            "0/game_data.sav" to "slot0",
            "0/caption.jpg" to "c0",
            "1/game_data.sav" to "slot1",
            "2/game_data.sav" to "slot2",
            "option.sav" to "opt",
        )
    }
}
