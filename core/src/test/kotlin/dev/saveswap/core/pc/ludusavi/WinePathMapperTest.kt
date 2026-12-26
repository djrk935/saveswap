package dev.saveswap.core.pc.ludusavi

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.pc.Bottle
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WinePathMapperTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var vfs: LocalVfs
    private lateinit var bottle: Bottle
    private val c = "b1/drive_c"

    @Before
    fun setUp() {
        vfs = LocalVfs(tmp.root)
        for (dir in listOf(
            "users/Public/Documents", "users/steamuser/AppData/Roaming", "users/steamuser/AppData/Local",
            "users/steamuser/AppData/LocalLow", "users/steamuser/Documents", "users/steamuser/Saved Games",
            "ProgramData", "windows", "Program Files (x86)", "Games",
        )) {
            vfs.mkdirs(RelPath.of("$c/$dir"))
        }
        bottle = Bottle(vfs, RelPath.of(c), "b1")
    }

    private fun mapper(allowSteamUserdata: Boolean = false, steam: (String) -> RelPath? = { null }) =
        WinePathMapper(bottle, steam, allowSteamUserdata)

    private fun to(path: String, vararg newFolders: String) =
        WineMapping.Mapped(RelPath.of("$c/$path"), newFolders.map { RelPath.of("$c/$it") })

    private fun reason(m: WineMapping): String = (m as WineMapping.Skipped).reason

    @Test
    fun publicGoesToPublic() {
        assertEquals(
            to("users/Public/Documents/Game/save.dat", "users/Public/Documents/Game"),
            mapper().map("C:/Users/Public/Documents/Game/save.dat"),
        )
    }

    @Test
    fun anyUserGoesToTheBottleUser() {
        assertEquals(
            to(
                "users/steamuser/AppData/Roaming/EldenRing/7656/ER0000.sl2",
                "users/steamuser/AppData/Roaming/EldenRing", "users/steamuser/AppData/Roaming/EldenRing/7656",
            ),
            mapper().map("C:/Users/Alice/AppData/Roaming/EldenRing/7656/ER0000.sl2"),
        )
        assertEquals(to("users/steamuser/Saved Games/G/s", "users/steamuser/Saved Games/G"), mapper().map("C:/Users/Bob/Saved Games/G/s"))
    }

    @Test
    fun windowsPathsMatchIgnoringCase() {
        assertEquals(
            to("users/steamuser/AppData/Roaming/Game/s.dat", "users/steamuser/AppData/Roaming/Game"),
            mapper().map("c:/USERS/bob/appdata/roaming/Game/s.dat"),
        )
        vfs.put("$c/users/steamuser/Documents/My Games/X/SAVE.DAT", "old")
        assertEquals(to("users/steamuser/Documents/My Games/X/SAVE.DAT"), mapper().map("C:/Users/a/Documents/my games/x/save.dat"))
        assertEquals(to("windows/game.ini"), mapper().map("C:/Windows/game.ini"))
    }

    @Test
    fun oldWindowsProfileNamesUseLudusavisAliases() {
        val m = mapper()
        assertEquals(to("users/steamuser/Documents/G/s", "users/steamuser/Documents/G"), m.map("C:/Users/a/My Documents/G/s"))
        assertEquals(to("users/steamuser/AppData/Roaming/G/s", "users/steamuser/AppData/Roaming/G"), m.map("C:/Users/a/Application Data/G/s"))
        assertEquals(to("users/steamuser/AppData/Local/G/s", "users/steamuser/AppData/Local/G"), m.map("C:/Users/a/Local Settings/Application Data/G/s"))
        assertEquals(to("users/steamuser/AppData/LocalLow/G/s", "users/steamuser/AppData/LocalLow/G"), m.map("C:/Users/a/Local Settings/Application Data/Low/G/s"))
        assertEquals(to("users/steamuser/AppData/LocalLow/G/s", "users/steamuser/AppData/LocalLow/G"), m.map("C:/Users/a/AppData/Local/Low/G/s"))
        assertEquals(to("users/steamuser/G/s", "users/steamuser/G"), m.map("C:/Users/a/G/s"))
    }

    @Test
    fun theBottleUserIsTheOneUserFolder() {
        vfs.mkdirs(RelPath.of("b2/drive_c/users/xuser"))
        vfs.mkdirs(RelPath.of("b2/drive_c/users/Public"))
        val winlator = Bottle(vfs, RelPath.of("b2/drive_c"), "b2")
        assertEquals(
            WineMapping.Mapped(RelPath.of("b2/drive_c/users/xuser/x/s"), listOf(RelPath.of("b2/drive_c/users/xuser/x"))),
            WinePathMapper(winlator, { null }, false).map("C:/Users/me/x/s"),
        )
        // No single user folder: Ludusavi refuses such a prefix, so nothing is written into a made-up users/steamuser.
        vfs.mkdirs(RelPath.of("b3/drive_c/users/Public"))
        val empty = Bottle(vfs, RelPath.of("b3/drive_c"), "b3")
        assertTrue("users/steamuser" in reason(WinePathMapper(empty, { null }, false).map("C:/Users/me/x/s")))
    }

    @Test
    fun systemUserFoldersFollowTheGenericRuleLikeLudusavi() {
        assertEquals(to("users/Default/AppData/x.dat", "users/Default", "users/Default/AppData"), mapper().map("C:/Users/Default/AppData/x.dat"))
    }

    @Test
    fun programDataAndOtherFoldersOfC() {
        assertEquals(to("ProgramData/Game/s", "ProgramData/Game"), mapper().map("C:/ProgramData/Game/s"))
        assertEquals(to("Games/X/s", "Games/X"), mapper().map("C:/Games/X/s"))
        assertTrue("drive_c/Ubisoft" in reason(mapper().map("C:/Ubisoft/Game/save")))
        assertTrue(mapper().map("C:/save.dat") is WineMapping.Skipped)
    }

    @Test
    fun otherDrivesNetworkPathsAndNonWindowsPathsAreSkipped() {
        assertTrue("D:" in reason(mapper().map("D:/Games/save.dat")))
        assertTrue("Network" in reason(mapper().map("\\\\server\\share/save.dat")))
        assertTrue(mapper().map("/home/deck/.local/share/game/save.dat") is WineMapping.Skipped)
        assertTrue(mapper().map("") is WineMapping.Skipped)
    }

    @Test
    fun unsafePathsAreSkipped() {
        for (bad in listOf("C:/Users/a/../../x", "C:/a//b", "C:/", "C:/a/./b", "C:/a/b\\c")) {
            assertTrue(mapper().map(bad) is WineMapping.Skipped, bad)
        }
    }

    @Test
    fun steamUserdataIsOffUntilAllowed() {
        val key = "C:/Program Files (x86)/Steam/userdata/12345/335300/remote/sub/save.dat"
        assertTrue("Steam" in reason(mapper().map(key)))

        val codex = "users/Public/Documents/Steam/CODEX/335300"
        vfs.mkdirs(RelPath.of("$c/$codex"))
        val lookup = { id: String -> if (id == "335300") RelPath.of("$c/$codex") else null }
        // Steam's <appid>/remote/<rest> goes to the emulator's <appid>/remote/<rest> (design §5.6 step 5).
        assertEquals(to("$codex/remote/sub/save.dat", "$codex/remote", "$codex/remote/sub"), mapper(true, lookup).map(key))
        vfs.mkdirs(RelPath.of("$c/$codex/Remote"))
        assertEquals(to("$codex/Remote/sub/save.dat", "$codex/Remote/sub"), mapper(true, lookup).map(key))
        assertTrue(mapper(true, lookup).map(key.replace("335300", "999")) is WineMapping.Skipped)
        assertTrue("screenshots" in reason(mapper(true) { RelPath.of("$c/$codex") }.map("C:/Program Files (x86)/Steam/userdata/1/760/remote/335300/screenshots/a.jpg")))
        assertTrue(mapper(true) { RelPath.of("b1/elsewhere") }.map(key) is WineMapping.Skipped)
    }

    @Test
    fun linksAndThingsInTheWayAreSkipped() {
        val appData = File(tmp.root, "$c/users/steamuser/AppData")
        appData.deleteRecursively()
        File(tmp.root, "android/Roaming").mkdirs()
        Files.createSymbolicLink(appData.toPath(), File(tmp.root, "android").toPath())
        assertTrue("link" in reason(mapper().map("C:/Users/a/AppData/Roaming/G/s")))

        vfs.put("$c/users/steamuser/Documents/G", "a file")
        assertTrue("in the way" in reason(mapper().map("C:/Users/a/Documents/G/s")))
        vfs.mkdirs(RelPath.of("$c/users/steamuser/Documents/H/s"))
        assertTrue("in the way" in reason(mapper().map("C:/Users/a/Documents/H/s")))
    }

    @Test
    fun namesThatMatchSeveralEntriesIgnoringCaseAreSkipped() {
        // A case-sensitive bottle can hold "Ab" and "aB" side by side; neither is picked for "AB".
        val games = RelPath.of("$c/Games")
        vfs.mkdirs(games.child("Ab"))
        val twoCases = object : Vfs by vfs {
            override fun list(dir: RelPath): List<Entry> =
                if (dir == games) listOf(Entry(games.child("Ab"), true, 0, 0), Entry(games.child("aB"), true, 0, 0)) else vfs.list(dir)
        }
        val m = WinePathMapper(Bottle(twoCases, RelPath.of(c), "b1"), { null }, false)
        assertTrue("case" in reason(m.map("C:/Games/AB/s")))
        assertEquals(WineMapping.Mapped(games.child("Ab").child("s"), emptyList()), m.map("C:/Games/Ab/s"))
    }
}
