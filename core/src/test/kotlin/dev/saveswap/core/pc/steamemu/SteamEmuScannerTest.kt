package dev.saveswap.core.pc.steamemu

import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pc.bottles.BottleFinder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Steam-emulator roots of design §5.6 route B, plus the steam_api.ini style seen on the owner's PC. */
internal val DESIGN_ROOTS = listOf(
    "users/Public/Documents/Steam/CODEX",
    "users/Public/Documents/Steam/RUNE",
    "users/{user}/AppData/Roaming/Steam/CODEX",
    "users/{user}/AppData/Roaming/Goldberg SteamEmu Saves",
    "users/{user}/AppData/Roaming/GSE Saves",
    "users/Public/Documents/EMPRESS",
    "users/Public/Documents/CPY_SAVES",
    "users/{user}/AppData/Roaming/SmartSteamEmu",
    "users/Public/Documents/OnlineFix",
    "ProgramData/Steam/*",
)

class SteamEmuScannerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scanner = SteamEmuScanner(DESIGN_ROOTS)
    private val prefix = "files/usr/home/virtual_containers/3939"
    private val dc = "$prefix/drive_c"

    private fun put(rel: String, text: String = "x") = File(tmp.root, rel).apply { parentFile.mkdirs(); writeText(text) }

    private fun dir(rel: String) = File(tmp.root, rel).apply { mkdirs() }

    private fun link(rel: String, target: File) {
        File(tmp.root, rel).parentFile.mkdirs()
        Files.createSymbolicLink(File(tmp.root, rel).toPath(), target.toPath())
    }

    /** The GameHub Lite bottle under test, found the way the app finds it. */
    private fun bottle(): Bottle =
        BottleFinder.findGameHubBottles(LocalVfs(tmp.root), listOf(RelPath.of("files/usr/home/virtual_containers"))).single()

    @Test
    fun findsASaveUnderEveryKnownRoot() {
        val expected = mapOf(
            "users/Public/Documents/Steam/CODEX/1245620" to "users/Public/Documents/Steam/CODEX",
            "users/Public/Documents/Steam/RUNE/1091500" to "users/Public/Documents/Steam/RUNE",
            "users/steamuser/AppData/Roaming/Steam/CODEX/582010" to "users/{user}/AppData/Roaming/Steam/CODEX",
            "users/steamuser/AppData/Roaming/Goldberg SteamEmu Saves/367520" to "users/{user}/AppData/Roaming/Goldberg SteamEmu Saves",
            "users/steamuser/AppData/Roaming/GSE Saves/1145360" to "users/{user}/AppData/Roaming/GSE Saves",
            "users/Public/Documents/EMPRESS/1551360" to "users/Public/Documents/EMPRESS",
            "users/Public/Documents/CPY_SAVES/489830" to "users/Public/Documents/CPY_SAVES",
            "users/steamuser/AppData/Roaming/SmartSteamEmu/271590" to "users/{user}/AppData/Roaming/SmartSteamEmu",
            "users/Public/Documents/OnlineFix/1174180" to "users/Public/Documents/OnlineFix",
            "ProgramData/Steam/STEAMRIP/335300" to "ProgramData/Steam/*",
        )
        for (folder in expected.keys) {
            put("$dc/$folder/remote/save.dat", "12345").setLastModified(1_700_000_000_000L)
            put("$dc/$folder/achievements.ini", "1").setLastModified(1_600_000_000_000L)
        }
        put("$dc/users/steamuser/AppData/Roaming/GSE Saves/settings/configs.user.ini", "[user::general]\naccount_name=me\n")
        dir("$dc/users/Public/Documents/Steam/CODEX/0001")
        put("$dc/users/Public/Documents/Steam/CODEX/readme.txt")

        val scan = scanner.scan(bottle())

        assertEquals(expected.mapKeys { RelPath.of("$dc/${it.key}") }, scan.saves.associate { it.folder to it.root })
        for (save in scan.saves) {
            assertEquals(SaveOrigin.KNOWN_ROOT, save.origin)
            assertEquals(save.folder.name, save.appId)
            assertEquals(6L, save.sizeBytes)
            assertEquals(1_700_000_000_000L, save.lastModified)
        }
        assertEquals(emptySet(), scan.capsHit)
    }

    @Test
    fun followsPortableSaveSettingsAndReadsGameNames() {
        // gbe_fork: local_save_path relative to the dll folder (the one holding steam_settings).
        put("$dc/Games/Hades/x64/steam_settings/configs.user.ini", "[user::saves]\r\nlocal_save_path = ./GSE Portable\r\n")
        put("$dc/Games/Hades/x64/steam_settings/steam_appid.txt", "1145360\n")
        put("$dc/Games/Hades/x64/GSE Portable/1145360/remote/Profile1.sav", "abc")
        // gbe_fork: an absolute C:\ path, written the Windows way while Wine's folder is "users".
        put(
            "$dc/Games/Celeste/steam_settings/configs.user.ini",
            "[user::saves]\nlocal_save_path=C:\\Users\\steamuser\\Documents\\Celeste Saves\n",
        )
        put("$dc/users/steamuser/Documents/Celeste Saves/504230/remote/0.celeste", "abcd")
        // Original Goldberg: local_save.txt next to the dll names a folder beside it.
        put("$dc/Program Files (x86)/OldGame/local_save.txt", "saves\r\n")
        put("$dc/Program Files (x86)/OldGame/saves/220/remote/x.sav", "ab")
        // An empty local_save.txt keeps the saves in the dll folder itself.
        put("$dc/Games/Portal/local_save.txt", "")
        put("$dc/Games/Portal/400/remote/x.sav", "a")
        // A steam_settings that points off drive C: is skipped.
        put("$dc/Games/Elsewhere/steam_settings/configs.user.ini", "[user::saves]\nlocal_save_path=D:\\saves\n")
        // The steam_api.ini style of the owner's Dark Souls II release, and an OnlineFix ini.
        put(
            "$dc/Games/Dark Souls II/Game/steam_api.ini",
            "###\r\n### C:\\ProgramData\\Steam\\%UserName%\\%Appid%\\\r\n[Steam]\r\nAppId=335300\r\nM0=steam_api64.dll\r\n" +
                "DLC001=0000000000\r\n[Settings]\r\nUserName=STEAMRIP\r\n",
        )
        put("$dc/Games/Phasmo/OnlineFix.ini", "[Main]\nRealAppId=739630\nFakeAppId=480\n")
        put("$dc/Games/Octopath/Engine/Binaries/ThirdParty/Steamworks/Steamv139/Win64/steam_emu.ini", "[Settings]\nAppId=921570\n")

        val scan = scanner.scan(bottle())

        assertEquals(
            mapOf(
                "$dc/Games/Hades/x64/GSE Portable/1145360" to "Games/Hades/x64/GSE Portable",
                "$dc/users/steamuser/Documents/Celeste Saves/504230" to "users/{user}/Documents/Celeste Saves",
                "$dc/Program Files (x86)/OldGame/saves/220" to "Program Files (x86)/OldGame/saves",
                "$dc/Games/Portal/400" to "Games/Portal",
            ),
            scan.saves.associate { it.folder.value to it.root },
        )
        assertTrue(scan.saves.all { it.origin == SaveOrigin.PORTABLE })
        assertEquals(
            mapOf("1145360" to "Hades", "335300" to "Dark Souls II", "739630" to "Phasmo", "921570" to "Octopath"),
            scan.games.associate { it.appId to it.name },
        )
        assertEquals("Dark Souls II", SteamEmuNames.nameFor(bottle(), "335300"))
        assertEquals("Hades", SteamEmuNames.nameFor(bottle(), "1145360"))
        assertNull(SteamEmuNames.nameFor(bottle(), "42"))
    }

    @Test
    fun reportsDigitFoldersOutsideKnownRootsAsUnknown() {
        val emu = "$dc/users/steamuser/AppData/Roaming/MysteryEmu"
        put("$emu/123456/save.dat", "1234")
        put("$emu/7654321/deep/er/save.dat", "1")
        dir("$emu/654321/empty")
        put("$emu/999/save.dat")
        put("$emu/123456789/save.dat")
        put("$emu/012345/save.dat")
        put("$dc/users/steamuser/Documents/My Games/Foo/76561198000000000/save")
        put("$dc/ProgramData/Other/555555/save.dat")
        put("$dc/users/steamuser/AppData/Roaming/GSE Saves/1145360/remote/known.sav")

        val saves = scanner.scan(bottle()).saves

        val unknown = saves.filter { it.origin == SaveOrigin.UNKNOWN }
        assertEquals(listOf("123456", "7654321"), unknown.map { it.appId }.sorted())
        assertEquals(setOf("users/{user}/AppData/Roaming/MysteryEmu"), unknown.map { it.root }.toSet())
        assertEquals(4L, unknown.single { it.appId == "123456" }.sizeBytes)
        assertEquals(SaveOrigin.KNOWN_ROOT, saves.single { it.appId == "1145360" }.origin)
    }

    @Test
    fun neverFollowsLinks() {
        val outside = tmp.newFolder("outside")
        File(outside, "users/Public/Documents/Steam/CODEX/777777").mkdirs()
        File(outside, "users/Public/Documents/Steam/CODEX/777777/x").writeText("x")
        File(outside, "Games/Evil/steam_settings").mkdirs()
        File(outside, "Games/Evil/steam_settings/configs.user.ini").writeText("[user::saves]\nlocal_save_path=./s\n")
        File(outside, "Games/Evil/steam_appid.txt").writeText("888888")
        File(outside, "Games/Evil/s/888888").mkdirs()
        File(outside, "Games/Evil/s/888888/x").writeText("x")
        dir("$dc/users/steamuser")
        link("$prefix/dosdevices/z:", outside) // Wine's z: is the whole file system
        link("$prefix/dosdevices/c:", File(tmp.root, dc))
        link("$dc/Games/Linked", File(outside, "Games"))
        link("$dc/users/Public", File(outside, "users/Public"))
        link("$dc/users/steamuser/AppData", File(outside, "users"))

        val scan = scanner.scan(bottle())

        assertEquals(emptyList(), scan.saves)
        assertEquals(emptyList(), scan.games)
        assertTrue(scan.notes.any { "Games/Linked" in it }, scan.notes.toString())
        assertTrue(scan.notes.any { "users/Public" in it }, scan.notes.toString())
    }

    @Test
    fun capsStopTheScanAndAreReported() {
        for (i in 1..5) put("$dc/users/steamuser/AppData/Roaming/GSE Saves/${1000 + i}/remote/a/b/c/save.dat")
        put("$dc/Games/A/B/C/D/E/F/steam_appid.txt", "1145360")

        val full = scanner.scan(bottle())
        assertEquals(emptySet(), full.capsHit)
        assertEquals(5, full.saves.size)
        assertEquals(listOf("F"), full.games.map { it.name })

        assertTrue(ScanCap.FOLDERS in scanner.scan(bottle(), ScanLimits(maxFolders = 3)).capsHit)
        assertTrue(ScanCap.ENTRIES in scanner.scan(bottle(), ScanLimits(maxEntries = 4)).capsHit)
        val shallow = scanner.scan(bottle(), ScanLimits(maxDepth = 2))
        assertTrue(ScanCap.DEPTH in shallow.capsHit)
        assertEquals(5, shallow.saves.size)
        assertEquals(emptyList(), shallow.games)

        // F is 7 folders below drive_c: listed at maxDepth 7, not at 6.
        val exact = scanner.scan(bottle(), ScanLimits(maxDepth = 7))
        assertEquals(listOf("F"), exact.games.map { it.name })
        assertEquals(emptySet(), exact.capsHit)
        val oneShort = scanner.scan(bottle(), ScanLimits(maxDepth = 6))
        assertEquals(emptyList(), oneShort.games)
        assertEquals(setOf(ScanCap.DEPTH), oneShort.capsHit)
    }

    @Test
    fun anUnlistableUsersFolderDoesNotStopTheScan() {
        put("$dc/users/Public/Documents/Steam/CODEX/1245620/remote/a.sav")
        dir("$dc/users/bad\\name") // a name a RelPath can't carry, so drive_c/users can't be listed

        val scan = scanner.scan(bottle())

        assertEquals(listOf("1245620"), scan.saves.map { it.appId })
        assertTrue(scan.notes.any { "Can't list" in it }, scan.notes.toString())
    }

    @Test
    fun mapsWindowsPathsLexicallyIntoDriveC() {
        val driveC = RelPath.of("b/drive_c")
        fun map(raw: String) = windowsPathUnderDriveC(raw, driveC.child("Games").child("Hades"), driveC)

        assertEquals(listOf("users", "steamuser", "Saves"), map("C:\\users\\steamuser\\Saves"))
        assertEquals(listOf("Saves"), map("c:/Saves/"))
        assertEquals(listOf("Saves"), map("\\Saves"))
        assertEquals(listOf("Games", "Hades", "x64", "s"), map(".\\x64\\.\\s"))
        assertEquals(listOf("Games", "s"), map("..\\s"))
        assertEquals(emptyList(), map("..\\..\\..\\..\\..")) // never above the drive root
        for (raw in listOf("", "  ", "D:\\saves", "\\\\server\\share\\saves", "//server/share", "C:saves", "C:")) {
            assertNull(map(raw), raw)
        }
    }

    @Test
    fun scansAWinlatorBottleWithItsOwnUser() {
        val dcw = "files/imagefs/home/xuser-1/.wine/drive_c"
        put("$dcw/users/xuser/AppData/Roaming/GSE Saves/1145360/remote/Profile1.sav", "abc")
        dir("$dcw/users/Public/Documents")
        val bottle = BottleFinder.findWinlatorBottles(LocalVfs(tmp.root), RelPath.of("files/imagefs/home")).single()

        val save = scanner.scan(bottle).saves.single()

        assertEquals(RelPath.of("$dcw/users/xuser/AppData/Roaming/GSE Saves/1145360"), save.folder)
        assertEquals("users/{user}/AppData/Roaming/GSE Saves", save.root)
        assertEquals(3L, save.sizeBytes)
    }
}
