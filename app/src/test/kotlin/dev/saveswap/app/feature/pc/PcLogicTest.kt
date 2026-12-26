package dev.saveswap.app.feature.pc

import dev.saveswap.app.ui.Format
import dev.saveswap.core.catalog.Catalog
import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.isDirectory
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pc.ludusavi.LudusaviFile
import dev.saveswap.core.pc.ludusavi.LudusaviFullBackup
import dev.saveswap.core.pc.ludusavi.LudusaviGame
import dev.saveswap.core.pc.ludusavi.LudusaviMappedFile
import dev.saveswap.core.pc.ludusavi.LudusaviMapping
import dev.saveswap.core.pc.ludusavi.LudusaviRegistry
import dev.saveswap.core.pc.ludusavi.LudusaviRestorePlan
import dev.saveswap.core.pc.ludusavi.LudusaviSkipped
import dev.saveswap.core.pc.steamemu.SaveOrigin
import dev.saveswap.core.pc.steamemu.ScanCap
import dev.saveswap.core.pc.steamemu.SteamEmuGame
import dev.saveswap.core.pc.steamemu.SteamEmuSave
import dev.saveswap.core.pc.steamemu.SteamEmuScan
import dev.saveswap.core.pc.steamemu.SteamEmuSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/** The PC screens' pure logic: bottle finding and labels, save rows, notices, and the Ludusavi and Steam-emulator helpers. */
class PcLogicTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val catalog = Catalog.bundled()
    private val gameHub = catalog.emulators.first { it.id == "gamehub-lite" }.bottles!!
    private val winlator = catalog.emulators.first { it.id == "winlator-cmod" }.bottles!!
    private val roots = catalog.steamEmulatorRoots

    private fun dirs(vararg paths: String) = paths.forEach { File(tmp.root, it).mkdirs() }

    private fun save(appId: String, folder: String, root: String, origin: SaveOrigin = SaveOrigin.KNOWN_ROOT, at: Long = 1_000L) =
        SteamEmuSave(appId, RelPath.of(folder), root, 49_152, at, origin)

    @Test
    fun findsGameHubBottlesInBothContainerFolders() {
        dirs(
            "files/usr/home/virtual_containers/3939/drive_c/users/steamuser",
            "files/usr/home/virtual_containers/4127/drive_c",
            "files/usr/home/virtual_containers/empty",
            "files/usr/home/containers/1/drive_c",
        )
        val bottles = findBottles(LocalVfs(tmp.root), gameHub)
        assertEquals(listOf("3939", "4127", "1"), bottles.map { it.label })
        assertEquals("files/usr/home/virtual_containers/3939/drive_c", bottles[0].driveC.value)
        assertEquals("files/usr/home/virtual_containers/3939", bottleFolder(bottles[0], gameHub).value)
    }

    @Test
    fun findsWinlatorBottlesNamedByTheirContainerFile() {
        dirs("files/imagefs/home/xuser-1/.wine/drive_c", "files/imagefs/home/xuser-2/.wine/drive_c")
        File(tmp.root, "files/imagefs/home/xuser-1/.container").writeText("""{"name":"Hollow Knight"}""")
        val bottles = findBottles(LocalVfs(tmp.root), winlator)
        assertEquals(listOf("Hollow Knight", "Container 2"), bottles.map { it.label })
        assertEquals("xuser-1", bottleFolder(bottles[0], winlator).name)
    }

    @Test
    fun findsNoBottlesWhenTheAppNeverMadeOne() {
        assertEquals(emptyList<Bottle>(), findBottles(LocalVfs(tmp.root), gameHub))
    }

    @Test
    fun saysWhereItLooked() {
        assertEquals(
            listOf("/data/gamehub/files/usr/home/virtual_containers", "/data/gamehub/files/usr/home/containers"),
            lookedIn(listOf("/data/gamehub/"), gameHub),
        )
        assertEquals(listOf("Winlator/files/imagefs/home"), lookedIn(listOf("Winlator"), winlator))
    }

    @Test
    fun labelsABottleByNicknameThenGameThenItsOwnName() {
        val scan = SteamEmuScan(emptyList(), listOf(SteamEmuGame("1245620", RelPath.of("c/Games/ER"), "Elden Ring")), emptySet(), emptyList())
        assertEquals("My bottle", bottleLabel(gameHub, scan, "My bottle", "3939"))
        assertEquals("Elden Ring", bottleLabel(gameHub, scan, " ", "3939"))
        assertEquals("3939", bottleLabel(gameHub, scan.copy(games = listOf(SteamEmuGame("1", RelPath.of("c/x"), " "))), "", "3939"))
        assertEquals("3939", bottleLabel(gameHub, null, null, "3939"))
        assertNull(containerGames(gameHub, scan))
        val bottle = Bottle(LocalVfs(tmp.root), RelPath.of("files/usr/home/virtual_containers/3939/drive_c"), "3939")
        assertEquals("gamehub-lite@gamehub.lite/bottle/files/usr/home/virtual_containers/3939/drive_c", bottleNicknameKey("gamehub-lite@gamehub.lite", bottle))
    }

    @Test
    fun labelsAContainerByItsNameAndListsItsGames() {
        val games = listOf(
            SteamEmuGame("1245620", RelPath.of("c/Games/ER"), "ELDEN RING"),
            SteamEmuGame("335300", RelPath.of("c/Games/DS2"), "DARK SOULS II"),
            SteamEmuGame("335300", RelPath.of("c/Games/DS2 copy"), "DARK SOULS II"),
        )
        val saves = listOf(save("1245620", "c/users/Public/Documents/Steam/CODEX/1245620", "users/Public/Documents/Steam/CODEX"))
        val scan = SteamEmuScan(saves, games, emptySet(), emptyList())
        // A Winlator container holds several games: the first game found would mislabel it.
        assertEquals("Main", bottleLabel(winlator, scan, null, "Main"))
        assertEquals("My games", bottleLabel(winlator, scan, "My games", "Main"))
        assertEquals("DARK SOULS II, ELDEN RING", containerGames(winlator, scan))
        assertNull(containerGames(winlator, scan.copy(games = emptyList())))
        assertNull(containerGames(winlator, null))
    }

    @Test
    fun findsTheGameInsideFromItsSavesFirst() {
        val games = listOf(SteamEmuGame("374320", RelPath.of("c/Games/DS3"), "DARK SOULS III"), SteamEmuGame("1245620", RelPath.of("c/Games/ER"), "ELDEN RING"))
        val saves = listOf(save("1245620", "c/users/Public/Documents/Steam/CODEX/1245620", "users/Public/Documents/Steam/CODEX"))
        assertEquals("ELDEN RING", foundGame(SteamEmuScan(saves, games, emptySet(), emptyList())))
        assertEquals("DARK SOULS III", foundGame(SteamEmuScan(emptyList(), games, emptySet(), emptyList())))
        assertNull(foundGame(SteamEmuScan(saves, emptyList(), emptySet(), emptyList())))
        assertNull(foundGame(null))
    }

    @Test
    fun rowsNameTheEmulatorAndAddTheFolderOnlyToTellSavesApart() {
        val driveC = RelPath.of("c/drive_c")
        val scan = SteamEmuScan(
            listOf(
                save("1145360", "c/drive_c/users/steamuser/Saved Games/1145360", "users/{user}/Saved Games", SaveOrigin.UNKNOWN),
                save("1245620", "c/drive_c/users/Public/Documents/Steam/CODEX/1245620", "users/Public/Documents/Steam/CODEX"),
                save("1245620", "c/drive_c/users/steamuser/AppData/Roaming/Steam/CODEX/1245620", "users/{user}/AppData/Roaming/Steam/CODEX"),
                save("1245620", "c/drive_c/users/steamuser/AppData/Roaming/GSE Saves/1245620", "users/{user}/AppData/Roaming/GSE Saves", at = 0L),
                save("400", "c/drive_c/Games/Portal/400", "Games/Portal", SaveOrigin.PORTABLE),
            ),
            listOf(SteamEmuGame("1245620", RelPath.of("c/drive_c/Games/ER"), "ELDEN RING")),
            emptySet(),
            emptyList(),
        )
        val rows = saveRows(scan, driveC, roots)
        // Named games A to Z, then the games no folder names, by app ID as a number.
        assertEquals(listOf("ELDEN RING", "ELDEN RING", "ELDEN RING", "Unknown game", "Unknown game"), rows.map { it.name })
        assertEquals(listOf("1245620", "1245620", "1245620", "400", "1145360"), rows.map { it.appId })
        assertEquals(listOf(false, false, false, false, true), rows.map { it.unknown })
        assertEquals(
            listOf(
                "CODEX · drive_c/users/Public/Documents/Steam/CODEX/1245620",
                "CODEX · drive_c/users/steamuser/AppData/Roaming/Steam/CODEX/1245620",
                "GSE (gbe_fork)",
                "Game folder",
                null,
            ),
            rows.map { it.where },
        )
        assertEquals(Format.size(49_152), rows[0].size)
        assertEquals(Format.date(1_000L), rows[0].changed)
        assertEquals("–", rows[2].changed)
    }

    @Test
    fun unknownSavesOfOneGameShowTheirFolders() {
        val scan = SteamEmuScan(
            listOf(
                save("1145360", "c/drive_c/users/steamuser/EmuA/1145360", "users/{user}/EmuA", SaveOrigin.UNKNOWN),
                save("1145360", "c/drive_c/users/steamuser/EmuB/1145360", "users/{user}/EmuB", SaveOrigin.UNKNOWN),
            ),
            emptyList(),
            emptySet(),
            emptyList(),
        )
        val rows = saveRows(scan, RelPath.of("c/drive_c"), roots)
        assertEquals(listOf("drive_c/users/steamuser/EmuA/1145360", "drive_c/users/steamuser/EmuB/1145360"), rows.map { it.where })
        assertTrue(rows.all { it.unknown })
    }

    @Test
    fun countsSavesAndTheirNewestChange() {
        val scan = SteamEmuScan(listOf(save("1", "a/1", "r", at = 5_000L), save("2", "a/2", "r", at = 9_000L)), emptyList(), emptySet(), emptyList())
        assertEquals("…", savesMeta(null, failed = false))
        assertEquals("?", savesMeta(null, failed = true))
        assertEquals("2 saves", savesMeta(scan, failed = false))
        assertEquals("2+ saves", savesMeta(scan.copy(capsHit = setOf(ScanCap.FOLDERS)), failed = false))
        assertEquals(Format.date(9_000L), lastChange(scan, failed = false))
        assertEquals("–", lastChange(scan.copy(saves = emptyList()), failed = false))
        assertEquals("…", lastChange(null, failed = false))
    }

    @Test
    fun noticesWhatTheScanDidNotSee() {
        val driveC = RelPath.of("c/drive_c")
        val clean = SteamEmuScan(emptyList(), emptyList(), emptySet(), emptyList())
        assertNull(scanNotice(clean, driveC))
        val notes = (1..6).map { "c/drive_c/users/link$it is a link; not followed" }
        val (title, body) = scanNotice(clean.copy(capsHit = setOf(ScanCap.DEPTH), notes = notes), driveC)!!
        assertEquals("SaveSwap stopped looking early", title)
        val lines = body.lines()
        assertTrue(lines[0].startsWith("Some folders sit deeper"))
        assertEquals("drive_c/users/link1 is a link; not followed", lines[1])
        assertEquals("And 2 more.", lines.last())
        assertEquals("SaveSwap skipped some folders", scanNotice(clean.copy(notes = notes.take(1)), driveC)!!.first)
    }

    @Test
    fun limitsNicknames() {
        assertNull(nicknameProblem(""))
        assertNull(nicknameProblem("x".repeat(MAX_NICKNAME)))
        assertEquals("Keep it to 40 characters", nicknameProblem("x".repeat(MAX_NICKNAME + 1)))
    }

    @Test
    fun describesALudusaviBackup() {
        val time = "2026-12-24T21:03:07.123456789Z"
        val millis = Instant.parse(time).toEpochMilli()
        assertEquals(millis, ludusaviMillis(time))
        assertNull(ludusaviMillis("yesterday"))
        assertEquals("Ludusavi backup ${Format.dateTime(millis)} · 3 files", ludusaviDetail(time, 3))
        assertEquals("Ludusavi backup · 1 file", ludusaviDetail(null, 1))

        val vfs = LocalVfs(tmp.root)
        val broken = LudusaviGame(vfs, RelPath.of("backup/Hades"), null, "mapping.yaml has no name")
        assertEquals("Hades", ludusaviName(broken, "backup.zip"))
        assertEquals(ChoiceRow("backup/Hades", "Hades", null, problem = "mapping.yaml has no name"), ludusaviRow(broken, "backup.zip"))
        val full = LudusaviFullBackup(".", time, mapOf("C:/Users/player/AppData/Roaming/EldenRing/ER0000.sl2" to LudusaviFile("ab12", 10)), LudusaviRegistry(null), emptyList())
        val game = LudusaviGame(vfs, RelPath.of("backup/ELDEN RING"), LudusaviMapping("ELDEN RING", mapOf("drive-C" to "C:"), listOf(full)), null)
        assertEquals("ELDEN RING", ludusaviName(game, "backup.zip"))
        // The numbers go in columns: the newest backup's day, then its file count.
        assertEquals(
            ChoiceRow("backup/ELDEN RING", "ELDEN RING", null, meta = listOf(Format.date(millis), "1 file")),
            ludusaviRow(game, "backup.zip"),
        )
        assertEquals(listOf("?", "1 file"), ludusaviRow(game.copy(mapping = game.mapping!!.copy(backups = listOf(full.copy(time = null)))), "x").meta)
        assertEquals("This backup has no files", ludusaviRow(game.copy(mapping = game.mapping!!.copy(backups = emptyList())), "x").problem)
    }

    @Test
    fun replacesTheOnlyMatchingSaveOrAsks() {
        val codex = "users/Public/Documents/Steam/CODEX"
        val rld = "ProgramData/Steam/*"
        val pick = SteamEmuSource("1245620", RelPath.of("CODEX/1245620"), codex, 3, 49_152)
        val inCodex = save("1245620", "c/drive_c/$codex/1245620", codex)
        val inGse = save("1245620", "c/drive_c/users/steamuser/AppData/Roaming/GSE Saves/1245620", "users/{user}/AppData/Roaming/GSE Saves")
        val other = save("374320", "c/drive_c/$codex/374320", codex)
        // The only save of the game is replaced, whatever root it is under.
        assertEquals(inGse, replaceMatch(listOf(inGse, other), pick))
        // Several: the one under the PC's own root.
        assertEquals(inCodex, replaceMatch(listOf(inGse, inCodex, other), pick))
        // Several and none under the PC's root, or two under one wildcard root: the user chooses.
        assertNull(replaceMatch(listOf(inGse, inCodex), pick.copy(rootPattern = null)))
        val players = listOf(save("1245620", "c/drive_c/ProgramData/Steam/A/1245620", rld), save("1245620", "c/drive_c/ProgramData/Steam/B/1245620", rld))
        assertNull(replaceMatch(players, pick.copy(rootPattern = rld)))
        // None: an add.
        assertNull(replaceMatch(listOf(other), pick))
    }

    @Test
    fun listsEveryMappedAndSkippedFileOnTheTicket() {
        val vfs = LocalVfs(tmp.root)
        val driveC = RelPath.of("c/drive_c")
        val target = Target(vfs, "gamehub-lite", UnitKind.FOLDER, driveC, exists = true, gameKey = "ELDEN RING", backupScope = BackupScope.TOUCHED_FILES)
        val plan = LudusaviRestorePlan(
            WritePlan(target, emptyList(), emptyList(), emptyList(), emptyList(), needsSecondConfirm = false),
            listOf(LudusaviMappedFile("C:/Users/player/AppData/Roaming/EldenRing/ER0000.sl2", RelPath.of("c/drive_c/users/steamuser/AppData/Roaming/EldenRing/ER0000.sl2"), 10, "ab12")),
            listOf(LudusaviSkipped("HKEY_CURRENT_USER/Software/FromSoftware", "registry data isn't restored")),
        )
        assertEquals(
            listOf(
                "C:/Users/player/AppData/Roaming/EldenRing/ER0000.sl2 → drive_c/users/steamuser/AppData/Roaming/EldenRing/ER0000.sl2",
                "Skipped: HKEY_CURRENT_USER/Software/FromSoftware (registry data isn't restored)",
            ),
            restoreLines(plan, driveC),
        )
    }

    @Test
    fun showsCatalogRootsAsWindowsPaths() {
        assertEquals("C:\\Users\\<you>\\AppData\\Roaming\\GSE Saves", windowsPath("users/{user}/AppData/Roaming/GSE Saves"))
        assertEquals("C:\\ProgramData\\Steam\\<name>", windowsPath("ProgramData/Steam/*"))
        assertEquals("C:\\Users\\Public\\Documents\\Steam\\CODEX\\<app ID>", steamPcHints(roots).first { it.first == "CODEX" }.second)
        val source = SteamEmuSource("1245620", RelPath.of("CODEX/1245620"), "users/Public/Documents/Steam/CODEX", 3, 49_152)
        assertEquals("CODEX save for app 1245620 · 3 files · ${Format.size(49_152)}", importDetail(source, roots))
        assertEquals("Steam-emulator save for app 1245620 · 1 file · ${Format.size(1)}", importDetail(source.copy(rootPattern = null, fileCount = 1, totalBytes = 1), roots))
    }

    @Test
    fun offersRootsForANewSaveBestFirst() {
        dirs(
            "c/drive_c/users/steamuser/AppData/Roaming/GSE Saves",
            "c/drive_c/users/Public/Documents/Steam/CODEX/1245620",
            "c/drive_c/ProgramData/Steam/Player",
        )
        val vfs = LocalVfs(tmp.root)
        val bottle = Bottle(vfs, RelPath.of("c/drive_c"), "3939")
        assertEquals(RelPath.of("c/drive_c/users/steamuser/AppData/Roaming/GSE Saves"), resolveRoot("users/{user}/AppData/Roaming/GSE Saves", bottle, "steamuser"))
        assertNull(resolveRoot("ProgramData/Steam/*", bottle, "steamuser"))

        val scan = SteamEmuScan(
            listOf(save("1245620", "c/drive_c/users/Public/Documents/Steam/CODEX/1245620", "users/Public/Documents/Steam/CODEX")),
            emptyList(),
            emptySet(),
            emptyList(),
        )
        val choices = rootChoices(bottle, "steamuser", roots, scan, "users/Public/Documents/EMPRESS") { vfs.isDirectory(it) }
        assertEquals(
            listOf(
                RootChoice(RelPath.of("c/drive_c/users/Public/Documents/EMPRESS"), "EMPRESS", exists = false, fromPc = true),
                RootChoice(RelPath.of("c/drive_c/users/Public/Documents/Steam/CODEX"), "CODEX", exists = true, fromPc = false),
                RootChoice(RelPath.of("c/drive_c/users/steamuser/AppData/Roaming/GSE Saves"), "GSE (gbe_fork)", exists = true, fromPc = false),
            ),
            choices,
        )
        // The PC's own root, when the bottle has it too, is listed once.
        val same = rootChoices(bottle, "steamuser", roots, scan, "users/Public/Documents/Steam/CODEX") { vfs.isDirectory(it) }
        assertEquals(listOf(true, false), same.map { it.fromPc })
        assertTrue(same.first().exists)
    }
}
