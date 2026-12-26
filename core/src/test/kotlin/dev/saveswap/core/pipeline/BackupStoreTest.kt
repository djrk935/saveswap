package dev.saveswap.core.pipeline

import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.FileWrite
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.writeBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.util.Hashes
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var saveSwap: File
    private lateinit var data: File
    private lateinit var vfs: LocalVfs
    private val clock = TestClock(Instant.parse("2026-12-25T20:14:03Z")) // 21:14:03 in Paris
    private lateinit var store: BackupStore

    @Before
    fun setUp() {
        saveSwap = tmp.newFolder("SaveSwap")
        data = tmp.newFolder("data")
        vfs = LocalVfs(data)
        store = BackupStore(saveSwap, clock)
    }

    private fun p(s: String) = RelPath.of(s)
    private fun file(rel: String, bytes: ByteArray) = File(data, rel).apply { parentFile.mkdirs(); writeBytes(bytes) }
    private fun sha256(bytes: ByteArray) = Hashes.sha256(bytes.inputStream())
    private fun overwrite(path: RelPath) = Change(emptyList(), emptyList(), listOf(FileWrite(path, Content.Bytes(byteArrayOf(9)))))

    /** Entry name -> bytes (null for a folder). */
    private fun entries(zip: File): Map<String, ByteArray?> = ZipFile(zip).use { zf ->
        zf.entries().toList().associate { it.name to if (it.isDirectory) null else zf.getInputStream(it).use { s -> s.readBytes() } }
    }

    @Test
    fun wholeFolderUnitBacksUpEverythingWithItsHashes() {
        val unit = p("user/save/0000000000000000/P/0100F2C0115B6000")
        file("$unit/a.bin", byteArrayOf(1, 2, 3))
        file("$unit/sub/b.bin", byteArrayOf(4))
        File(data, "$unit/empty").mkdirs()
        val target = Target(vfs, "eden", UnitKind.FOLDER, unit, exists = true, gameKey = "0100F2C0115B6000")

        val backup = store.backUp(target, overwrite(unit.child("a.bin")), "0.zip")

        val unitId = BackupStore.unitId(unit, "0100F2C0115B6000")
        assertTrue(Regex("0100F2C0115B6000-[0-9a-f]{8}").matches(unitId), unitId)
        assertEquals("Backups/eden/$unitId", store.backupFolder(target))
        assertEquals("Backups/eden/$unitId/2026-12-25_21-14-03.zip", backup.path)
        assertEquals(File(saveSwap, backup.path).absoluteFile, backup.file.absoluteFile)
        val zip = entries(backup.file)
        assertEquals(setOf("unit/", "unit/a.bin", "unit/empty/", "unit/sub/", "unit/sub/b.bin", BackupStore.MANIFEST), zip.keys)
        assertContentEquals(byteArrayOf(1, 2, 3), zip["unit/a.bin"])

        val m = BackupStore.readManifest(backup.file)
        assertEquals(backup.manifest, m)
        assertEquals(
            listOf(BackupFile("$unit/a.bin", 3, sha256(byteArrayOf(1, 2, 3))), BackupFile("$unit/sub/b.bin", 1, sha256(byteArrayOf(4)))),
            m.files,
        )
        assertEquals(setOf("$unit/empty", "$unit/sub"), m.folders.toSet())
        assertEquals(BackupStore.FORMAT_VERSION, m.formatVersion)
        assertEquals("eden", m.emulatorId)
        assertEquals(unit.value, m.unitPath)
        assertEquals(UnitKind.FOLDER, m.kind)
        assertEquals(BackupScope.WHOLE_UNIT, m.scope)
        assertTrue(m.existed)
        assertEquals("0100F2C0115B6000", m.gameKey)
        assertEquals("2026-12-25T21:14:03+01:00", m.time)
        assertEquals("0.zip", m.sourceName)
        assertEquals(emptyList(), m.createdFiles)
    }

    @Test
    fun wholeFileUnitIsOneEntry() {
        val save = ByteArray(1000) { it.toByte() }
        file("backup/Game.dsv", save)
        val target = Target(vfs, "drastic", UnitKind.FILE, p("backup/Game.dsv"), exists = true, gameKey = "Game")
        val backup = store.backUp(target, overwrite(target.path), "Game.sav")
        val zip = entries(backup.file)
        assertEquals(setOf("unit/Game.dsv", BackupStore.MANIFEST), zip.keys)
        assertContentEquals(save, zip["unit/Game.dsv"])
        assertEquals(listOf(BackupFile("backup/Game.dsv", 1000, sha256(save))), backup.manifest.files)
        assertEquals(emptyList(), backup.manifest.folders)
    }

    @Test
    fun touchedFilesBacksUpOnlyWhatTheChangeOverwritesOrDeletes() {
        val game = p("drive_c/users/steamuser/AppData/Roaming/Game")
        file("$game/save1.sl2", byteArrayOf(1))
        file("$game/old/tmp.bin", byteArrayOf(2))
        File(data, "$game/old/empty").mkdirs()
        file("drive_c/users/steamuser/Documents/other.txt", byteArrayOf(3))
        val target = Target(vfs, "gamehub-lite", UnitKind.FOLDER, p("drive_c"), true, "Elden Ring", backupScope = BackupScope.TOUCHED_FILES)
        val change = Change(
            deletes = listOf(game.child("old")),
            mkdirs = listOf(game, game.child("new")),
            writes = listOf(
                FileWrite(game.child("save1.sl2"), Content.Bytes(byteArrayOf(9))),
                FileWrite(game.child("new").child("save2.sl2"), Content.Bytes(byteArrayOf(8))),
            ),
        )
        val backup = store.backUp(target, change, "Elden Ring")
        val g = "unit/users/steamuser/AppData/Roaming/Game"
        assertEquals(setOf("$g/old/", "$g/old/empty/", "$g/old/tmp.bin", "$g/save1.sl2", BackupStore.MANIFEST), entries(backup.file).keys)
        val m = backup.manifest
        assertEquals(listOf("$game/old/tmp.bin", "$game/save1.sl2"), m.files.map { it.path })
        assertEquals(listOf("$game/old", "$game/old/empty"), m.folders)
        assertEquals(listOf("$game/new/save2.sl2"), m.createdFiles)
        assertEquals(listOf("$game/new"), m.createdFolders) // Game already exists
        assertEquals(BackupScope.TOUCHED_FILES, m.scope)
        assertTrue(backup.path.startsWith("Backups/gamehub-lite/Elden_Ring-"), backup.path)
    }

    @Test
    fun addModeRecordsTheEmptyStateAndExactlyWhatTheAddCreates() {
        File(data, "user").mkdirs()
        val src = LocalVfs(tmp.newFolder("src")).apply {
            mkdirs(p("pick/sub"))
            writeBytes(p("pick/a.bin"), byteArrayOf(1))
            writeBytes(p("pick/sub/b.bin"), byteArrayOf(2))
        }
        val source = Source(src, p("pick"), "pick")
        val target = Target(vfs, "eden", UnitKind.FOLDER, p("user/save/P/T"), exists = false, gameKey = "T")
        val plan = Plans.folderPlan(source, Plans.sourceTree(source), target)
        val change = Change(plan.deletes, plan.mkdirs, plan.writes)

        val backup = store.backUp(target, change, "pick")

        assertEquals(setOf(BackupStore.MANIFEST), entries(backup.file).keys)
        val m = backup.manifest
        assertFalse(m.existed)
        assertEquals(emptyList(), m.files)
        assertEquals(listOf("user/save", "user/save/P", "user/save/P/T", "user/save/P/T/sub"), m.createdFolders)
        assertEquals(listOf("user/save/P/T/a.bin", "user/save/P/T/sub/b.bin"), m.createdFiles)

        // The recorded empty state must be true: something at the unit means no backup.
        File(data, "user/save/P/T").mkdirs()
        assertFailsWith<IOException> { store.backUp(target, change, "pick") }
        // And a replace needs the unit to be there.
        val gone = Target(vfs, "eden", UnitKind.FOLDER, p("user/other"), exists = true, gameKey = null)
        assertFailsWith<IOException> { store.backUp(gone, overwrite(p("user/other/x")), null) }
    }

    @Test
    fun aTakenNameGetsASuffixAndSortsNewer() {
        file("u/a", byteArrayOf(1))
        val target = Target(vfs, "x", UnitKind.FOLDER, p("u"), true, null)
        val files = (1..3).map { store.backUp(target, overwrite(p("u/a")), null).file }
        assertEquals(listOf("2026-12-25_21-14-03.zip", "2026-12-25_21-14-03-2.zip", "2026-12-25_21-14-03-3.zip"), files.map { it.name })
        assertEquals(files.reversed(), store.list("x").map { it.file })
        assertTrue(store.backupFolder(target).startsWith("Backups/x/u-"), store.backupFolder(target)) // no key: the unit's name
    }

    @Test
    fun oneGameKeyOnTwoUnitPathsGetsTwoUnitIds() {
        val p1 = p("user/save/0000000000000000/P1/0100F2C0115B6000")
        val p2 = p("user/save/0000000000000000/P2/0100F2C0115B6000")
        val a = BackupStore.unitId(p1, "0100F2C0115B6000")
        val b = BackupStore.unitId(p2, "0100F2C0115B6000")
        assertNotEquals(a, b)
        assertTrue(a.startsWith("0100F2C0115B6000-") && b.startsWith("0100F2C0115B6000-"))
        assertEquals(a, BackupStore.unitId(p1, "0100F2C0115B6000"))

        file("$p1/s.bin", byteArrayOf(1))
        file("$p2/s.bin", byteArrayOf(2))
        val one = store.backUp(Target(vfs, "eden", UnitKind.FOLDER, p1, true, "0100F2C0115B6000"), overwrite(p1.child("s.bin")), null)
        val two = store.backUp(Target(vfs, "eden", UnitKind.FOLDER, p2, true, "0100F2C0115B6000"), overwrite(p2.child("s.bin")), null)
        assertNotEquals(one.file.parentFile, two.file.parentFile)
        assertEquals(listOf(one.file), store.list("eden", a).map { it.file })

        // Names are cut to [A-Za-z0-9._-] and 60 characters; nothing usable left gives "save".
        val odd = BackupStore.unitId(p("x/y"), "Pokémon: Platinum/../" + "z".repeat(100))
        assertTrue(Regex("[A-Za-z0-9._-]{60}-[0-9a-f]{8}").matches(odd), odd)
        assertTrue(BackupStore.unitId(p("x/y"), "..").startsWith("save-"))
        assertTrue(BackupStore.unitId(p("x/y"), "").startsWith("y-"))
    }

    @Test
    fun unitIdIsUnchangedWithoutARootAndDiffersPerRoot() {
        val unit = p("user/save/0000000000000000/P/0100F2C0115B6000")
        val key = "0100F2C0115B6000"
        // Backups made before roots were recorded sit under this name: no root must keep it exactly.
        assertEquals("$key-7a8706a4", BackupStore.unitId(unit, key))
        assertEquals("$key-7a8706a4", BackupStore.unitId(unit, key, null))
        // With a root, the hash covers "<root>\n<unit path>".
        val sd = BackupStore.unitId(unit, key, "/storage/ABCD-1234")
        assertEquals("$key-a34def64", sd)
        assertNotEquals(sd, BackupStore.unitId(unit, key, "/storage/emulated/0"))

        // A backup records its target's root and goes to that root's own folder.
        file("$unit/s.bin", byteArrayOf(1))
        val onSd = Target(vfs, "eden", UnitKind.FOLDER, unit, true, key, root = "/storage/ABCD-1234")
        val backup = store.backUp(onSd, overwrite(unit.child("s.bin")), null)
        assertEquals("Backups/eden/$sd", store.backupFolder(onSd))
        assertEquals("Backups/eden/$sd/2026-12-25_21-14-03.zip", backup.path)
        assertEquals("/storage/ABCD-1234", BackupStore.readManifest(backup.file).root)
        val rootless = store.backUp(Target(vfs, "eden", UnitKind.FOLDER, unit, true, key), overwrite(unit.child("s.bin")), null)
        assertNull(BackupStore.readManifest(rootless.file).root)
        assertEquals("Backups/eden/$key-7a8706a4/2026-12-25_21-14-03.zip", rootless.path)
    }

    @Test
    fun aFailedBackupLeavesNoPartialZip() {
        file("u/a.bin", ByteArray(100_000) { it.toByte() })
        file("u/b.bin", ByteArray(10))
        val target = Target(FlakyVfs(vfs, failReads = true), "x", UnitKind.FOLDER, p("u"), true, "k")
        val unitDir = File(saveSwap, store.backupFolder(target))
        assertFailsWith<IOException> { store.backUp(target, overwrite(p("u/a.bin")), null) }
        assertEquals(emptyList(), unitDir.list().orEmpty().toList())

        // A file that reads back another size than listed is no backup either.
        val lying = Target(FlakyVfs(vfs, listedSize = { it.size + 1 }), "x", UnitKind.FOLDER, p("u"), true, "k")
        assertFailsWith<IOException> { store.backUp(lying, overwrite(p("u/a.bin")), null) }
        assertEquals(emptyList(), unitDir.list().orEmpty().toList())

        // Nor is a unit holding a link.
        Files.createSymbolicLink(File(data, "u/link").toPath(), tmp.newFolder("outside").toPath())
        assertFailsWith<IOException> { store.backUp(Target(vfs, "x", UnitKind.FOLDER, p("u"), true, "k"), overwrite(p("u/a.bin")), null) }
        assertEquals(emptyList(), unitDir.list().orEmpty().toList())
    }

    @Test
    fun listIsNewestFirstAndKeepsUnreadableZips() {
        file("a/x", byteArrayOf(1))
        file("b/y", byteArrayOf(2))
        val ta = Target(vfs, "eden", UnitKind.FOLDER, p("a"), true, "A")
        val tb = Target(vfs, "dolphin", UnitKind.FOLDER, p("b"), true, "B")
        val first = store.backUp(ta, overwrite(p("a/x")), null)
        clock.now = clock.now.plusSeconds(60)
        val second = store.backUp(tb, overwrite(p("b/y")), null)
        clock.now = clock.now.plusSeconds(60)
        val third = store.backUp(ta, overwrite(p("a/x")), null)
        val junk = File(first.file.parentFile, "junk.zip").apply { writeText("junk") }
        File(first.file.parentFile, "notes.txt").writeText("not a backup")

        val all = store.list()
        assertEquals(listOf(third.file, second.file, first.file, junk), all.map { it.file })
        assertEquals(third.path, all[0].path)
        assertEquals("eden", all[0].emulatorId)
        assertEquals(BackupStore.unitId(p("a"), "A"), all[0].unitId)
        assertNotNull(all[0].manifest)
        assertNull(all[3].manifest)
        assertNotNull(all[3].problem)
        assertEquals(listOf(third.file, first.file, junk), store.list("eden").map { it.file })
        assertEquals(listOf(second.file), store.list(unitId = BackupStore.unitId(p("b"), "B")).map { it.file })
        assertEquals(emptyList(), store.list(unitId = "../eden"))
        assertEquals(emptyList(), store.list("nothing-here"))
        assertTrue(junk.exists())
    }

    @Test
    fun newestIsTheListsFirstWithOnlyItsManifestRead() {
        assertNull(store.newest())
        file("a/x", byteArrayOf(1))
        file("b/y", byteArrayOf(2))
        store.backUp(Target(vfs, "eden", UnitKind.FOLDER, p("a"), true, "A"), overwrite(p("a/x")), null)
        clock.now = clock.now.plusSeconds(60)
        val tb = Target(vfs, "dolphin", UnitKind.FOLDER, p("b"), true, "B")
        val second = store.backUp(tb, overwrite(p("b/y")), null)
        val sameSecond = store.backUp(tb, overwrite(p("b/y")), null) // "-2": the later of the two
        File(second.file.parentFile, "junk.zip").writeText("junk") // no time in its name: never the newest

        val newest = assertNotNull(store.newest())
        assertEquals(sameSecond.file, newest.file)
        assertEquals("dolphin", newest.emulatorId)
        assertNotNull(newest.manifest)
        assertEquals(store.list().first().file, newest.file)
    }

    @Test
    fun aManifestTimeOutOfRangeSortsLastInsteadOfBreakingTheList() {
        file("a/x", byteArrayOf(1))
        val real = store.backUp(Target(vfs, "eden", UnitKind.FOLDER, p("a"), true, "A"), overwrite(p("a/x")), null)
        // Parses, but overflows epoch millis; the list (and so Undo) must not throw on it.
        val far = File(real.file.parentFile, "far.zip")
        ZipOutputStream(FileOutputStream(far)).use { out ->
            out.putNextEntry(ZipEntry(BackupStore.MANIFEST))
            out.write(PipelineJson.encodeToString(BackupManifest.serializer(), real.manifest.copy(time = "+999999999-12-31T23:59:59Z")).toByteArray())
            out.closeEntry()
        }
        assertEquals(listOf(real.file, far), store.list("eden").map { it.file })
    }

    @Test
    fun exportZipsAFolderUnitAsAFolderAndAFileUnitAsTheFile() {
        file("saves/T/a.bin", byteArrayOf(1))
        File(data, "saves/T/empty").mkdirs()
        file("cards/Mcd001.ps2", ByteArray(64) { 3 })
        val folderUnit = Target(vfs, "eden", UnitKind.FOLDER, p("saves/T"), true, "0100F2C0115B6000")

        val folder = store.export(folderUnit)
        assertEquals(
            "Exports/eden-${BackupStore.unitId(p("saves/T"), "0100F2C0115B6000")}-2026-12-25_21-14-03.zip",
            folder.relativeTo(saveSwap).invariantSeparatorsPath,
        )
        val zip = entries(folder)
        assertEquals(setOf("T/", "T/a.bin", "T/empty/"), zip.keys)
        assertContentEquals(byteArrayOf(1), zip["T/a.bin"])

        val card = store.export(Target(vfs, "nethersx2", UnitKind.CARD, p("cards/Mcd001.ps2"), true, "Mcd001.ps2"))
        assertEquals(mapOf("Mcd001.ps2" to ByteArray(64) { 3 }.toList()), entries(card).mapValues { it.value!!.toList() })

        assertTrue(store.export(folderUnit).name.endsWith("-2.zip"))
        assertFailsWith<IOException> { store.export(Target(vfs, "eden", UnitKind.FILE, p("saves/T"), true, null)) }
        assertFailsWith<IOException> { store.export(Target(vfs, "eden", UnitKind.FOLDER, p("saves/missing"), true, null)) }
        // Leaving a link out would make an incomplete copy that could later replace the PC's save.
        Files.createSymbolicLink(File(data, "saves/T/link").toPath(), tmp.newFolder("outside").toPath())
        assertFailsWith<IOException> { store.export(folderUnit) }
        assertEquals(3, File(saveSwap, "Exports").list()!!.size)
    }
}
