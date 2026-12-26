package dev.saveswap.core.pc.ludusavi

import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.copyFile
import dev.saveswap.core.fs.exists
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pc.Bottle
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LudusaviRestorePlannerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var vfs: LocalVfs
    private lateinit var bottle: Bottle
    private val c = "b1/drive_c"
    private val noZip: (Vfs, RelPath) -> Vfs = { _, path -> error("unexpected zip $path") }

    @Before
    fun setUp() {
        vfs = LocalVfs(tmp.root)
        for (dir in listOf("users/steamuser/AppData/Roaming", "users/Public/Documents", "ProgramData", "windows")) {
            vfs.mkdirs(RelPath.of("$c/$dir"))
        }
        bottle = Bottle(vfs, RelPath.of(c), "Elden Ring")
    }

    private fun game(folder: String = "bk/Game") = LudusaviFinder.find(vfs, RelPath.of(folder)).single()

    private fun plan(
        game: LudusaviGame,
        openZip: (Vfs, RelPath) -> Vfs = noZip,
        steam: (String) -> RelPath? = { null },
        allowSteamUserdata: Boolean = false,
    ) = LudusaviRestorePlanner.plan(game, bottle, "gamehub.lite", openZip, steam, allowSteamUserdata)

    /** Runs a plan the way the pipeline will: folders first, then every write. */
    private fun apply(plan: WritePlan) {
        plan.mkdirs.forEach(plan.target.vfs::mkdirs)
        for (w in plan.writes) {
            val src = w.content as Content.FromSource
            copyFile(src.vfs, src.path, plan.target.vfs, w.dst)
        }
    }

    /** One `files:` entry of mapping.yaml, [indent] spaces deep. */
    private fun entry(key: String, data: String, indent: Int = 6): String {
        val pad = " ".repeat(indent)
        return "$pad\"$key\":\n$pad  hash: ${sha1(data)}\n$pad  size: ${data.length}\n"
    }

    @Test
    fun restoresAFullBackupIntoTheBottle() {
        val key = "C:/Users/me/AppData/Roaming/EldenRing/7656/ER0000.sl2"
        vfs.put("bk/Game/drive-C/Users/me/AppData/Roaming/EldenRing/7656/ER0000.sl2", "elden save")
        vfs.put("bk/Game/drive-D/Games/x.cfg", "d")
        vfs.put(
            "bk/Game/mapping.yaml",
            "---\nname: ELDEN RING\ndrives:\n  drive-C: \"C:\"\n  drive-D: \"D:\"\nbackups:\n  - name: \".\"\n" +
                "    when: \"2026-12-24T21:03:00Z\"\n    files:\n" + entry(key, "elden save") + entry("D:/Games/x.cfg", "d") +
                "    registry:\n      hash: ${sha1("registry")}\n    children: []\n",
        )

        val p = plan(game())
        val dst = RelPath.of("$c/users/steamuser/AppData/Roaming/EldenRing/7656/ER0000.sl2")
        assertEquals(listOf(LudusaviMappedFile(key, dst, 10, sha1("elden save"))), p.mapped)
        assertEquals(listOf("D:/Games/x.cfg", "Windows registry"), p.skipped.map { it.what })

        val wp = p.writePlan
        assertSame(vfs, wp.target.vfs)
        assertEquals("gamehub.lite", wp.target.emulatorId)
        assertEquals(UnitKind.FOLDER, wp.target.kind)
        assertEquals(RelPath.of(c), wp.target.path)
        assertTrue(wp.target.exists)
        assertEquals("ELDEN RING", wp.target.gameKey)
        assertEquals(BackupScope.TOUCHED_FILES, wp.target.backupScope)
        assertEquals(emptyList(), wp.deletes)
        assertEquals(
            listOf("$c/users/steamuser/AppData/Roaming/EldenRing", "$c/users/steamuser/AppData/Roaming/EldenRing/7656").map(RelPath::of),
            wp.mkdirs,
        )
        assertEquals(listOf(dst), wp.writes.map { it.dst })
        assertTrue(wp.warnings.isNotEmpty())
        apply(wp)
        assertContentEquals("elden save".toByteArray(), vfs.readBytes(dst))
    }

    @Test
    fun takesTheLastChildAndWhatItInheritsFromItsFullBackup() {
        val a = "C:/ProgramData/Game/a.sav"
        val b = "C:/ProgramData/Game/b.sav"
        val removed = "C:/ProgramData/Game/c.sav"
        vfs.put("bk/Game/backup-1/drive-C/ProgramData/Game/a.sav", "a1")
        vfs.put("bk/Game/backup-1/drive-C/ProgramData/Game/b.sav", "b1")
        vfs.put("bk/Game/backup-1/drive-C/ProgramData/Game/c.sav", "c1")
        vfs.put("bk/Game/backup-2-diff/drive-C/ProgramData/Game/a.sav", "a2")
        vfs.put("bk/Game/backup-3-diff/drive-C/ProgramData/Game/b.sav", "b3")
        vfs.put("$c/ProgramData/Game/c.sav", "kept")
        // No `drives` entry: like Ludusavi, the files are then looked for in drive-C.
        vfs.put(
            "bk/Game/mapping.yaml",
            "name: Game\nbackups:\n  - name: backup-1\n    files:\n" + entry(a, "a1") + entry(b, "b1") + entry(removed, "c1") +
                "    children:\n" +
                "      - name: backup-2-diff\n        files:\n" + entry(a, "a2", 10) + "          \"$removed\": ~\n" +
                "      - name: backup-3-diff\n        files:\n" + entry(b, "b3", 10) + "          \"$removed\": ~\n",
        )

        val p = plan(game())
        assertEquals(listOf(b, a), p.mapped.map { it.windowsPath })
        val sources = p.writePlan.writes.map { (it.content as Content.FromSource).path.value }
        assertEquals(
            listOf("bk/Game/backup-3-diff/drive-C/ProgramData/Game/b.sav", "bk/Game/backup-1/drive-C/ProgramData/Game/a.sav"),
            sources,
        )
        apply(p.writePlan)
        assertEquals("a1", String(vfs.readBytes(RelPath.of("$c/ProgramData/Game/a.sav"))))
        assertEquals("b3", String(vfs.readBytes(RelPath.of("$c/ProgramData/Game/b.sav"))))
        assertEquals("kept", String(vfs.readBytes(RelPath.of("$c/ProgramData/Game/c.sav"))))
    }

    @Test
    fun readsAZipBackupThroughOpenZip() {
        val key = "C:/Users/Public/Documents/Game/z.sav"
        vfs.put("unzipped/drive-C-2/Users/Public/Documents/Game/z.sav", "zipped")
        vfs.put("bk/Game/backup-20260101T000000Z.zip", "PK")
        vfs.put(
            "bk/Game/mapping.yaml",
            "name: Game\ndrives:\n  drive-C-2: \"C:\"\nbackups:\n  - name: backup-20260101T000000Z.zip\n    files:\n" + entry(key, "zipped"),
        )
        val zipVfs = LocalVfs(File(tmp.root, "unzipped"))
        val opened = mutableListOf<RelPath>()
        val g = game()
        val p = plan(g, openZip = { v, path ->
            assertSame(g.vfs, v)
            opened += path
            zipVfs
        })
        assertEquals(listOf(RelPath.of("bk/Game/backup-20260101T000000Z.zip")), opened)
        val src = p.writePlan.writes.single().content as Content.FromSource
        assertSame(zipVfs, src.vfs)
        assertEquals(RelPath.of("drive-C-2/Users/Public/Documents/Game/z.sav"), src.path)
        apply(p.writePlan)
        assertEquals("zipped", String(vfs.readBytes(RelPath.of("$c/users/Public/Documents/Game/z.sav"))))
    }

    @Test
    fun refusesFilesThatDoNotMatchMappingYaml() {
        val key = "C:/ProgramData/Game/s.sav"
        fun backup(stored: String?, listed: String) {
            File(tmp.root, "bk").deleteRecursively()
            if (stored != null) vfs.put("bk/Game/drive-C/ProgramData/Game/s.sav", stored)
            vfs.put("bk/Game/mapping.yaml", "name: Game\ndrives:\n  drive-C: \"C:\"\nbackups:\n  - name: \".\"\n    files:\n" + entry(key, listed))
        }
        backup("tampered", "original")
        assertTrue(key in assertFailsWith<ConvertException> { plan(game()) }.message!!)
        backup("short", "original")
        assertFailsWith<ConvertException> { plan(game()) }
        backup(null, "original")
        assertTrue("missing" in assertFailsWith<ConvertException> { plan(game()) }.message!!)
        backup("original", "original")
        assertEquals(1, plan(game()).mapped.size)
    }

    @Test
    fun refusesWhenNothingCanBeRestored() {
        vfs.put("bk/Game/drive-D/s.sav", "d")
        vfs.put(
            "bk/Game/mapping.yaml",
            "name: Game\ndrives:\n  drive-D: \"D:\"\nbackups:\n  - name: \".\"\n    files:\n" + entry("D:/s.sav", "d") +
                "    registry:\n      hash: ${sha1("r")}\n",
        )
        assertFailsWith<ConvertException> { plan(game()) }
        vfs.put("bk/Empty/mapping.yaml", "name: Empty\nbackups: []\n")
        assertFailsWith<ConvertException> { plan(game("bk/Empty")) }
        vfs.put("bk/Broken/mapping.yaml", "name: [")
        assertFailsWith<ConvertException> { plan(game("bk/Broken")) }
    }

    @Test
    fun twoFilesForTheSamePlaceKeepTheFirst() {
        val alice = "C:/Users/alice/AppData/Roaming/G/s.sav"
        val bob = "C:/Users/bob/AppData/Roaming/G/s.sav"
        vfs.put("bk/Game/drive-C/Users/alice/AppData/Roaming/G/s.sav", "A")
        vfs.put("bk/Game/drive-C/Users/bob/AppData/Roaming/G/s.sav", "B")
        vfs.put("bk/Game/mapping.yaml", "name: Game\ndrives:\n  drive-C: \"C:\"\nbackups:\n  - name: \".\"\n    files:\n" + entry(bob, "B") + entry(alice, "A"))
        val p = plan(game())
        assertEquals(listOf(alice), p.mapped.map { it.windowsPath })
        assertEquals(bob, p.skipped.single().what)
        assertTrue(alice in p.skipped.single().why)
    }

    @Test
    fun aFileAndAFolderOfTheSameNameKeepTheFirst() {
        val file = "C:/Users/me/AppData/Roaming/H"
        val inFolder = "C:/Users/me/AppData/Roaming/H/s.sav"
        val lowerFile = "C:/Users/me/AppData/Roaming/h"
        vfs.put("bk/One/drive-C/Users/me/AppData/Roaming/H", "f")
        vfs.put("bk/One/mapping.yaml", "name: One\nbackups:\n  - name: \".\"\n    files:\n" + entry(file, "f") + entry(inFolder, "s"))
        val one = plan(game("bk/One"))
        assertEquals(listOf(file), one.mapped.map { it.windowsPath })
        assertEquals(LudusaviSkipped(inFolder, "Goes to the same place as $file"), one.skipped.single())

        vfs.put("bk/Two/drive-C/Users/me/AppData/Roaming/H/s.sav", "s")
        vfs.put("bk/Two/mapping.yaml", "name: Two\nbackups:\n  - name: \".\"\n    files:\n" + entry(lowerFile, "f") + entry(inFolder, "s"))
        val two = plan(game("bk/Two"))
        assertEquals(listOf(inFolder), two.mapped.map { it.windowsPath })
        assertEquals(LudusaviSkipped(lowerFile, "Goes to the same place as $inFolder"), two.skipped.single())
    }

    @Test
    fun refusesSizesOverTheLimitEvenWhenTheirSumOverflows() {
        val huge = Long.MAX_VALUE / 2 + 1
        vfs.put(
            "bk/Game/mapping.yaml",
            "name: Game\nbackups:\n  - name: \".\"\n    files:\n" +
                "      \"C:/ProgramData/G/a\":\n        hash: x\n        size: $huge\n" +
                "      \"C:/ProgramData/G/b\":\n        hash: x\n        size: $huge\n",
        )
        assertTrue("larger than 4 GB" in assertFailsWith<ConvertException> { plan(game()) }.message!!)
    }

    @Test
    fun skipsALinkedProfileFolderAndRestoresTheRest() {
        val appData = File(tmp.root, "$c/users/steamuser/AppData")
        appData.deleteRecursively()
        File(tmp.root, "android/Roaming").mkdirs()
        Files.createSymbolicLink(appData.toPath(), File(tmp.root, "android").toPath())
        val linked = "C:/Users/me/AppData/Roaming/G/s.sav"
        val public = "C:/Users/Public/Documents/G/p.sav"
        vfs.put("bk/Game/drive-C/Users/me/AppData/Roaming/G/s.sav", "s")
        vfs.put("bk/Game/drive-C/Users/Public/Documents/G/p.sav", "p")
        vfs.put("bk/Game/mapping.yaml", "name: Game\ndrives:\n  drive-C: \"C:\"\nbackups:\n  - name: \".\"\n    files:\n" + entry(linked, "s") + entry(public, "p"))
        val p = plan(game())
        assertEquals(listOf(public), p.mapped.map { it.windowsPath })
        assertEquals(linked, p.skipped.single().what)
        apply(p.writePlan)
        assertFalse(vfs.exists(RelPath.of("android/Roaming/G")))
    }

    @Test
    fun steamCloudSavesGoToTheEmulatorFolderOnlyWhenAllowed() {
        val cloud = "C:/Program Files (x86)/Steam/userdata/12345/335300/remote/save.dat"
        val public = "C:/Users/Public/Documents/G/p.sav"
        vfs.put("bk/Game/drive-C/Program Files (x86)/Steam/userdata/12345/335300/remote/save.dat", "cloud")
        vfs.put("bk/Game/drive-C/Users/Public/Documents/G/p.sav", "p")
        vfs.put("bk/Game/mapping.yaml", "name: Game\ndrives:\n  drive-C: \"C:\"\nbackups:\n  - name: \".\"\n    files:\n" + entry(cloud, "cloud") + entry(public, "p"))
        val codex = RelPath.of("$c/users/Public/Documents/Steam/CODEX/335300")
        vfs.mkdirs(codex)
        val lookup = { id: String -> if (id == "335300") codex else null }

        val off = plan(game(), steam = lookup)
        assertEquals(listOf(public), off.mapped.map { it.windowsPath })
        assertEquals(cloud, off.skipped.single().what)

        val on = plan(game(), steam = lookup, allowSteamUserdata = true)
        assertEquals(codex.child("remote").child("save.dat"), on.mapped.single { it.windowsPath == cloud }.bottlePath)
        assertEquals(emptyList(), on.skipped)
        apply(on.writePlan)
        assertEquals("cloud", String(vfs.readBytes(codex.child("remote").child("save.dat"))))
    }

    @Test
    fun restoresALegacyBackup() {
        vfs.put("bk/Game/mapping.yaml", "---\nname: Old\ndrives:\n  drive-C: \"C:\"\n")
        vfs.put("bk/Game/drive-C/Users/me/Documents/Old/save.dat", "legacy")
        vfs.mkdirs(RelPath.of("$c/users/steamuser/Documents"))
        val p = plan(game())
        assertEquals(listOf(RelPath.of("$c/users/steamuser/Documents/Old/save.dat")), p.mapped.map { it.bottlePath })
        val src = p.writePlan.writes.single().content as Content.FromSource
        assertEquals(RelPath.of("bk/Game/drive-C/Users/me/Documents/Old/save.dat"), src.path)
        assertEquals(6L, src.length)
    }

    @Test
    fun theTargetNamesTheDataRootTheBottleIsIn() {
        vfs.put("bk/Game/mapping.yaml", "---\nname: Old\ndrives:\n  drive-C: \"C:\"\n")
        vfs.put("bk/Game/drive-C/ProgramData/Old/save.dat", "legacy")
        val root = "/storage/emulated/0/Android/data/gamehub.lite"
        assertEquals(root, LudusaviRestorePlanner.plan(game(), bottle, "gamehub.lite", noZip, { null }, root = root).writePlan.target.root)
        assertEquals(null, plan(game()).writePlan.target.root)
    }

    @Test
    fun neverReadsABackupThroughASymlink() {
        val yaml = "name: Game\ndrives:\n  drive-C: \"C:\"\nbackups:\n  - name: \".\"\n    files:\n" + entry("C:/ProgramData/Game/s.sav", "save")
        vfs.put("elsewhere/drive/ProgramData/Game/s.sav", "save")
        // The backed-up file is a link to a file with exactly the listed bytes.
        vfs.put("bk/File/mapping.yaml", yaml)
        vfs.mkdirs(RelPath.of("bk/File/drive-C/ProgramData/Game"))
        Files.createSymbolicLink(
            File(tmp.root, "bk/File/drive-C/ProgramData/Game/s.sav").toPath(),
            File(tmp.root, "elsewhere/drive/ProgramData/Game/s.sav").toPath(),
        )
        assertTrue("missing" in assertFailsWith<ConvertException> { plan(game("bk/File")) }.message!!)
        // The drive folder is a link.
        vfs.put("bk/Folder/mapping.yaml", yaml)
        Files.createSymbolicLink(File(tmp.root, "bk/Folder/drive-C").toPath(), File(tmp.root, "elsewhere/drive").toPath())
        assertFailsWith<ConvertException> { plan(game("bk/Folder")) }
        assertFalse(vfs.exists(RelPath.of("$c/ProgramData/Game")))
    }

    @Test
    fun readsEachFileFromItsOwnBackupWhenAFolderBackupHasAZippedChild() {
        val a = "C:/ProgramData/Game/a.sav"
        val b = "C:/ProgramData/Game/b.sav"
        vfs.put("bk/Game/backup-1/drive-C/ProgramData/Game/a.sav", "a1")
        vfs.put("bk/Game/backup-1/drive-C/ProgramData/Game/b.sav", "b1")
        vfs.put("bk/Game/backup-2-diff.zip", "PK")
        vfs.put("unzipped/drive-C/ProgramData/Game/a.sav", "a2")
        vfs.put(
            "bk/Game/mapping.yaml",
            "name: Game\ndrives:\n  drive-C: \"C:\"\nbackups:\n  - name: backup-1\n    files:\n" + entry(a, "a1") + entry(b, "b1") +
                "    children:\n      - name: backup-2-diff.zip\n        files:\n" + entry(a, "a2", 10),
        )
        val zipVfs = LocalVfs(File(tmp.root, "unzipped"))
        val p = plan(game(), openZip = { _, path ->
            assertEquals(RelPath.of("bk/Game/backup-2-diff.zip"), path)
            zipVfs
        })
        assertEquals(
            listOf(true to "drive-C/ProgramData/Game/a.sav", false to "bk/Game/backup-1/drive-C/ProgramData/Game/b.sav"),
            p.writePlan.writes.map { (it.content as Content.FromSource).let { s -> (s.vfs === zipVfs) to s.path.value } },
        )
        apply(p.writePlan)
        assertEquals("a2", String(vfs.readBytes(RelPath.of("$c/ProgramData/Game/a.sav"))))
        assertEquals("b1", String(vfs.readBytes(RelPath.of("$c/ProgramData/Game/b.sav"))))
    }

    @Test
    fun refusesMoreFilesThanTheLimitBeforeLookingAtTheBottle() {
        val yaml = StringBuilder("name: Game\nbackups:\n  - name: \".\"\n    files:\n")
        for (i in 0..LudusaviRestorePlanner.MAX_FILES) yaml.append("      \"C:/ProgramData/G/f$i\":\n        hash: x\n        size: 1\n")
        vfs.put("bk/Game/mapping.yaml", yaml.toString())
        val untouchable = object : Vfs by vfs {
            override fun list(dir: RelPath): List<Entry> = error("listed $dir")
        }
        val e = assertFailsWith<ConvertException> {
            LudusaviRestorePlanner.plan(game(), Bottle(untouchable, RelPath.of(c), "b1"), "gamehub.lite", noZip, { null })
        }
        assertTrue("more than ${LudusaviRestorePlanner.MAX_FILES} files" in e.message!!)
    }
}
