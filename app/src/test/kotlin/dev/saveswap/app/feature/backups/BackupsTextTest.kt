package dev.saveswap.app.feature.backups

import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.EdenProfile
import dev.saveswap.core.pipeline.BackupInfo
import dev.saveswap.core.pipeline.BackupManifest
import dev.saveswap.core.pipeline.HistoryAction
import dev.saveswap.core.pipeline.HistoryEntry
import dev.saveswap.core.pipeline.Outcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.TimeZone

/** What the Backups screens say about each backup, and when Restore is allowed. */
class BackupsTextTest {
    private val locale = Locale.getDefault()
    private val timeZone = TimeZone.getDefault()

    @Before
    fun fixed() {
        Locale.setDefault(Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun restore() {
        Locale.setDefault(locale)
        TimeZone.setDefault(timeZone)
    }

    private fun manifest(
        gameKey: String? = "0100F2C0115B6000",
        unitPath: String = "nand/user/save/0000000000000000/A/0100F2C0115B6000",
        time: String = "2026-12-25T21:14:03+01:00",
        existed: Boolean = true,
        scope: BackupScope = BackupScope.WHOLE_UNIT,
        source: String? = "save.zip",
    ) = BackupManifest(1, EDEN, unitPath, UnitKind.FOLDER, scope, existed, gameKey, time, source, emptyList(), emptyList(), emptyList(), emptyList())

    private fun info(manifest: BackupManifest?, name: String = "2026-12-25_21-14-03.zip", folder: String = "eden_dev.eden.eden_emulator") =
        BackupInfo(File("/sdcard/SaveSwap/Backups/$folder/unit-1/$name"), "Backups/$folder/unit-1/$name", folder, "unit-1", manifest, "Bad zip".takeIf { manifest == null })

    private fun listed(info: BackupInfo, game: String = "Zelda") = Listed(info, "Eden", game, 13_002_342, takenAt(info, ZoneOffset.UTC) { 0L })

    private fun history(action: HistoryAction, source: String?, result: Outcome = Outcome.APPLIED) =
        HistoryEntry("1", "2026-12-25T21:14:03+01:00", action, EDEN, "save", "unit-1", UnitKind.FOLDER, null, source, null, result)

    @Test
    fun groupHeadingsTellBuildsApart() {
        val names = emulatorNames(
            listOf(EDEN, "$EDEN.nightly", "duckstation", "mystery@x.y"),
            installed = mapOf(EDEN to "Eden"),
            catalog = mapOf("eden" to "Eden", "duckstation" to "DuckStation"),
        )
        assertEquals(
            mapOf(
                EDEN to "Eden · dev.eden.eden_emulator",
                "$EDEN.nightly" to "Eden · dev.eden.eden_emulator.nightly",
                "duckstation" to "DuckStation",
                "mystery@x.y" to "mystery@x.y",
            ),
            names,
        )
        assertEquals(mapOf(EDEN to "Eden"), emulatorNames(listOf(EDEN), mapOf(EDEN to "Eden"), emptyMap()))
    }

    @Test
    fun gamesReadByNicknameThenKeyThenSave() {
        val nick = mapOf("$EDEN/0100F2C0115B6000" to "Zelda")
        assertEquals("Zelda", gameTitle(info(manifest()), nick::get))
        assertEquals("0100F2C0115B6000", gameTitle(info(manifest()), { null }))
        assertEquals("shared.mcd", gameTitle(info(manifest(gameKey = null, unitPath = "memcards/shared.mcd")), nick::get))
        assertEquals("unit-1", gameTitle(info(null), nick::get))
        val unread = BackupInfo(File("x.zip"), "Backups/dolphin/GALE01-0f1e2d3c/x.zip", "dolphin", "GALE01-0f1e2d3c", null, "Bad zip")
        assertEquals("GALE01", gameTitle(unread, nick::get))
    }

    @Test
    fun timeComesFromTheManifestThenTheName() {
        assertEquals(Instant.parse("2026-12-25T20:14:03Z").toEpochMilli(), takenAt(info(manifest()), ZoneOffset.UTC) { 0L })
        assertEquals(Instant.parse("2026-12-25T21:14:03Z").toEpochMilli(), takenAt(info(manifest(time = "yesterday")), ZoneOffset.UTC) { 0L })
        assertEquals(Instant.parse("2026-12-25T21:14:03Z").toEpochMilli(), takenAt(info(null, name = "2026-12-25_21-14-03-2.zip"), ZoneOffset.UTC) { 0L })
        assertEquals(42L, takenAt(info(null, name = "copy.zip"), ZoneOffset.UTC) { 42L })
        assertEquals(42L, takenAt(info(null, name = "2026-13-45_99-99-99.zip"), ZoneOffset.UTC) { 42L })
    }

    @Test
    fun listGroupsByFolderInOrderOfNewest() {
        val groups = groupsOf(
            listOf(
                listed(info(manifest())),
                listed(info(null, name = "copy.zip", folder = "duckstation"), game = "unit-1"),
                listed(info(manifest(), name = "2026-12-20_08-00-00.zip")),
            ),
        )
        assertEquals(listOf("eden_dev.eden.eden_emulator", "duckstation"), groups.map { it.id })
        assertEquals(listOf("21:14", "08:00"), groups[0].rows.map { it.serial })
        val broken = groups[1].rows.single()
        assertEquals("--:--", broken.serial)
        assertEquals("Bad zip.", broken.supporting)
        assertEquals("12.4 MB", broken.size)
        assertEquals("Backups/duckstation/unit-1/copy.zip", broken.key)
    }

    @Test
    fun rowsSayWhatEachBackupCameBefore() {
        // The game key leads only when the title is a nickname, then the file; the save's path stays on Backup detail.
        assertEquals("0100F2C0115B6000 · save.zip · before replacing", rowOf(listed(info(manifest()))).supporting)
        assertEquals("save.zip · before replacing", rowOf(listed(info(manifest()), game = "0100F2C0115B6000")).supporting)
        assertEquals("0100F2C0115B6000 · save.zip · before adding", rowOf(listed(info(manifest(existed = false)))).supporting)
        val putBack = manifest(source = "Backups/eden_dev.eden.eden_emulator/0100F2C0115B6000-1a2b3c4d/2026-12-24_08-30-12.zip")
        assertEquals("0100F2C0115B6000 · 2026-12-24_08-30-12.zip · before restoring", rowOf(listed(info(putBack))).supporting)
        assertEquals("Before a change", rowOf(listed(info(manifest(gameKey = null, source = null)))).supporting)
    }

    @Test
    fun profilesFoundInBothSwitchLayouts() {
        val player = EdenProfile(0, ByteArray(16) { (it + 1).toByte() }, "Player")
        assertEquals("Player", profileName("nand/user/save/0000000000000000/100F0E0D0C0B0A090807060504030201/0100F2C0115B6000", listOf(player)))
        assertEquals("Player", profileName("nand/user/save/0000000000000000/100f0e0d0c0b0a090807060504030201/0100F2C0115B6000", listOf(player)))
        assertEquals("Player", profileName("nand/user/save/account/0102030405060708090a0b0c0d0e0f10/0100F2C0115B6000/0", listOf(player)))
        assertNull(profileName("nand/user/save/0000000000000000/FFFF/0100F2C0115B6000", listOf(player)))
        assertNull(profileName("PSP/SAVEDATA/ULUS10041", null))
        assertEquals("Eden › Player › Zelda", restoreLabel("Eden", "Player", "Zelda"))
        assertEquals("Eden › Zelda", restoreLabel("Eden", null, "Zelda"))
        assertEquals("0100F2C0115B6000 · nand/x", restoreDetail("0100F2C0115B6000", "nand/x"))
        assertEquals("memcards/a.mcd", restoreDetail("", "memcards/a.mcd"))
    }

    @Test
    fun installNoteNamesTheMissingBuild() {
        assertEquals("Install Eden (dev.eden.eden_emulator) to restore this backup", installNote("Eden", EDEN, listOf("$EDEN.nightly")))
        assertEquals("Install Eden to restore this backup", installNote("Eden", EDEN, emptyList()))
        assertEquals("Install Eden · dev.eden.eden_emulator to restore this backup", installNote("Eden · dev.eden.eden_emulator", EDEN, listOf("$EDEN.nightly")))
        assertEquals("Install DuckStation to restore this backup", installNote("DuckStation", "duckstation", listOf("duckstation@other")))
    }

    @Test
    fun theChangeBeforeComesFromHistory() {
        assertEquals("Replacing it with 0100F2C0115B6000.zip", takenBefore(history(HistoryAction.REPLACE, "Download/0100F2C0115B6000.zip"), null))
        assertEquals("Adding a save", takenBefore(history(HistoryAction.ADD, null), null))
        assertEquals("Undoing the change before it", takenBefore(history(HistoryAction.UNDO, "x"), null))
        assertEquals(
            "Restoring the backup 2026-12-20_08-00-00.zip, which failed; the save wasn't put back",
            takenBefore(history(HistoryAction.RESTORE, "Backups/eden/u/2026-12-20_08-00-00.zip", Outcome.RESTORE_FAILED), null),
        )
        assertEquals("Replacing it, which failed; the save was put back", takenBefore(history(HistoryAction.REPLACE, "", Outcome.RESTORED), null))
        assertNull(takenBefore(history(HistoryAction.DELETE_BACKUP, "x"), "save.zip"))
        assertEquals("A change from save.zip", takenBefore(null, "Download/save.zip"))
        assertNull(takenBefore(null, null))
    }

    @Test
    fun noticesSayWhatRestoringDoes() {
        assertTrue(noticeOf(info(null))!!.error)
        assertEquals("Bad zip. It can't be restored; you can still delete it.", noticeOf(info(null))!!.body)
        assertEquals("Taken before a save was added", noticeOf(info(manifest(existed = false)))?.title)
        assertEquals("Holds only the files one change touched", noticeOf(info(manifest(scope = BackupScope.TOUCHED_FILES)))?.title)
        assertNull(noticeOf(info(manifest())))
    }

    @Test
    fun backupScreenFacts() {
        // A past year, so the date reads the same whatever year the test runs in.
        val zelda = listed(info(manifest(time = "2025-12-25T21:14:03+01:00"), name = "2025-12-25_21-14-03.zip"))
        assertEquals(
            listOf(
                "Emulator" to "Eden",
                "Game" to "Zelda · 0100F2C0115B6000",
                "Save" to "nand/user/save/0000000000000000/A/0100F2C0115B6000",
                "Taken" to "Dec 25, 2025, 20:14",
                "Size" to "12.4 MB",
                "File" to "SaveSwap/Backups/eden_dev.eden.eden_emulator/unit-1/2025-12-25_21-14-03.zip",
                "Taken before" to "Replacing it",
            ),
            factsOf(zelda, "Replacing it"),
        )
        val keyed = listed(info(manifest()), game = "0100F2C0115B6000")
        assertEquals("Game" to "0100F2C0115B6000", factsOf(keyed, null)[1])
        assertEquals(6, factsOf(keyed, null).size)
    }

    @Test
    fun restoreNeedsAReadableBackupAndItsEmulator() {
        val zelda = listed(info(manifest()))
        val ready = backupUi(zelda, null, installed = true, installedKeys = listOf(EDEN))
        assertTrue(ready.canRestore)
        assertNull(ready.restoreNote)
        assertEquals(StubInfo("Eden · Zelda", "21:14", "Dec 25, 2026"), ready.stub)
        assertEquals("The backup of Zelda from Dec 25, 2026, 21:14 is deleted from SaveSwap/Backups. It can't be undone.", ready.deleteBody)

        val missing = backupUi(zelda, null, installed = false, installedKeys = emptyList())
        assertFalse(missing.canRestore)
        assertEquals("Install Eden to restore this backup", missing.restoreNote)

        val broken = backupUi(listed(info(null)), null, installed = true, installedKeys = listOf(EDEN))
        assertFalse(broken.canRestore)
        assertNull(broken.restoreNote)
        assertTrue(broken.notice!!.error)
    }

    /** One change at a time: while another is written, Restore and Delete wait for it. */
    @Test
    fun restoreWaitsWhileAnotherChangeIsWritten() {
        val waiting = backupUi(listed(info(manifest())), null, installed = true, installedKeys = listOf(EDEN), writing = true)
        assertFalse(waiting.canRestore)
        assertTrue(waiting.writing)
        assertEquals("Another change is still being written", waiting.restoreNote)
    }

    private companion object {
        const val EDEN = "eden@dev.eden.eden_emulator"
    }
}
