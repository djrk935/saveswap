package dev.saveswap.core.pc.ludusavi

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.VfsException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LudusaviFinderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun yaml(name: String) = "---\nname: $name\ndrives:\n  drive-C: \"C:\"\nbackups: []\n"

    @Test
    fun findsTheGameWhenItsFolderIsPicked() {
        val vfs = LocalVfs(tmp.root)
        vfs.put("Elden Ring/mapping.yaml", yaml("ELDEN RING"))
        val game = LudusaviFinder.find(vfs, RelPath.of("Elden Ring")).single()
        assertEquals(RelPath.of("Elden Ring"), game.folder)
        assertEquals("ELDEN RING", game.mapping!!.name)
        assertNull(game.problem)
    }

    @Test
    fun findsEveryGameUnderABackupRootAndNothingElse() {
        val vfs = LocalVfs(tmp.root)
        vfs.put("root/Game B/mapping.yaml", yaml("Game B"))
        vfs.put("root/Game A/mapping.yaml", yaml("Game A"))
        // A save file that happens to be called mapping.yaml: game folders are not searched further.
        vfs.put("root/Game A/drive-C/Saves/mapping.yaml", yaml("Not a game"))
        vfs.put("root/notes/readme.txt", "hello")
        vfs.put("root/d1/d2/d3/d4/Deep/mapping.yaml", yaml("Deep"))
        vfs.put("elsewhere/Linked/mapping.yaml", yaml("Linked"))
        Files.createSymbolicLink(File(tmp.root, "root/link").toPath(), File(tmp.root, "elsewhere").toPath())

        val root = RelPath.of("root")
        assertEquals(listOf("Game A", "Game B"), LudusaviFinder.find(vfs, root).map { it.mapping!!.name })
        assertEquals(listOf("Deep", "Game A", "Game B"), LudusaviFinder.find(vfs, root, maxDepth = 5).map { it.mapping!!.name })
        assertEquals(RelPath.of("root/Game A"), LudusaviFinder.find(vfs, root).first().folder)
    }

    @Test
    fun reportsAMappingItCannotUse() {
        val vfs = LocalVfs(tmp.root)
        vfs.put("root/Broken/mapping.yaml", "name: [oops")
        vfs.put("root/Good/mapping.yaml", yaml("Good"))
        val games = LudusaviFinder.find(vfs, RelPath.of("root"))
        val broken = games.single { it.folder.name == "Broken" }
        assertNull(broken.mapping)
        assertNotNull(broken.problem)
        assertEquals("Good", games.single { it.folder.name == "Good" }.mapping!!.name)
    }

    @Test
    fun turnsALegacyMappingIntoOneDotBackupLikeLudusavi() {
        val vfs = LocalVfs(tmp.root)
        vfs.put("root/Old/mapping.yaml", "---\nname: Old Game\ndrives:\n  drive-C: \"C:\"\n")
        vfs.put("root/Old/drive-C/Users/me/AppData/Roaming/Old/save.dat", "save")
        vfs.put("root/Old/drive-Z/not-in-drives.txt", "x")
        vfs.put("root/Old/registry.yaml", "HKEY_CURRENT_USER: {}")
        vfs.put("root/Empty/mapping.yaml", "---\nname: Empty\ndrives:\n  drive-C: \"C:\"\n")

        val games = LudusaviFinder.find(vfs, RelPath.of("root"))
        assertEquals(emptyList(), games.single { it.mapping!!.name == "Empty" }.mapping!!.backups)
        val mapping = games.single { it.mapping!!.name == "Old Game" }.mapping!!
        val full = mapping.backups.single()
        assertEquals(".", full.name)
        assertEquals(mapOf("C:/Users/me/AppData/Roaming/Old/save.dat" to LudusaviFile(sha1("save"), 4)), full.files)
        assertEquals(sha1("HKEY_CURRENT_USER: {}"), full.registry.hash)
        assertEquals(listOf("C:/Users/me/AppData/Roaming/Old/save.dat"), mapping.newestState().files.map { it.key })
    }

    @Test
    fun aLegacyBackupOverTheByteLimitIsReportedNotHashed() {
        val vfs = LocalVfs(tmp.root)
        vfs.put("root/Old/mapping.yaml", "---\nname: Old Game\ndrives:\n  drive-C: \"C:\"\n")
        vfs.put("root/Old/drive-C/big.bin", "x")
        val huge = object : Vfs by vfs {
            override fun list(dir: RelPath): List<Entry> =
                vfs.list(dir).map { if (it.name == "big.bin") it.copy(size = LudusaviRestorePlanner.MAX_TOTAL_BYTES + 1) else it }

            override fun openRead(path: RelPath) = if (path.name == "big.bin") error("hashed $path") else vfs.openRead(path)
        }
        val game = LudusaviFinder.find(huge, RelPath.of("root")).single()
        assertNull(game.mapping)
        assertTrue("larger than 4 GB" in game.problem!!)
    }

    @Test
    fun aRootThatCannotBeListedThrowsButAnUnreadableSubfolderIsSkipped() {
        val vfs = LocalVfs(tmp.root)
        assertFailsWith<IOException> { LudusaviFinder.find(vfs, RelPath.of("missing")) }
        vfs.put("root/Bad/x.txt", "x")
        vfs.put("root/Good/mapping.yaml", yaml("Good"))
        val flaky = object : Vfs by vfs {
            override fun list(dir: RelPath): List<Entry> = if (dir.name == "Bad") throw VfsException("no access") else vfs.list(dir)
        }
        assertEquals(listOf("Good"), LudusaviFinder.find(flaky, RelPath.of("root")).map { it.mapping!!.name })
    }
}
