package dev.saveswap.app.feature.home

import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.access.Status
import dev.saveswap.core.catalog.RouteKind
import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pipeline.BackupInfo
import dev.saveswap.core.pipeline.BackupManifest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale

/** What a row click does, the count column, the newest-backup stub and the words of the access dialogs. */
class HomeLogicTest {
    private val locale = Locale.getDefault()

    @Before
    fun englishDates() = Locale.setDefault(Locale.US)

    @After
    fun restoreLocale() = Locale.setDefault(locale)

    @Test
    fun readyRowsOpenTheirScreen() {
        assertEquals(RowAction.OPEN_EMULATOR, rowAction(Status.READY, RouteKind.PROVIDER, isPc = false, allFiles = false))
        assertEquals(RowAction.OPEN_EMULATOR, rowAction(Status.READY, RouteKind.SHIZUKU, isPc = false, allFiles = true))
        assertEquals(RowAction.OPEN_PC_APP, rowAction(Status.READY, RouteKind.PROVIDER, isPc = true, allFiles = false))
    }

    @Test
    fun tapToAllowOpensThePickerOrAllFilesAccess() {
        assertEquals(RowAction.PICK_PROVIDER, rowAction(Status.TAP_TO_ALLOW, RouteKind.PROVIDER, isPc = false, allFiles = false))
        assertEquals(RowAction.PICK_PROVIDER, rowAction(Status.TAP_TO_ALLOW, RouteKind.PROVIDER, isPc = true, allFiles = true))
        assertEquals(RowAction.ALL_FILES_SETTINGS, rowAction(Status.TAP_TO_ALLOW, RouteKind.ALL_FILES, isPc = false, allFiles = false))
        assertEquals(RowAction.PICK_FOLDER, rowAction(Status.TAP_TO_ALLOW, RouteKind.ALL_FILES, isPc = false, allFiles = true))
    }

    @Test
    fun blockedRowsExplain() {
        assertEquals(RowAction.SHIZUKU_HELP, rowAction(Status.NEEDS_SHIZUKU, RouteKind.SHIZUKU, isPc = false, allFiles = true))
        assertEquals(RowAction.EXPLAIN, rowAction(Status.LOCKED, RouteKind.LOCKED, isPc = true, allFiles = true))
        assertEquals(RowAction.EXPLAIN, rowAction(Status.NOT_SUPPORTED, RouteKind.NOT_SUPPORTED, isPc = false, allFiles = true))
        assertEquals(RowAction.EXPLAIN, rowAction(Status.TAP_TO_ALLOW, null, isPc = false, allFiles = true))
    }

    @Test
    fun countShowsOnlyForReadyEmulators() {
        assertEquals("14 saves", countText(Status.READY, isPc = false, count = 14))
        assertEquals("1 save", countText(Status.READY, isPc = false, count = 1))
        assertEquals("0 saves", countText(Status.READY, isPc = false, count = 0))
        assertEquals("", countText(Status.READY, isPc = false, count = null))
        assertEquals("", countText(Status.READY, isPc = true, count = 3))
        assertEquals("", countText(Status.TAP_TO_ALLOW, isPc = false, count = 14))
        assertEquals("", countText(Status.LOCKED, isPc = false, count = 2))
    }

    @Test
    fun recountsNeverGoThroughAProvider() {
        assertTrue(countsInBackground(Status.READY, RouteKind.ALL_FILES, isPc = false))
        assertTrue(countsInBackground(Status.READY, RouteKind.SHIZUKU, isPc = false))
        assertFalse(countsInBackground(Status.READY, RouteKind.PROVIDER, isPc = false))
        assertFalse(countsInBackground(Status.READY, RouteKind.ALL_FILES, isPc = true))
        assertFalse(countsInBackground(Status.NEEDS_SHIZUKU, RouteKind.SHIZUKU, isPc = false))
        assertFalse(countsInBackground(Status.READY, null, isPc = false))
    }

    @Test
    fun stubNamesTheEmulatorAndTheGame() {
        val backup = backup(manifest("eden", "0100F2C0115B6000"))
        assertEquals("eden/0100F2C0115B6000", nicknameKey(backup))
        val stub = stubOf(backup, "Eden", "Zelda: TotK")
        assertEquals("Eden · Zelda: TotK", stub.detail)
        assertEquals("21:14", stub.serial)
        assertEquals("Dec 25, 2026", stub.date)
        assertEquals("BACKUP", stub.stamp)
        assertEquals("Eden · 0100F2C0115B6000", stubOf(backup, "Eden", null).detail)
        // An emulator that is no longer installed goes by the key its backups were filed under.
        assertEquals("eden · 0100F2C0115B6000", stubOf(backup, null, null).detail)
    }

    @Test
    fun aBackupWithoutAManifestStillMakesAStub() {
        val file = File("/storage/emulated/0/SaveSwap/Backups/eden/save-1a2b3c4d/copied.zip")
        val backup = BackupInfo(file, "Backups/eden/save-1a2b3c4d/copied.zip", "eden", "save-1a2b3c4d", null, "unreadable")
        assertNull(nicknameKey(backup))
        val stub = stubOf(backup, null, null)
        assertEquals("eden · save-1a2b3c4d", stub.detail)
        assertNull(stub.serial)
        assertNull(stub.date)
    }

    @Test
    fun aBackupWithoutAGameKeyHasNoNickname() {
        val backup = backup(manifest("melonds", null))
        assertNull(nicknameKey(backup))
        assertEquals("melonDS · Pokemon-1a2b3c4d", stubOf(backup, "melonDS", null).detail)
    }

    @Test
    fun explanationsCarryTheCatalogWorkaround() {
        val workaround = "Run save-sensitive games in GameHub Lite / BannerHub instead."
        assertEquals("GameHub is locked" to workaround, explainText("GameHub", Status.LOCKED, workaround))
        assertEquals("Kenji-NX isn't supported yet", explainText("Kenji-NX", Status.NOT_SUPPORTED, "Not supported yet.").first)
        assertEquals("SaveSwap knows no way into Kenji-NX's saves.", explainText("Kenji-NX", Status.NOT_SUPPORTED, null).second)
    }

    @Test
    fun theFolderPickerSaysWhichFolder() {
        val text = "Pick the user folder you chose in Azahar: the one that holds the sdmc folder."
        assertEquals(text, pickFolderText("Azahar", text))
        assertEquals(
            "SaveSwap didn't find Citra MMJ's folder on this Thor. Pick the folder Citra MMJ keeps its data in.",
            pickFolderText("Citra MMJ", null),
        )
    }

    @Test
    fun everyShizukuStateHasALabelAndANextStep() {
        assertEquals("Waiting for your OK", shizukuLabel(ShizukuAccess.State.NO_PERMISSION))
        assertEquals("Not installed", shizukuLabel(ShizukuAccess.State.NOT_INSTALLED))
        ShizukuAccess.State.entries.forEach { assertTrue(shizukuStep(it).endsWith(".")) }
        val why = shizukuWhy("NetherSX2", ShizukuAccess.State.NOT_INSTALLED)
        assertTrue(why.startsWith("NetherSX2 keeps its saves in Android/data"))
        assertTrue(why.endsWith("Install Shizuku, start it with Wireless debugging, then come back to SaveSwap."))
    }

    private fun manifest(emulatorId: String, gameKey: String?) = BackupManifest(
        formatVersion = 1,
        emulatorId = emulatorId,
        unitPath = "nand/user/save/0000000000000000/0100F2C0115B6000",
        kind = UnitKind.FOLDER,
        scope = BackupScope.WHOLE_UNIT,
        existed = true,
        gameKey = gameKey,
        time = "2026-12-25T21:14:03+01:00",
        sourceName = "0100F2C0115B6000.zip",
        files = emptyList(),
        folders = emptyList(),
        createdFiles = emptyList(),
        createdFolders = emptyList(),
    )

    private fun backup(manifest: BackupManifest): BackupInfo {
        val unit = if (manifest.gameKey != null) "${manifest.gameKey}-1a2b3c4d" else "Pokemon-1a2b3c4d"
        val path = "Backups/${manifest.emulatorId}/$unit/2026-12-25_21-14-03.zip"
        return BackupInfo(File("/storage/emulated/0/SaveSwap/$path"), path, manifest.emulatorId, unit, manifest, null)
    }
}
