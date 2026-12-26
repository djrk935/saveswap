package dev.saveswap.core.pipeline

import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.FileWrite
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.fs.writeBytes
import dev.saveswap.core.model.UnitKind
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SavePipelineTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var saveSwap: File
    private lateinit var data: File
    private lateinit var cache: File
    private lateinit var vfs: LocalVfs
    private lateinit var src: LocalVfs
    private val clock = TestClock(Instant.parse("2026-12-25T20:14:03Z"))
    private lateinit var pipeline: SavePipeline

    private val unit = RelPath.of("user/save/0000000000000000/P/0100F2C0115B6000")
    private val key = "0100F2C0115B6000"

    @Before
    fun setUp() {
        saveSwap = tmp.newFolder("SaveSwap")
        data = tmp.newFolder("data")
        cache = tmp.newFolder("cache")
        vfs = LocalVfs(data)
        src = LocalVfs(tmp.newFolder("src"))
        pipeline = SavePipeline(saveSwap, cache, clock)
    }

    private fun p(s: String) = RelPath.of(s)
    private fun file(rel: String, bytes: ByteArray) = File(data, rel).apply { parentFile.mkdirs(); writeBytes(bytes) }
    private fun tick() {
        clock.now = clock.now.plusSeconds(1)
    }

    /** An Eden title folder: two save files, a stale folder, Eden's kept size file, an empty folder, and a file where the pick has a folder. */
    private fun edenUnit() {
        file("$unit/a.bin", ByteArray(3000) { 1 })
        file("$unit/old/stale.bin", byteArrayOf(2))
        file("$unit/.yuzu_save_size", byteArrayOf(3))
        File(data, "$unit/empty").mkdirs()
        file("$unit/sub", byteArrayOf(4))
        file("user/other/untouched.bin", byteArrayOf(5))
    }

    private fun pick(fill: Byte = 7) {
        src.mkdirs(p("pick/sub"))
        src.writeBytes(p("pick/a.bin"), ByteArray(5000) { fill })
        src.writeBytes(p("pick/c.bin"), ByteArray(4000) { (fill + 1).toByte() })
        src.writeBytes(p("pick/sub/b.bin"), ByteArray(10) { (fill + 2).toByte() })
    }

    private fun edenTarget(on: Vfs = vfs, exists: Boolean = true, path: RelPath = unit) = Target(on, "eden", UnitKind.FOLDER, path, exists, key)

    private fun folderPlan(target: Target): WritePlan {
        val source = Source(src, p("pick"), "pick")
        return Plans.folderPlan(source, Plans.sourceTree(source), target, keep = { it.name == ".yuzu_save_size" })
    }

    private fun actions() = pipeline.history.read().entries.map { it.action }

    @Test
    fun replaceBacksUpWritesVerifiesAndRecords() {
        edenUnit()
        pick()
        val result = pipeline.write(folderPlan(edenTarget()), "0.zip")

        assertEquals(Outcome.APPLIED, result.outcome, result.toString())
        assertEquals(
            setOf(".yuzu_save_size", "a.bin", "c.bin", "sub", "sub/b.bin"),
            tree(File(data, unit.value)).keys,
        )
        assertContentEquals(ByteArray(5000) { 7 }, File(data, "$unit/a.bin").readBytes())
        assertContentEquals(byteArrayOf(3), File(data, "$unit/.yuzu_save_size").readBytes())
        assertTrue(File(data, "user/other/untouched.bin").exists())

        val backup = result.backup!!
        assertEquals("${pipeline.backups.backupFolder(edenTarget())}/2026-12-25_21-14-03.zip", pipeline.backups.relative(backup))
        assertEquals(4, BackupStore.readManifest(backup).files.size)

        val entry = pipeline.history.read().entries.single()
        assertEquals(HistoryAction.REPLACE, entry.action)
        assertEquals(Outcome.APPLIED, entry.result)
        assertEquals("eden", entry.emulatorId)
        assertEquals(unit.value, entry.unitPath)
        assertEquals(BackupStore.unitId(unit, key), entry.unitId)
        assertEquals(UnitKind.FOLDER, entry.kind)
        assertEquals(key, entry.gameKey)
        assertEquals("0.zip", entry.sourceName)
        assertEquals(pipeline.backups.relative(backup), entry.backupPath)
        assertEquals("2026-12-25T21:14:03+01:00", entry.time)
    }

    @Test
    fun aWriteThatFailsMidwayIsRestoredExactly_wholeFolderUnit() {
        edenUnit()
        pick()
        val before = tree(data)
        val flaky = FlakyVfs(vfs, failWrite = { it == 2 })

        val result = pipeline.write(folderPlan(edenTarget(flaky)), "0.zip")

        assertEquals(Outcome.RESTORED, result.outcome, result.toString())
        assertTrue("injected write failure" in result.failure!!, result.failure)
        assertNull(result.restoreFailure)
        assertEquals(before, tree(data))
        assertEquals(Outcome.RESTORED, pipeline.history.read().entries.single().result)
        assertEquals(emptyList(), cache.list()!!.toList()) // unpacked backups are cleaned up
    }

    @Test
    fun aWriteThatFailsMidwayIsRestoredExactly_wholeFileUnit() {
        file("backup/Game.dsv", ByteArray(2000) { (it * 7).toByte() })
        val before = tree(data)
        val flaky = FlakyVfs(vfs, failWrite = { it == 1 })
        val target = Target(flaky, "drastic", UnitKind.FILE, p("backup/Game.dsv"), true, "Game")

        val result = pipeline.write(Plans.filePlan(target, Content.Bytes(ByteArray(3000) { 1 })), "Game.sav")

        assertEquals(Outcome.RESTORED, result.outcome, result.toString())
        assertEquals(before, tree(data))
    }

    @Test
    fun aWriteThatFailsMidwayIsRestoredExactly_touchedFiles() {
        val game = p("drive_c/users/steamuser/AppData/Roaming/Game")
        file("$game/save1.sl2", ByteArray(100) { 1 })
        file("$game/old/tmp.bin", byteArrayOf(2))
        File(data, "$game/old/empty").mkdirs()
        file("drive_c/users/steamuser/Documents/other.txt", byteArrayOf(3))
        val before = tree(data)
        val flaky = FlakyVfs(vfs, failWrite = { it == 2 })
        val target = Target(flaky, "gamehub-lite", UnitKind.FOLDER, p("drive_c"), true, "Elden Ring", backupScope = BackupScope.TOUCHED_FILES)
        val plan = WritePlan(
            target,
            deletes = listOf(game.child("old")),
            mkdirs = listOf(game.child("new"), p("$game/new/deeper")),
            writes = listOf(
                FileWrite(game.child("save1.sl2"), Content.Bytes(ByteArray(50) { 9 })),
                FileWrite(p("$game/new/deeper/save2.sl2"), Content.Bytes(ByteArray(50) { 8 })),
                FileWrite(p("$game/new/save3.sl2"), Content.Bytes(ByteArray(50) { 7 })),
            ),
            warnings = emptyList(),
            needsSecondConfirm = false,
        )

        val result = pipeline.write(plan, "Elden Ring")

        assertEquals(Outcome.RESTORED, result.outcome, result.toString())
        assertEquals(before, tree(data))
        assertEquals(emptyList(), result.leftovers)
    }

    @Test
    fun anAddThatFailsMidwayRemovesWhatItCreatedAndKeepsNewAncestors() {
        File(data, "user").mkdirs()
        pick()
        val newUnit = p("user/save/0000000000000000/P/T")
        val flaky = FlakyVfs(vfs, failWrite = { it == 2 })

        val result = pipeline.write(folderPlan(edenTarget(flaky, exists = false, path = newUnit)), "pick")

        assertEquals(Outcome.RESTORED, result.outcome, result.toString())
        assertFalse(File(data, newUnit.value).exists())
        // Safety rule 2: the ancestors the add created are outside the unit, so they stay, and are reported.
        assertEquals(setOf("user", "user/save", "user/save/0000000000000000", "user/save/0000000000000000/P"), tree(data).keys)
        assertEquals(3, result.leftovers.size, result.leftovers.toString())
        assertTrue(result.leftovers.all { "outside the save" in it }, result.leftovers.toString())
        assertEquals(listOf(HistoryAction.ADD), actions())
    }

    @Test
    fun anErrorMidWriteIsRestoredToo() {
        edenUnit()
        pick()
        val before = tree(data)
        // An Error, not an Exception (a Vfs still holding a TODO(), or memory running out), on the first write.
        val failing = object : Vfs by vfs {
            var writes = 0

            override fun openWrite(path: RelPath): OutputStream =
                if (writes++ == 0) throw NotImplementedError("injected") else vfs.openWrite(path)
        }

        val result = pipeline.write(folderPlan(edenTarget(failing)), "0.zip")

        assertEquals(Outcome.RESTORED, result.outcome, result.toString())
        assertEquals(before, tree(data))
        assertEquals(Outcome.RESTORED, pipeline.history.read().entries.single().result)
    }

    @Test
    fun aRestoreThatFailsTooIsReportedWithTheBackupPath() {
        edenUnit()
        pick()
        val flaky = FlakyVfs(vfs, failWrite = { it >= 2 })

        val result = pipeline.write(folderPlan(edenTarget(flaky)), "0.zip")

        assertEquals(Outcome.RESTORE_FAILED, result.outcome, result.toString())
        assertNotNull(result.failure)
        assertNotNull(result.restoreFailure)
        val backup = result.backup!!
        assertTrue(backup.isFile)
        assertEquals(4, BackupStore.readManifest(backup).files.size) // still whole, for recovery by hand
        val entry = pipeline.history.read().entries.single()
        assertEquals(Outcome.RESTORE_FAILED, entry.result)
        assertEquals(pipeline.backups.relative(backup), entry.backupPath)
    }

    @Test
    fun noVerifiedBackupMeansNoWrite() {
        edenUnit()
        pick()
        val before = tree(data)
        val flaky = FlakyVfs(vfs, failReads = true)

        val result = pipeline.write(folderPlan(edenTarget(flaky)), "0.zip")

        assertEquals(Outcome.NOT_CHANGED, result.outcome, result.toString())
        assertNull(result.backup)
        assertEquals(0, flaky.writes)
        assertEquals(before, tree(data))
        assertEquals(emptyList(), pipeline.history.read().entries)
        assertEquals(emptyList(), File(saveSwap, "Backups").walkTopDown().filter { it.isFile }.toList())

        // A plan that writes outside its unit never starts either.
        val outside = WritePlan(
            edenTarget(), emptyList(), emptyList(), listOf(FileWrite(p("user/other/untouched.bin"), Content.Bytes(byteArrayOf(0)))),
            emptyList(), false,
        )
        assertEquals(Outcome.NOT_CHANGED, pipeline.write(outside, "x").outcome)
        assertEquals(before, tree(data))
    }

    @Test
    fun contentHonoursOffsetsLengthsAndConcatAndAShortSourceIsRestored() {
        file("cards/Mcd001.mcd", ByteArray(10) { 5 })
        src.writeBytes(p("card.gme"), ByteArray(20) { it.toByte() })
        val target = Target(vfs, "duckstation", UnitKind.CARD, p("cards/Mcd001.mcd"), true, "Mcd001")
        val content = Content.Concat(
            listOf(
                Content.Bytes(byteArrayOf(-1)),
                Content.FromSource(src, p("card.gme"), offset = 4, length = 6),
                Content.FromSource(src, p("card.gme"), offset = 18),
            ),
        )
        assertEquals(Outcome.APPLIED, pipeline.write(Plans.filePlan(target, content), "card.gme").outcome)
        assertContentEquals(byteArrayOf(-1, 4, 5, 6, 7, 8, 9, 18, 19), File(data, "cards/Mcd001.mcd").readBytes())

        val before = tree(data)
        val shortReads = listOf(
            Content.FromSource(src, p("card.gme"), offset = 10, length = 11),
            Content.FromSource(src, p("card.gme"), offset = 25, length = 1),
            Content.FromSource(src, p("card.gme"), offset = 25), // past the end, "to the end": must not write an empty card
        )
        for (bad in shortReads) {
            tick()
            val result = pipeline.write(Plans.filePlan(target, bad), "card.gme")
            assertEquals(Outcome.RESTORED, result.outcome, result.toString())
            assertEquals(before, tree(data))
        }
    }

    @Test
    fun verifyCatchesAWriteThatReadsBackDifferentUpToTheHashCap() {
        file("backup/Game.dsv", ByteArray(100))
        val flipped = FlakyVfs(vfs, flipWrite = { it == 1 })
        val target = Target(flipped, "drastic", UnitKind.FILE, p("backup/Game.dsv"), true, "Game")
        val result = pipeline.write(Plans.filePlan(target, Content.Bytes(ByteArray(100) { 7 })), "Game.sav")
        assertEquals(Outcome.RESTORED, result.outcome, result.toString())
        assertTrue("reads back different" in result.failure!!, result.failure)
        assertContentEquals(ByteArray(100), File(data, "backup/Game.dsv").readBytes())

        // Above the cap only the size is checked, so the same flip goes unseen.
        val sizeOnly = SavePipeline(saveSwap, cache, clock, hashCap = 99)
        val flippedAgain = FlakyVfs(vfs, flipWrite = { it == 1 })
        val target2 = Target(flippedAgain, "drastic", UnitKind.FILE, p("backup/Game.dsv"), true, "Game")
        assertEquals(Outcome.APPLIED, sizeOnly.write(Plans.filePlan(target2, Content.Bytes(ByteArray(100) { 7 })), "Game.sav").outcome)
    }

    @Test
    fun undoPutsBackWhatAReplaceOverwroteAndUndoingAgainRedoes() {
        edenUnit()
        pick()
        val before = tree(data)
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget()), "0.zip").outcome)
        val after = tree(data)

        tick()
        val undo = pipeline.undo(edenTarget())
        assertEquals(Outcome.APPLIED, undo.outcome, undo.toString())
        assertEquals(before, tree(data))

        tick()
        assertEquals(Outcome.APPLIED, pipeline.undo(edenTarget()).outcome) // the state undo replaced was backed up first
        assertEquals(after, tree(data))
        assertEquals(listOf(HistoryAction.REPLACE, HistoryAction.UNDO, HistoryAction.UNDO), actions())
        assertEquals(3, pipeline.backups.list("eden").size)

        assertEquals(Outcome.NOT_CHANGED, pipeline.undo(edenTarget(path = p("user/save/0000000000000000/P/0100000000010000"))).outcome)
    }

    @Test
    fun applyRefusesAnythingOutsideTheUnitBeforeTouchingIt() {
        edenUnit()
        val before = tree(data)
        val inside = FileWrite(p("$unit/a.bin"), Content.Bytes(byteArrayOf(0)))
        val changes = listOf(
            Change(listOf(p("$unit/old"), p("user/other")), emptyList(), listOf(inside)),
            Change(emptyList(), emptyList(), listOf(inside, FileWrite(p("user/other/untouched.bin"), Content.Bytes(byteArrayOf(0))))),
            Change(emptyList(), listOf(p("user/elsewhere")), listOf(inside)),
        )
        for (change in changes) {
            assertTrue(runCatching { applyChange(vfs, unit, change, SavePipeline.DEFAULT_HASH_CAP) }.isFailure)
            assertEquals(before, tree(data))
        }
        // The unit itself and its missing ancestors are fine: undoing an add deletes the unit, adding creates them.
        applyChange(vfs, unit, Change(listOf(unit), listOf(p("user/save"), unit), listOf(inside)), SavePipeline.DEFAULT_HASH_CAP)
        assertEquals(mapOf("a.bin" to "00"), tree(File(data, unit.value)))
    }

    @Test
    fun undoingAnAddDeletesOnlyWhatItCreated() {
        File(data, "user/save/0000000000000000/P").mkdirs()
        pick()
        val newUnit = p("user/save/0000000000000000/P/T")
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget(exists = false, path = newUnit)), "pick").outcome)
        file("$newUnit/sub/emulator.bin", byteArrayOf(5)) // written later by the emulator, not by the add

        tick()
        val undo = pipeline.undo(edenTarget(path = newUnit))

        assertEquals(Outcome.APPLIED, undo.outcome, undo.toString())
        assertEquals(setOf("T", "T/sub", "T/sub/emulator.bin"), tree(File(data, "user/save/0000000000000000/P")).keys)
        assertEquals(2, undo.leftovers.size, undo.leftovers.toString()) // T and T/sub still hold a file the add didn't create
        assertEquals(listOf(HistoryAction.ADD, HistoryAction.UNDO), actions())

        // Undoing that undo puts the added files back, since they were backed up before being deleted.
        tick()
        assertEquals(Outcome.APPLIED, pipeline.undo(edenTarget(path = newUnit)).outcome)
        assertEquals(
            setOf("T", "T/a.bin", "T/c.bin", "T/sub", "T/sub/b.bin", "T/sub/emulator.bin"),
            tree(File(data, "user/save/0000000000000000/P")).keys,
        )
    }

    @Test
    fun undoingACleanAddRemovesTheUnitButNotTheAncestorsItCreated() {
        File(data, "user").mkdirs()
        pick()
        val newUnit = p("user/save/0000000000000000/P/T")
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget(exists = false, path = newUnit)), "pick").outcome)

        tick()
        val undo = pipeline.undo(edenTarget(path = newUnit))

        assertEquals(Outcome.APPLIED, undo.outcome, undo.toString())
        assertFalse(File(data, newUnit.value).exists())
        assertTrue(File(data, "user/save/0000000000000000/P").isDirectory)
        assertEquals(3, undo.leftovers.size, undo.leftovers.toString())

        tick()
        val again = pipeline.undo(edenTarget(path = newUnit)) // the newest backup now is the one taken before this undo
        assertEquals(Outcome.APPLIED, again.outcome, again.toString())
        assertEquals(setOf("a.bin", "c.bin", "sub", "sub/b.bin"), tree(File(data, newUnit.value)).keys)
    }

    @Test
    fun undoingAnAddAlsoFindsTheFoldersItsPlanCreatedImplicitly() {
        // Like SteamEmuImporter's add: the plan's folders start below missing ones, which Vfs.mkdirs creates as well.
        File(data, "drive_c/users/Public/Documents").mkdirs()
        val newUnit = p("drive_c/users/Public/Documents/Steam/CODEX/335300")
        val target = Target(vfs, "gamehub-lite", UnitKind.FOLDER, newUnit, false, "335300")
        val plan = WritePlan(
            target, emptyList(), listOf(newUnit.child("sub")),
            listOf(FileWrite(p("$newUnit/sub/a.sav"), Content.Bytes(byteArrayOf(1)))), emptyList(), false,
        )
        val before = tree(data)
        val added = pipeline.write(plan, "335300")
        assertEquals(Outcome.APPLIED, added.outcome, added.toString())
        val docs = "drive_c/users/Public/Documents"
        assertEquals(
            listOf("$docs/Steam", "$docs/Steam/CODEX", newUnit.value, "$newUnit/sub"),
            BackupStore.readManifest(added.backup!!).createdFolders,
        )

        tick()
        val undo = pipeline.undo(target)
        assertEquals(Outcome.APPLIED, undo.outcome, undo.toString())
        // The unit folder is gone, not left empty; the folders above it are outside the save, so they stay, reported.
        assertEquals(before + mapOf("$docs/Steam" to "dir", "$docs/Steam/CODEX" to "dir"), tree(data))
        assertEquals(2, undo.leftovers.size, undo.leftovers.toString())
    }

    @Test
    fun undoingAnAddedFileSaveDeletesOnlyThatFile() {
        val target = Target(vfs, "drastic", UnitKind.FILE, p("backup/Game.dsv"), exists = false, gameKey = "Game")
        assertEquals(Outcome.APPLIED, pipeline.write(Plans.filePlan(target, Content.Bytes(byteArrayOf(1, 2))), "Game.sav").outcome)
        assertContentEquals(byteArrayOf(1, 2), File(data, "backup/Game.dsv").readBytes())

        tick()
        val undo = pipeline.undo(target)
        assertEquals(Outcome.APPLIED, undo.outcome, undo.toString())
        assertEquals(mapOf("backup" to "dir"), tree(data)) // the new parent folder is outside the save
        assertEquals(1, undo.leftovers.size, undo.leftovers.toString())

        tick()
        assertEquals(Outcome.APPLIED, pipeline.undo(target).outcome) // the file was backed up before the undo deleted it
        assertContentEquals(byteArrayOf(1, 2), File(data, "backup/Game.dsv").readBytes())
    }

    @Test
    fun aFolderOfEmptyFoldersComesBackExactly() {
        File(data, "$unit/e1/e2").mkdirs()
        pick()
        val before = tree(data)

        val failed = pipeline.write(folderPlan(edenTarget(FlakyVfs(vfs, failWrite = { it == 2 }))), "0.zip")
        assertEquals(Outcome.RESTORED, failed.outcome, failed.toString())
        assertEquals(before, tree(data))
        assertEquals(emptyList(), BackupStore.readManifest(failed.backup!!).files)

        tick()
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget()), "0.zip").outcome)
        tick()
        val undo = pipeline.undo(edenTarget())
        assertEquals(Outcome.APPLIED, undo.outcome, undo.toString())
        assertEquals(before, tree(data))
    }

    @Test
    fun undoingATouchedFilesChangeTouchesNothingElse() {
        val game = p("drive_c/users/steamuser/AppData/Roaming/Game")
        file("$game/save1.sl2", ByteArray(100) { 1 })
        file("drive_c/users/steamuser/Documents/other.txt", byteArrayOf(3))
        val target = Target(vfs, "gamehub-lite", UnitKind.FOLDER, p("drive_c"), true, "Elden Ring", backupScope = BackupScope.TOUCHED_FILES)
        val plan = WritePlan(
            target, emptyList(), listOf(game.child("new")),
            listOf(
                FileWrite(game.child("save1.sl2"), Content.Bytes(ByteArray(50) { 9 })),
                FileWrite(p("$game/new/save2.sl2"), Content.Bytes(ByteArray(50) { 8 })),
            ),
            emptyList(), false,
        )
        val before = tree(data)
        assertEquals(Outcome.APPLIED, pipeline.write(plan, "Elden Ring").outcome)
        val after = tree(data)
        val later = "drive_c/users/steamuser/Documents/later.txt"
        file(later, byteArrayOf(4)) // the game wrote this after the restore: an undo must leave it alone

        tick()
        assertEquals(Outcome.APPLIED, pipeline.undo(target).outcome)
        assertEquals(before + (later to "04"), tree(data))
        tick()
        assertEquals(Outcome.APPLIED, pipeline.undo(target).outcome)
        assertEquals(after + (later to "04"), tree(data))
    }

    @Test
    fun aBackupWhoseFilesDontMatchItsListIsRefused() {
        edenUnit()
        pick()
        val backup = pipeline.write(folderPlan(edenTarget()), "0.zip").backup!!
        val after = tree(data)
        // A well-formed zip with the same manifest but other bytes in one file: only the manifest's SHA-256 can tell.
        val forged = File(backup.parentFile, "2030-01-01_00-00-00.zip")
        ZipFile(backup).use { zf ->
            ZipOutputStream(FileOutputStream(forged)).use { out ->
                for (e in zf.entries()) {
                    val bytes = zf.getInputStream(e).use { it.readBytes() }
                    out.putNextEntry(ZipEntry(e.name))
                    out.write(if (e.name == "unit/a.bin") ByteArray(bytes.size) else bytes)
                    out.closeEntry()
                }
            }
        }
        val result = pipeline.restore(vfs, forged)
        assertEquals(Outcome.NOT_CHANGED, result.outcome, result.toString())
        assertTrue("doesn't match" in result.failure!!, result.failure)
        assertEquals(after, tree(data))
    }

    @Test
    fun undoFindsTheRightProfileWhenOneGameKeyHasTwoUnits() {
        val p1 = p("user/save/0000000000000000/P1/$key")
        val p2 = p("user/save/0000000000000000/P2/$key")
        file("$p1/s.bin", byteArrayOf(1))
        file("$p2/s.bin", byteArrayOf(2))
        pick()
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget(path = p1)), "pick").outcome)
        tick()
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget(path = p2)), "pick").outcome)
        val p2After = tree(File(data, p2.value))

        tick()
        assertEquals(Outcome.APPLIED, pipeline.undo(edenTarget(path = p1)).outcome)
        assertEquals(mapOf("s.bin" to "01"), tree(File(data, p1.value)))
        assertEquals(p2After, tree(File(data, p2.value)))
    }

    @Test
    fun restoreAChosenBackupAndRefuseOnesThatDontFit() {
        edenUnit()
        pick()
        val original = tree(data)
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget()), "0.zip").outcome)
        tick()
        pick(fill = 40)
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget()), "1.zip").outcome)

        tick()
        val oldest = pipeline.backups.list("eden").last()
        val result = pipeline.restore(vfs, oldest.file)
        assertEquals(Outcome.APPLIED, result.outcome, result.toString())
        assertEquals(original, tree(data))
        val entry = pipeline.history.read().entries.last()
        assertEquals(HistoryAction.RESTORE, entry.action)
        assertEquals(oldest.path, entry.sourceName)

        // Unreadable zips and backups of another save are refused before anything changes.
        val junk = File(tmp.root, "junk.zip").apply { writeText("junk") }
        assertEquals(Outcome.NOT_CHANGED, pipeline.restore(vfs, junk).outcome)
        file("user/save/0000000000000000/P/0100000000010000/x.bin", byteArrayOf(1))
        val otherUnit = edenTarget(path = p("user/save/0000000000000000/P/0100000000010000"))
        val otherFolder = File(saveSwap, pipeline.backups.backupFolder(otherUnit)).apply { mkdirs() }
        oldest.file.copyTo(File(otherFolder, "2030-01-01_00-00-00.zip"))
        val wrong = pipeline.undo(otherUnit)
        assertEquals(Outcome.NOT_CHANGED, wrong.outcome)
        assertTrue("another save" in wrong.failure!!, wrong.failure)
        assertEquals(original, tree(data).filterKeys { !it.startsWith("user/save/0000000000000000/P/0100000000010000") })
    }

    @Test
    fun aBackupWhoseListPointsOutsideTheUnitIsRefused() {
        file("victim/keep.bin", byteArrayOf(1))
        File(data, "unit").mkdirs()
        val manifest = BackupManifest(
            BackupStore.FORMAT_VERSION, "eden", "unit", UnitKind.FOLDER, BackupScope.TOUCHED_FILES, true, null,
            "2026-12-25T21:14:03+01:00", null, emptyList(), emptyList(), listOf("victim/keep.bin"), listOf("victim"),
        )
        val zip = manifestOnlyBackup(manifest)
        val result = pipeline.restore(vfs, zip)
        assertEquals(Outcome.NOT_CHANGED, result.outcome, result.toString())
        assertTrue("damaged" in result.failure!!, result.failure)
        assertTrue(File(data, "victim/keep.bin").exists())
    }

    /** A zip holding only [manifest], placed in the Backups folder its manifest names, as a real backup would be. */
    private fun manifestOnlyBackup(manifest: BackupManifest): File {
        val folder = File(saveSwap, "Backups/${manifest.emulatorId}/${BackupStore.unitId(p(manifest.unitPath), manifest.gameKey)}").apply { mkdirs() }
        val zip = File(folder, "2026-12-25_21-14-03.zip")
        ZipOutputStream(FileOutputStream(zip)).use { out ->
            out.putNextEntry(ZipEntry(BackupStore.MANIFEST))
            out.write(PipelineJson.encodeToString(BackupManifest.serializer(), manifest).toByteArray())
            out.closeEntry()
        }
        return zip
    }

    @Test
    fun undoSkipsAWriteThatFailedAndWasRestored() {
        edenUnit()
        pick()
        val original = tree(data)
        val first = pipeline.write(folderPlan(edenTarget()), "0.zip")
        assertEquals(Outcome.APPLIED, first.outcome, first.toString())
        tick()
        pick(fill = 40)
        val failed = pipeline.write(folderPlan(edenTarget(FlakyVfs(vfs, failWrite = { it == 2 }))), "1.zip")
        assertEquals(Outcome.RESTORED, failed.outcome, failed.toString())

        // The failed write's backup equals the current save; undo goes back past it, to before the first replace.
        assertEquals(pipeline.backups.relative(first.backup!!), pipeline.undoCandidate(edenTarget())?.path)
        tick()
        val undo = pipeline.undo(edenTarget())
        assertEquals(Outcome.APPLIED, undo.outcome, undo.toString())
        assertEquals(original, tree(data))
    }

    @Test
    fun undoAfterARestoreThatFailedPutsBackTheSaveFromBeforeThatWrite() {
        edenUnit()
        pick()
        val original = tree(data)
        val broken = pipeline.write(folderPlan(edenTarget(FlakyVfs(vfs, failWrite = { it >= 2 }))), "0.zip")
        assertEquals(Outcome.RESTORE_FAILED, broken.outcome, broken.toString())

        tick()
        val undo = pipeline.undo(edenTarget())
        assertEquals(Outcome.APPLIED, undo.outcome, undo.toString())
        assertEquals(original, tree(data))
    }

    @Test
    fun undoNeedsTheLastChangesBackupAndUsesTheNewestOneWithoutHistory() {
        edenUnit()
        pick()
        val original = tree(data)
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget()), "0.zip").outcome)
        tick()
        pick(fill = 40)
        val second = pipeline.write(folderPlan(edenTarget()), "1.zip")
        val afterSecond = tree(data)
        assertEquals(Outcome.APPLIED, pipeline.deleteBackup(second.backup!!).outcome)

        // The last change can't be undone any more; an older backup is never put back in its place without asking.
        assertNull(pipeline.undoCandidate(edenTarget()))
        val refused = pipeline.undo(edenTarget())
        assertEquals(Outcome.NOT_CHANGED, refused.outcome, refused.toString())
        assertTrue("is gone" in refused.failure!!, refused.failure)
        assertEquals(afterSecond, tree(data))

        // With history.json gone, the newest backup of the unit is what undo uses.
        assertTrue(pipeline.history.file.delete())
        tick()
        assertEquals(Outcome.APPLIED, pipeline.undo(edenTarget()).outcome)
        assertEquals(original, tree(data))
    }

    @Test
    fun restoreUsesOnlyABackupInItsOwnUnitFolder() {
        edenUnit()
        pick()
        val backup = pipeline.write(folderPlan(edenTarget()), "0.zip").backup!!
        val after = tree(data)

        val outside = pipeline.restore(vfs, backup.copyTo(File(tmp.root, "copy.zip")))
        assertEquals(Outcome.NOT_CHANGED, outside.outcome, outside.toString())
        assertTrue("not a backup" in outside.failure!!, outside.failure)

        val other = edenTarget(path = p("user/save/0000000000000000/P/0100000000010000"))
        val moved = backup.copyTo(File(File(saveSwap, pipeline.backups.backupFolder(other)).apply { mkdirs() }, "2030-01-01_00-00-00.zip"))
        val wrongFolder = pipeline.restore(vfs, moved)
        assertEquals(Outcome.NOT_CHANGED, wrongFolder.outcome, wrongFolder.toString())
        assertTrue("another save" in wrongFolder.failure!!, wrongFolder.failure)

        // A whole-unit backup naming the emulator's whole folder would empty it: refused.
        val root = BackupManifest(
            BackupStore.FORMAT_VERSION, "eden", "", UnitKind.FOLDER, BackupScope.WHOLE_UNIT, true, null,
            "2026-12-25T21:14:03+01:00", null, emptyList(), emptyList(), emptyList(), emptyList(),
        )
        val wholeFolder = pipeline.restore(vfs, manifestOnlyBackup(root))
        assertEquals(Outcome.NOT_CHANGED, wholeFolder.outcome, wholeFolder.toString())
        assertTrue("whole folder" in wholeFolder.failure!!, wholeFolder.failure)
        assertEquals(after, tree(data))
    }

    @Test
    fun historyIsAppendOnlyAndSkipsCorruptLines() {
        val file = File(tmp.root, "elsewhere/history.json")
        val history = History(file)
        fun entry(id: String) = HistoryEntry(
            id, "2026-12-25T21:14:03+01:00", HistoryAction.REPLACE, "eden", "a/b", "T-12345678", UnitKind.FOLDER, "T",
            "0.zip", "Backups/eden/T-12345678/2026-12-25_21-14-03.zip", Outcome.APPLIED,
        )
        history.append(entry("1"))
        val first = file.readBytes()
        val line = String(first)
        assertTrue("\"action\":\"replace\"" in line && "\"result\":\"applied\"" in line, line)
        file.appendText("{\"torn\": ") // a write cut short, without its newline
        history.append(entry("2"))
        file.appendText("\n\n")
        history.append(entry("3"))
        file.appendText("x".repeat(70_000) + "\n")

        val read = history.read()
        assertEquals(listOf("1", "2", "3"), read.entries.map { it.id })
        assertEquals(entry("2"), read.entries[1])
        assertEquals(listOf(2, 7), read.unreadableLines)
        val all = file.readBytes()
        assertContentEquals(first, all.copyOf(first.size)) // never rewritten
        history.read()
        assertContentEquals(all, file.readBytes())
        assertEquals(emptyList(), History(File(tmp.root, "none.json")).read().entries)
    }

    @Test
    fun deleteBackupDeletesOnlyBackupsAndRecordsIt() {
        edenUnit()
        pick()
        val backup = pipeline.write(folderPlan(edenTarget()), "0.zip").backup!!
        val junk = File(backup.parentFile, "junk.zip").apply { writeText("junk") }
        assertEquals(2, pipeline.backups.list().size)

        val outside = File(tmp.root, "x.zip").apply { writeText("x") }
        assertEquals(Outcome.NOT_CHANGED, pipeline.deleteBackup(outside).outcome)
        assertTrue(outside.exists())
        assertEquals(Outcome.NOT_CHANGED, pipeline.deleteBackup(File(saveSwap, "history.json")).outcome)
        assertEquals(Outcome.NOT_CHANGED, pipeline.deleteBackup(File(backup.parentFile, "../../../history.json")).outcome)
        assertTrue(File(saveSwap, "history.json").exists())

        assertEquals(Outcome.APPLIED, pipeline.deleteBackup(junk).outcome)
        assertEquals(Outcome.APPLIED, pipeline.deleteBackup(backup).outcome)
        assertFalse(junk.exists())
        assertFalse(backup.exists())
        assertEquals(emptyList(), pipeline.backups.list())

        val entries = pipeline.history.read().entries
        assertEquals(listOf(HistoryAction.REPLACE, HistoryAction.DELETE_BACKUP, HistoryAction.DELETE_BACKUP), entries.map { it.action })
        assertNull(entries[1].unitPath)
        assertEquals(BackupStore.unitId(unit, key), entries[1].unitId)
        assertEquals(unit.value, entries[2].unitPath)
        assertEquals(entries[0].backupPath, entries[2].backupPath)
    }

    /** One melonDS save name in two data roots: an SD card ROM folder holding [1], an internal one holding [2]. */
    private fun twoRoots(): Pair<Target, Target> {
        val save = p("Pokemon Platinum.sav")
        fun at(folder: String, root: String, bytes: ByteArray): Target {
            val dir = tmp.newFolder(folder)
            File(dir, save.value).writeBytes(bytes)
            return Target(LocalVfs(dir), "melonds", UnitKind.FILE, save, true, "Pokemon Platinum", root = root)
        }
        return at("sd", "/storage/ABCD-1234/ROMs/nds", byteArrayOf(1)) to at("internal", "/storage/emulated/0/ROMs/nds", byteArrayOf(2))
    }

    private fun bytesOf(target: Target) = target.vfs.readBytes(target.path)

    @Test
    fun twoRootsHoldingTheSameUnitPathKeepTheirOwnBackupsAndUndo() {
        val (sd, internal) = twoRoots()
        assertNotEquals(pipeline.backups.backupFolder(sd), pipeline.backups.backupFolder(internal))

        val replaced = pipeline.write(Plans.filePlan(sd, Content.Bytes(byteArrayOf(10))), "Pokemon Platinum.sav")
        assertEquals(Outcome.APPLIED, replaced.outcome, replaced.toString())
        assertEquals(sd.root, pipeline.history.read().entries.single().root)
        // The internal save was never changed: Undo there offers nothing, least of all the SD card's backup.
        assertNull(pipeline.undoCandidate(internal))
        assertEquals(Outcome.NOT_CHANGED, pipeline.undo(internal).outcome)
        assertContentEquals(byteArrayOf(2), bytesOf(internal))

        tick()
        assertEquals(Outcome.APPLIED, pipeline.write(Plans.filePlan(internal, Content.Bytes(byteArrayOf(20))), "Pokemon Platinum.sav").outcome)
        tick()
        // Undo on the SD card puts back its own old save, not the internal one's, and leaves the internal save alone.
        assertEquals(pipeline.backups.relative(replaced.backup!!), pipeline.undoCandidate(sd)?.path)
        assertEquals(Outcome.APPLIED, pipeline.undo(sd).outcome)
        assertContentEquals(byteArrayOf(1), bytesOf(sd))
        assertContentEquals(byteArrayOf(20), bytesOf(internal))
    }

    @Test
    fun restoreRefusesABackupOfAnotherRootAndTakesOneThatNamesNone() {
        val (sd, internal) = twoRoots()
        val fromSd = pipeline.write(Plans.filePlan(sd, Content.Bytes(byteArrayOf(10))), "Pokemon Platinum.sav").backup!!

        tick()
        val refused = pipeline.restore(internal.vfs, fromSd, internal.root)
        assertEquals(Outcome.NOT_CHANGED, refused.outcome, refused.toString())
        assertTrue(sd.root!! in refused.failure!!, refused.failure)
        assertContentEquals(byteArrayOf(2), bytesOf(internal))
        assertEquals(1, pipeline.history.read().entries.size)
        val restored = pipeline.restore(sd.vfs, fromSd, sd.root)
        assertEquals(Outcome.APPLIED, restored.outcome, restored.toString())
        assertContentEquals(byteArrayOf(1), bytesOf(sd))

        // A backup made before roots were recorded names none: it goes back into the root it is restored into, which
        // the backup taken first and the history line then name.
        val old = Target(internal.vfs, internal.emulatorId, internal.kind, internal.path, true, internal.gameKey)
        tick()
        val oldBackup = pipeline.write(Plans.filePlan(old, Content.Bytes(byteArrayOf(30))), "Pokemon Platinum.sav").backup!!
        assertNull(BackupStore.readManifest(oldBackup).root)
        tick()
        val fromOld = pipeline.restore(internal.vfs, oldBackup, internal.root)
        assertEquals(Outcome.APPLIED, fromOld.outcome, fromOld.toString())
        assertContentEquals(byteArrayOf(2), bytesOf(internal))
        assertEquals(internal.root, BackupStore.readManifest(fromOld.backup!!).root)
        assertEquals(internal.root, pipeline.history.read().entries.last().root)

        // Deleting a backup records the root its manifest names.
        assertEquals(Outcome.APPLIED, pipeline.deleteBackup(fromSd).outcome)
        assertEquals(sd.root, pipeline.history.read().entries.last().root)
    }

    private val pendingFile get() = File(saveSwap, "pending.json")

    private fun pendingEntry() = PipelineJson.decodeFromString(HistoryEntry.serializer(), pendingFile.readText())

    private class ProcessDied : RuntimeException("the process died")

    /** Runs [plan] as a write the process dies in once it is writing, right after [harm] (a half-written save). */
    private fun dieWhileWriting(plan: WritePlan, harm: () -> Unit = {}) {
        assertFailsWith<ProcessDied> {
            pipeline.write(plan, "cut.zip") { stage, _ ->
                if (stage == RunStage.WRITING) {
                    harm()
                    throw ProcessDied()
                }
            }
        }
        assertTrue(pendingFile.isFile)
    }

    @Test
    fun pendingJsonHoldsTheRunWhileItWritesAndIsGoneOnceItEnds() {
        edenUnit()
        pick()
        var seen: HistoryEntry? = null
        val peek = RunListener { stage, _ -> if (stage == RunStage.WRITING) seen = pendingEntry() }

        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget()), "0.zip", peek).outcome)
        // The run's own history line, all but the result: until the run ends, it counts as cut short.
        assertEquals(pipeline.history.read().entries.single().copy(result = Outcome.RESTORE_FAILED), seen)
        assertFalse(pendingFile.exists())

        tick()
        pick(fill = 40)
        seen = null
        val failed = pipeline.write(folderPlan(edenTarget(FlakyVfs(vfs, failWrite = { it == 2 }))), "1.zip", peek)
        assertEquals(Outcome.RESTORED, failed.outcome, failed.toString())
        assertEquals(pipeline.history.read().entries.last().copy(result = Outcome.RESTORE_FAILED), seen)
        assertFalse(pendingFile.exists())
    }

    @Test
    fun aRunCutShortIsSettledOnceAndUndoGoesBackToJustBeforeIt() {
        edenUnit()
        pick()
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget()), "0.zip").outcome)
        val beforeCut = tree(data)
        tick()
        pick(fill = 40)
        dieWhileWriting(folderPlan(edenTarget())) { File(data, "$unit/a.bin").writeBytes(byteArrayOf(0)) }
        val cut = pendingEntry()
        assertEquals(listOf(HistoryAction.REPLACE), actions())

        assertEquals(cut, pipeline.settleInterrupted())
        assertEquals(listOf(Outcome.APPLIED, Outcome.RESTORE_FAILED), pipeline.history.read().entries.map { it.result })
        assertEquals(cut, pipeline.history.read().entries.last())
        assertFalse(pendingFile.exists())
        assertNull(pipeline.settleInterrupted())
        assertEquals(2, pipeline.history.read().entries.size)

        // Undo now puts back the save as it was just before the cut-short write, not one change further back.
        assertEquals(cut.backupPath, pipeline.undoCandidate(edenTarget())?.path)
        tick()
        assertEquals(Outcome.APPLIED, pipeline.undo(edenTarget()).outcome)
        assertEquals(beforeCut, tree(data))
    }

    @Test
    fun settlingARunWhoseLineIsRecordedAddsNoSecondLine() {
        edenUnit()
        pick()
        var record = ByteArray(0)
        val result = pipeline.write(folderPlan(edenTarget()), "0.zip") { stage, _ -> if (stage == RunStage.WRITING) record = pendingFile.readBytes() }
        assertEquals(Outcome.APPLIED, result.outcome, result.toString())
        pendingFile.writeBytes(record) // the process died after the history line, before pending.json went

        // The run finished, so nothing is reported as cut short.
        assertNull(pipeline.settleInterrupted())
        assertEquals(listOf(Outcome.APPLIED), pipeline.history.read().entries.map { it.result })
        assertFalse(pendingFile.exists())
    }

    @Test
    fun aRunSettlesALeftoverRecordBeforeItStarts() {
        edenUnit()
        pick()
        dieWhileWriting(folderPlan(edenTarget()))
        val cut = pendingEntry()

        tick()
        val next = pipeline.write(folderPlan(edenTarget()), "1.zip")
        assertEquals(Outcome.APPLIED, next.outcome, next.toString())
        val entries = pipeline.history.read().entries
        assertEquals(cut, entries.first())
        assertEquals(listOf(Outcome.RESTORE_FAILED, Outcome.APPLIED), entries.map { it.result })
        assertFalse(pendingFile.exists())
    }

    @Test
    fun anUnreadablePendingRecordIsLeftAndNothingIsWritten() {
        edenUnit()
        pick()
        val before = tree(data)
        pendingFile.writeText("{\"id\": ")
        assertNull(pipeline.settleInterrupted())

        val result = pipeline.write(folderPlan(edenTarget()), "0.zip")
        assertEquals(Outcome.NOT_CHANGED, result.outcome, result.toString())
        assertTrue("pending.json can't be read" in result.failure!!, result.failure)
        assertNull(result.backup)
        assertEquals(before, tree(data))
        assertEquals(emptyList(), pipeline.history.read().entries)
        assertEquals("{\"id\": ", pendingFile.readText())
    }

    @Test
    fun aRunThatCantRecordItselfBeforeWritingChangesNothingAndKeepsItsBackup() {
        edenUnit()
        pick()
        val before = tree(data)
        File(saveSwap, "pending.json.tmp").mkdirs() // the file pending.json is written through can't be created
        val heard = ArrayList<RunStage>()

        val result = pipeline.write(folderPlan(edenTarget()), "0.zip") { stage, _ -> heard += stage }

        assertEquals(Outcome.NOT_CHANGED, result.outcome, result.toString())
        assertTrue("before writing" in result.failure!!, result.failure)
        assertTrue(result.backup!!.isFile)
        assertEquals(before, tree(data))
        assertEquals(emptyList(), pipeline.history.read().entries)
        assertFalse(pendingFile.exists())
        assertEquals(listOf(RunStage.BACKING_UP), heard)
    }

    @Test
    fun theListenerHearsBackingUpThenWritingWithTheVerifiedBackup() {
        edenUnit()
        pick()
        val heard = ArrayList<Pair<RunStage, File?>>()
        val listener = RunListener { stage, backup -> heard += stage to backup }

        val replaced = pipeline.write(folderPlan(edenTarget()), "0.zip", listener)
        assertTrue(replaced.backup!!.isFile)
        assertEquals(listOf(RunStage.BACKING_UP to null, RunStage.WRITING to replaced.backup), heard)

        heard.clear()
        tick()
        val undone = pipeline.undo(edenTarget(), listener)
        assertEquals(listOf(RunStage.BACKING_UP to null, RunStage.WRITING to undone.backup), heard)

        heard.clear()
        tick()
        val restored = pipeline.restore(vfs, undone.backup!!, listener = listener)
        assertEquals(Outcome.APPLIED, restored.outcome, restored.toString())
        assertEquals(listOf(RunStage.BACKING_UP to null, RunStage.WRITING to restored.backup), heard)

        // No verified backup: the run stops before WRITING.
        heard.clear()
        tick()
        pick(fill = 40)
        val failed = pipeline.write(folderPlan(edenTarget(FlakyVfs(vfs, failReads = true))), "1.zip", listener)
        assertEquals(Outcome.NOT_CHANGED, failed.outcome, failed.toString())
        assertEquals(listOf<Pair<RunStage, File?>>(RunStage.BACKING_UP to null), heard)
    }

    @Test
    fun runsNeverOverlapEvenThroughTwoPipelines() {
        edenUnit()
        pick()
        file("backup/Game.dsv", byteArrayOf(1))
        val card = Target(vfs, "drastic", UnitKind.FILE, p("backup/Game.dsv"), true, "Game")
        val other = SavePipeline(saveSwap, cache, clock) // as when a relaunched app builds a new one while a run goes on
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val othersMoved = CountDownLatch(2)
        try {
            val first = thread {
                pipeline.write(folderPlan(edenTarget()), "0.zip") { stage, _ ->
                    if (stage == RunStage.WRITING) {
                        writing.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    }
                }
            }
            assertTrue(writing.await(10, TimeUnit.SECONDS))
            var settled: HistoryEntry? = null
            val others = listOf(
                thread {
                    settled = other.settleInterrupted()
                    othersMoved.countDown()
                },
                thread { other.write(Plans.filePlan(card, Content.Bytes(byteArrayOf(2))), "Game.sav") { _, _ -> othersMoved.countDown() } },
            )
            // While the first run writes, the second can't start, and a settle can't take its pending.json for a cut-short run.
            assertFalse(othersMoved.await(300, TimeUnit.MILLISECONDS))
            assertEquals(2L, othersMoved.count)
            release.countDown()
            (others + first).forEach { it.join(10_000) }
            assertNull(settled)
            assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), pipeline.history.read().entries.map { it.result })
            assertContentEquals(byteArrayOf(2), File(data, "backup/Game.dsv").readBytes())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aFolderPlanWhoseUnitChangedAfterPlanningIsRefusedBeforeAnyBackup() {
        edenUnit()
        pick()
        val plan = folderPlan(edenTarget())
        assertEquals(
            setOf("$unit/.yuzu_save_size", "$unit/a.bin", "$unit/empty/", "$unit/old/", "$unit/old/stale.bin", "$unit/sub"),
            plan.unitEntries,
        )
        file("$unit/slot2.bin", byteArrayOf(6)) // the emulator saved to a new slot after the preview was made
        val before = tree(data)
        val heard = ArrayList<RunStage>()

        val result = pipeline.write(plan, "0.zip") { stage, _ -> heard += stage }

        assertEquals(Outcome.NOT_CHANGED, result.outcome, result.toString())
        assertTrue("changed after the preview" in result.failure!!, result.failure)
        assertNull(result.backup)
        assertEquals(emptyList(), heard)
        assertEquals(before, tree(data))
        assertEquals(emptyList(), File(saveSwap, "Backups").walkTopDown().filter { it.isFile }.toList())
        assertEquals(emptyList(), pipeline.history.read().entries)

        // A new plan sees the new file, and the replace takes it out.
        assertEquals(Outcome.APPLIED, pipeline.write(folderPlan(edenTarget()), "0.zip").outcome)
        assertFalse(File(data, "$unit/slot2.bin").exists())
        // A save that can't be walked any more can't be compared either.
        val gone = folderPlan(edenTarget())
        File(data, "$unit").deleteRecursively()
        val refused = pipeline.write(gone, "0.zip")
        assertEquals(Outcome.NOT_CHANGED, refused.outcome)
        assertTrue(refused.failure!!.startsWith("Can't read the current save"), refused.failure)
        // A file unit is rewritten whole, so its plan has nothing to compare.
        file("backup/Game.dsv", byteArrayOf(1))
        val card = Target(vfs, "drastic", UnitKind.FILE, p("backup/Game.dsv"), true, "Game")
        assertNull(Plans.filePlan(card, Content.Bytes(byteArrayOf(2))).unitEntries)
    }
}
