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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class N3dsConvertersTest {
    @get:Rule val tmp = TemporaryFolder()

    private val save = N3dsSaveConverter()
    private val extdata = N3dsExtdataConverter()
    private val src by lazy { LocalVfs(tmp.newFolder("src")) }
    private val dst by lazy { LocalVfs(tmp.newFolder("dst")) }

    private fun p(s: String) = RelPath.of(s)

    /** Writes each path with its text, creating folders; a path ending in "/" is an empty folder. */
    private fun put(vfs: LocalVfs, vararg files: Pair<String, String>) {
        for ((path, text) in files) {
            if (path.endsWith("/")) {
                vfs.mkdirs(p(path.dropLast(1)))
                continue
            }
            p(path).parent?.takeIf { !it.isRoot }?.let { vfs.mkdirs(it) }
            vfs.writeBytes(p(path), text.toByteArray())
        }
    }

    /** Every file under [dir], by its path relative to [dir], with its text. */
    private fun texts(vfs: Vfs, dir: String): Map<String, String> =
        vfs.walkFiles(p(dir)).associate { it.path.relativeTo(p(dir)).value to String(vfs.readBytes(it.path)) }.toSortedMap()

    private fun source(root: String) = Source(src, p(root), p(root).name)

    private fun target(path: String = DATA, exists: Boolean = true, key: String? = KEY) =
        Target(dst, "azahar", UnitKind.FOLDER, p(path), exists, key)

    @Test
    fun titleTreeReplacesTheSaveAndItsMetadataAndKeepsTheRest() {
        put(
            src,
            "Azahar/$DATA/00000001/main" to "new",
            "Azahar/$DATA/00000001.metadata" to "meta-pc",
            "Azahar/$DATA/junk.txt" to "j",
            "Azahar/$EXT/user/x" to "e",
        )
        put(
            dst,
            "$DATA/00000001/main" to "old",
            "$DATA/00000001/gone" to "g",
            "$DATA/00000001.metadata" to "meta-thor",
            "$DATA/other.bin" to "o",
        )
        val found = assertNotNull(save.detect(source("Azahar")))
        assertEquals(ConverterIds.N3DS_SAVE, found.converterId)
        assertEquals(KEY, found.gameKey)
        assertEquals(2, found.fileCount)
        assertEquals(10L, found.totalBytes)
        assertEquals("3DS save, 2 files, 10 B", found.summary)

        val plan = save.plan(source("Azahar"), target())
        assertEquals(listOf("$DATA/00000001.metadata", "$DATA/00000001/main"), plan.writes.map { it.dst.value })
        assertEquals(listOf("$DATA/00000001/gone"), plan.deletes.map { it.value })
        assertTrue(plan.warnings.isEmpty())
        assertFalse(plan.needsSecondConfirm)
        plan.applyForTest()
        assertEquals(
            mapOf("00000001.metadata" to "meta-pc", "00000001/main" to "new", "other.bin" to "o"),
            texts(dst, DATA),
        )
    }

    @Test
    fun lowIdFolderOrTitleFolderNamesTheGameAndAddCreatesTheChain() {
        put(
            src,
            "00055d00/data/00000001/main" to "new",
            "00055d00/data/00000001.metadata" to "m",
            "title/00040000/00055d00/data/00000001/main" to "new",
            "title/00040000/00055d00/data/00000001.metadata" to "m",
        )
        assertEquals(KEY, save.detect(source("00055d00"))?.gameKey)
        assertEquals(KEY, save.detect(source("title"))?.gameKey)

        put(dst, "$SD/title/" to "")
        val plan = save.plan(source("00055d00"), target(exists = false))
        assertEquals(
            listOf("$SD/title/00040000", "$SD/title/00040000/00055d00", DATA, "$DATA/00000001"),
            plan.mkdirs.map { it.value },
        )
        plan.applyForTest()
        assertEquals(mapOf("00000001.metadata" to "m", "00000001/main" to "new"), texts(dst, DATA))
    }

    @Test
    fun dataFolderWithoutMetadataKeepsTheTargets() {
        put(src, "data/00000001/main" to "new")
        put(dst, "$DATA/00000001/main" to "old", "$DATA/00000001.metadata" to "meta-thor")
        val found = assertNotNull(save.detect(source("data")))
        assertNull(found.gameKey)
        assertEquals("3DS save, 1 file, 3 B", found.summary)

        val plan = save.plan(source("data"), target())
        assertEquals(listOf("$DATA/00000001/main"), plan.writes.map { it.dst.value })
        assertTrue(plan.deletes.isEmpty())
        plan.applyForTest()
        assertEquals(mapOf("00000001.metadata" to "meta-thor", "00000001/main" to "new"), texts(dst, DATA))
    }

    @Test
    fun saveFolderOrBareFilesReplaceOnly00000001() {
        put(src, "00000001/main" to "new", "00000001/sub/a" to "a", "Pokemon X/main" to "new", "Pokemon X/sub/a" to "a")
        put(
            dst,
            "$DATA/00000001/main" to "old",
            "$DATA/00000001/stale" to "s",
            "$DATA/00000001.metadata" to "meta-thor",
            "$DATA/other.bin" to "o",
        )
        for (root in listOf("00000001", "Pokemon X")) {
            val found = assertNotNull(save.detect(source(root)), root)
            assertNull(found.gameKey)
            assertEquals("3DS save, 2 files, 4 B", found.summary)
            val plan = save.plan(source(root), target())
            assertEquals(listOf("$DATA/00000001/main", "$DATA/00000001/sub/a"), plan.writes.map { it.dst.value })
            assertEquals(listOf("$DATA/00000001/stale"), plan.deletes.map { it.value })
            assertEquals(DATA, plan.target.path.value)
            // The whole unit as it was planned, which the write walks again before it changes anything.
            assertEquals(
                setOf("$DATA/00000001/", "$DATA/00000001/main", "$DATA/00000001/stale", "$DATA/00000001.metadata", "$DATA/other.bin"),
                plan.unitEntries,
            )
        }
        save.plan(source("00000001"), target()).applyForTest()
        assertEquals(
            mapOf("00000001.metadata" to "meta-thor", "00000001/main" to "new", "00000001/sub/a" to "a", "other.bin" to "o"),
            texts(dst, DATA),
        )
    }

    @Test
    fun bareFilesFillAMissing00000001Folder() {
        put(src, "00000001/main" to "new")
        put(dst, "$DATA/00000001.metadata" to "meta-thor")
        val plan = save.plan(source("00000001"), target())
        assertEquals(listOf("$DATA/00000001"), plan.mkdirs.map { it.value })
        plan.applyForTest()
        assertEquals(mapOf("00000001.metadata" to "meta-thor", "00000001/main" to "new"), texts(dst, DATA))
    }

    @Test
    fun refusesWhenNeitherSideHasTheMetadata() {
        put(src, "00000001/main" to "new", "data/00000001/main" to "new")
        put(dst, "$DATA/00000001/main" to "old")
        val other = "$SD/title/00040000/00033500/data"
        for (root in listOf("00000001", "data")) {
            for (t in listOf(target(), target(other, exists = false, key = "0004000000033500"))) {
                val e = assertFailsWith<ConvertException>(root) { save.plan(source(root), t) }
                assertEquals("This save has no 00000001.metadata. Start the game once on the Thor and save, then replace.", e.message)
            }
        }
    }

    @Test
    fun refusesATitleOutside00040000() {
        put(src, "title/00040002/00055d00/data/00000001/main" to "x", "title/00040002/00055d00/data/00000001.metadata" to "m")
        val found = assertNotNull(save.detect(source("title")))
        assertEquals("0004000200055D00", found.gameKey)
        val e = assertFailsWith<ConvertException> { save.plan(source("title"), target()) }
        assertEquals(
            "This is data for 3DS title 0004000200055D00, not a game save: Azahar keeps game saves only under " +
                "title/00040000. Copy the game's own save folder.",
            e.message,
        )
    }

    @Test
    fun refusesSeveralSaves() {
        put(src, "title/00040000/00055d00/data/00000001/a" to "1", "title/00040000/00033500/data/00000001/b" to "2")
        val found = assertNotNull(save.detect(source("title")))
        assertNull(found.gameKey)
        val e = assertFailsWith<ConvertException> { save.plan(source("title"), target()) }
        assertEquals(
            "This folder holds 2 3DS saves (0004000000033500, 0004000000055D00): copy just the one game's folder.",
            e.message,
        )
    }

    @Test
    fun metadataWithoutItsSaveFolderIsNeverCopiedInAsASave() {
        put(
            src,
            "data/00000001.metadata" to "m",
            "Pokemon/00000001.metadata" to "m",
            "title/00040000/00055d00/data/00000001.metadata" to "m",
            "two/00055d00/data/00000001/main" to "x",
            "two/00055d00/data/00000001.metadata" to "m",
            "two/00033500/data/00000001.metadata" to "m",
        )
        put(dst, "$DATA/00000001/main" to "old", "$DATA/00000001.metadata" to "meta-thor")
        for (root in listOf("data", "Pokemon", "title")) {
            val found = assertNotNull(save.detect(source(root)), root)
            assertEquals(if (root == "title") KEY else null, found.gameKey, root)
            val e = assertFailsWith<ConvertException>(root) { save.plan(source(root), target()) }
            assertEquals("This save's 00000001 folder holds no files: play and save on the PC first.", e.message)
        }
        // A data folder counts once, whether it shows by its 00000001 folder, its metadata, or both.
        val e = assertFailsWith<ConvertException> { save.plan(source("two"), target()) }
        assertEquals(
            "This folder holds 2 3DS saves (0004000000033500, 0004000000055D00): copy just the one game's folder.",
            e.message,
        )
        assertEquals(mapOf("00000001.metadata" to "meta-thor", "00000001/main" to "old"), texts(dst, DATA))
    }

    @Test
    fun extraDataPickedForASaveIsRefused() {
        put(src, "0000055d/user/save" to "u", "0000055d/boss/" to "", "0000055d/metadata" to "md")
        put(dst, "$DATA/00000001/main" to "old", "$DATA/00000001.metadata" to "meta-thor")
        assertNotNull(save.detect(source("0000055d")))
        val e = assertFailsWith<ConvertException> { save.plan(source("0000055d"), target()) }
        assertEquals(
            "This is 3DS extra data (a user folder and a metadata file), not a game save. Copy the game's data folder " +
                "(holding 00000001 and 00000001.metadata) instead.",
            e.message,
        )
        assertEquals(mapOf("00000001.metadata" to "meta-thor", "00000001/main" to "old"), texts(dst, DATA))
    }

    @Test
    fun namesThatCantBePathsAreRefusedNotCrashed() {
        put(src, "data/00000001/main" to "x", "data/00000001.metadata" to "m", "0000055d/user/save" to "u", "0000055d/metadata" to "m")
        File(tmp.root, "src/data/00000001/back\\slash").writeText("x")
        File(tmp.root, "src/0000055d/user/back\\slash").writeText("x")
        put(dst, "$DATA/00000001.metadata" to "mm")
        assertNull(save.detect(source("data")))
        assertFailsWith<ConvertException> { save.plan(source("data"), target()) }
        assertNull(extdata.detect(source("0000055d")))
        assertFailsWith<ConvertException> { extdata.plan(source("0000055d"), extTarget()) }
    }

    @Test
    fun extractedZipShapedRoots() {
        // The inside of a data folder, zipped and unpacked into a folder named after the zip.
        put(src, "Pokemon/00000001/main" to "new", "Pokemon/00000001.metadata" to "m", "00055d00.zip/data/00000001/main" to "x")
        put(dst, "$DATA/00000001/main" to "old", "$DATA/00000001.metadata" to "old-meta")
        val found = assertNotNull(save.detect(source("Pokemon")))
        assertNull(found.gameKey)
        assertEquals(2, found.fileCount)
        save.plan(source("Pokemon"), target()).applyForTest()
        assertEquals(mapOf("00000001.metadata" to "m", "00000001/main" to "new"), texts(dst, DATA))

        assertEquals(KEY, save.detect(source("00055d00.zip"))?.gameKey)
    }

    @Test
    fun anotherGamesSaveWarnsAndAsksForASecondConfirm() {
        put(src, "00055d00/data/00000001/main" to "x", "00055d00/data/00000001.metadata" to "m")
        put(dst, "$DATA/00000001/main" to "old", "$DATA/00000001.metadata" to "mm")
        val plan = save.plan(source("00055d00"), target(key = "0004000000033500"))
        assertEquals(listOf("This save is for $KEY, but you picked 0004000000033500."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
        assertTrue(save.plan(source("00055d00"), target(key = KEY.lowercase())).warnings.isEmpty())
    }

    @Test
    fun refusesEmptySavesSingleFilesAndFileTargets() {
        put(src, "data/00000001/" to "", "data/00000001.metadata" to "m", "main.sav" to "x", "empty/" to "")
        put(dst, "$DATA/00000001.metadata" to "mm")
        assertNotNull(save.detect(source("data")))
        val empty = assertFailsWith<ConvertException> { save.plan(source("data"), target()) }
        assertEquals("This save's 00000001 folder holds no files: play and save on the PC first.", empty.message)

        assertNull(save.detect(source("main.sav")))
        val single = assertFailsWith<ConvertException> { save.plan(source("main.sav"), target()) }
        assertTrue(single.message!!.startsWith("This doesn't look like a 3DS save. Expected "), single.message)
        assertTrue(single.message!!.endsWith("found a single file (main.sav)."), single.message)
        assertNull(save.detect(source("empty")))
        assertFailsWith<ConvertException> { save.plan(source("empty"), target()) }

        val file = Target(dst, "azahar", UnitKind.FILE, p("x.sav"), exists = true, gameKey = KEY)
        put(src, "00000001/main" to "x")
        assertFailsWith<ConvertException> { save.plan(source("00000001"), file) }
    }

    @Test
    fun extdataIdFolderReplacesTheWholeFolder() {
        put(src, "0000055d/user/save" to "new", "0000055d/boss/b" to "b", "0000055d/metadata" to "md")
        put(dst, "$EXT/user/save" to "old", "$EXT/user/stale" to "s", "$EXT/icon" to "i", "$EXT/metadata" to "old-md")
        val found = assertNotNull(extdata.detect(source("0000055d")))
        assertEquals(ConverterIds.N3DS_EXTDATA, found.converterId)
        assertEquals(EXT_KEY, found.gameKey)
        assertEquals("3DS extra data, 3 files, 6 B", found.summary)

        val plan = extdata.plan(source("0000055d"), extTarget())
        assertEquals(listOf("$EXT/icon", "$EXT/user/stale"), plan.deletes.map { it.value }.sorted())
        assertTrue(plan.warnings.isEmpty())
        plan.applyForTest()
        assertEquals(mapOf("boss/b" to "b", "metadata" to "md", "user/save" to "new"), texts(dst, EXT))
    }

    @Test
    fun extdataTreeFindsItsOneFolderAndAddCreatesTheChain() {
        put(src, "Azahar/$EXT/user/save" to "new", "Azahar/$EXT/metadata" to "md", "Azahar/$DATA/00000001/main" to "s")
        val found = assertNotNull(extdata.detect(source("Azahar")))
        assertEquals(EXT_KEY, found.gameKey)
        assertEquals(2, found.fileCount)
        assertEquals(EXT_KEY, extdata.detect(source("Azahar/$SD/extdata/00000000"))?.gameKey)

        put(dst, "$SD/" to "")
        val plan = extdata.plan(source("Azahar"), extTarget(exists = false))
        assertEquals(
            listOf("$SD/extdata", "$SD/extdata/00000000", EXT, "$EXT/user"),
            plan.mkdirs.map { it.value },
        )
        plan.applyForTest()
        assertEquals(mapOf("metadata" to "md", "user/save" to "new"), texts(dst, EXT))
    }

    @Test
    fun extdataMustBeAWholeExtraDataFolder() {
        put(
            src,
            "user/save" to "u", // the user folder alone
            "0000055d/user/save" to "u", // no metadata
            "0000055e/metadata" to "m", // no user folder
            "Checkpoint/save" to "c", // the archive's files, as a 3DS backup tool keeps them
            "ext/00000000/0000055d/user/save" to "u",
        )
        put(dst, "$EXT/user/save" to "old", "$EXT/metadata" to "md")
        for (root in listOf("user", "0000055d", "0000055e", "Checkpoint", "ext")) {
            assertNotNull(extdata.detect(source(root)), root)
            val e = assertFailsWith<ConvertException>(root) { extdata.plan(source(root), extTarget()) }
            assertEquals(
                "This isn't a whole 3DS extra data folder: one holds a user folder and a metadata file, and this one " +
                    "doesn't. Copy the game's extra data folder itself (named by 8 hex digits).",
                e.message,
            )
        }
        assertEquals(mapOf("metadata" to "md", "user/save" to "old"), texts(dst, EXT))
    }

    @Test
    fun extdataPlainFolderSeveralFoldersAndMismatch() {
        put(
            src,
            "Extra/user/save" to "x",
            "Extra/metadata" to "m",
            "ext/00000000/0000055d/a" to "1",
            "ext/00000000/00000a20/b" to "2",
            "0000055d/user/save" to "y",
            "0000055d/metadata" to "m",
            "0000055D.zip/user/save" to "z",
        )
        put(dst, "$EXT/user/save" to "old")
        val plain = assertNotNull(extdata.detect(source("Extra")))
        assertNull(plain.gameKey)
        assertEquals(EXT_KEY, extdata.detect(source("0000055D.zip"))?.gameKey)
        assertTrue(extdata.plan(source("Extra"), extTarget()).warnings.isEmpty())

        val e = assertFailsWith<ConvertException> { extdata.plan(source("ext"), extTarget()) }
        assertEquals(
            "This folder holds 2 3DS extra data folders (000000000000055D, 0000000000000A20): copy just the one game's folder.",
            e.message,
        )

        val plan = extdata.plan(source("0000055d"), extTarget(key = "0000000000000A20"))
        assertEquals(listOf("This save is for $EXT_KEY, but you picked 0000000000000A20."), plan.warnings)
        assertTrue(plan.needsSecondConfirm)
    }

    @Test
    fun extdataRefusesSingleFilesEmptyFoldersAndFileTargets() {
        put(src, "icon" to "i", "empty/" to "", "0000055d/user/save" to "x")
        assertNull(extdata.detect(source("icon")))
        assertFailsWith<ConvertException> { extdata.plan(source("icon"), extTarget()) }
        assertNull(extdata.detect(source("empty")))
        val file = Target(dst, "azahar", UnitKind.FILE, p("x.bin"), exists = true, gameKey = EXT_KEY)
        assertFailsWith<ConvertException> { extdata.plan(source("0000055d"), file) }
    }

    private fun extTarget(exists: Boolean = true, key: String? = EXT_KEY) =
        Target(dst, "azahar", UnitKind.FOLDER, p(EXT), exists, key)

    private companion object {
        const val SD = "sdmc/Nintendo 3DS/00000000000000000000000000000000/00000000000000000000000000000000"
        const val DATA = "$SD/title/00040000/00055d00/data"
        const val KEY = "0004000000055D00"
        const val EXT = "$SD/extdata/00000000/0000055D"
        const val EXT_KEY = "000000000000055D"
    }
}
