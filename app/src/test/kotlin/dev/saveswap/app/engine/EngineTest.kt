package dev.saveswap.app.engine

import android.app.AppOpsManager
import android.app.Application
import android.app.Notification
import dev.saveswap.app.access.RouteState
import dev.saveswap.app.access.Status
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.core.catalog.AccessRoute
import dev.saveswap.core.catalog.RouteKind
import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.model.GameSystem
import dev.saveswap.core.model.SaveUnit
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pipeline.BackupInfo
import dev.saveswap.core.pipeline.HistoryAction
import dev.saveswap.core.pipeline.Outcome
import dev.saveswap.core.pipeline.PipelineResult
import dev.saveswap.core.pipeline.RunStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** [Engine.run]'s gates (one writer, Undo's backup, rule 8 per data root), its write service, roots, and cut-short runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EngineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var engine: Engine
    private lateinit var main: DataRootView
    private lateinit var opened: Opened

    @Before
    fun setUp() {
        ShadowEnvironment.setExternalStorageDirectory(tmp.newFolder("storage").toPath())
        // All files access is on in a test only when storage has a volume to check it for.
        ShadowEnvironment.addExternalDir("volume")
        app = RuntimeEnvironment.getApplication()
        engine = Engine(app)
        main = root("melonDS")
        opened = opened(main)
    }

    /** A melonDS data root holding game.sav and other.sav; [outside] when it was found outside the route. */
    private fun root(name: String, outside: Boolean = false): DataRootView {
        val folder = tmp.newFolder(name)
        File(folder, "game.sav").writeText("zero")
        File(folder, "other.sav").writeText("zero")
        return DataRootView(LocalVfs(folder), "/storage/emulated/0/$name", null, emptyList(), outsideRoute = outside)
    }

    private fun opened(vararg roots: DataRootView): Opened {
        val entry = engine.catalog.emulators.first { it.id == "melonds" }
        val route = RouteState(AccessRoute(RouteKind.ALL_FILES, verified = true), Status.READY)
        return Opened(InstalledEmulator(entry, entry.packages.first().id, "melonDS"), route, roots.toList(), emptyList())
    }

    private fun target(root: DataRootView = main, game: String = "game") =
        Target(root.vfs, opened.emu.key, UnitKind.FILE, RelPath.of("$game.sav"), exists = true, gameKey = game, root = root.id)

    private fun write(text: String, root: DataRootView = main, game: String = "game", into: Opened = opened) = WriteJob.Write(
        into, "Replace", "melonDS › $game", "$game · $game.sav", "", Plans.filePlan(target(root, game), Content.Bytes(text.toByteArray())),
        "$game.sav", "", "$game.sav",
    )

    private fun undo(backup: BackupInfo) = WriteJob.Undo(opened, "melonDS › game", "game · game.sav", "", target(), backup)

    private fun read(root: DataRootView = main, game: String = "game") = String(root.vfs.readBytes(RelPath.of("$game.sav")))

    private suspend fun refusal(block: suspend () -> Unit): String? = try {
        block()
        null
    } catch (e: UserException) {
        e.message
    }

    @Test
    fun aSecondChangeWhileOneIsWrittenChangesNothing() = runBlocking {
        val backup = engine.run(write("one"), confirmedClosed = true).backup!!
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val held = async {
            engine.run(write("two"), confirmedClosed = true) { stage, _ ->
                if (stage == RunStage.BACKING_UP) {
                    inside.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            }
        }
        try {
            assertTrue(withContext(Dispatchers.IO) { inside.await(5, TimeUnit.SECONDS) })
            assertTrue(engine.busy)
            assertNotNull(Engine.lastStep)
            val wait = PipelineResult(Outcome.NOT_CHANGED, failure = "Another change is still being written. Wait for it to finish, then try again.")
            assertEquals(wait, engine.run(write("three", game = "other"), confirmedClosed = true))
            // One writer per process: an engine built after a relaunch waits too.
            assertEquals(wait, Engine(app).run(write("three", game = "other"), confirmedClosed = true))
            val busy = "A change is still being written. Wait for it to finish, then try again."
            assertEquals(busy, refusal { engine.deleteBackup(backup) })
            assertEquals(busy, refusal { engine.export(target()) })
            assertEquals(busy, refusal { engine.forceStop(opened) })
            assertTrue(backup.isFile)
            assertEquals("zero", read(game = "other"))
            assertNull(engine.undoCandidate(target(game = "other")))
        } finally {
            release.countDown()
        }
        assertEquals(Outcome.APPLIED, held.await().outcome)
        assertFalse(engine.busy)
        assertNull(Engine.lastStep)
        assertEquals("two", read())
        assertEquals(Outcome.APPLIED, engine.run(write("three", game = "other"), confirmedClosed = true).outcome)
    }

    @Test
    fun undoPutsBackOnlyTheBackupItsTicketShows() = runBlocking {
        engine.run(write("one"), confirmedClosed = true)
        val ticket = undo(engine.undoCandidate(target())!!)
        // Meanwhile, a change from another screen.
        engine.run(write("two"), confirmedClosed = true)
        shadowOf(app).clearStartedServices()
        assertEquals(
            PipelineResult(Outcome.NOT_CHANGED, failure = "This save changed since the ticket opened. Go back and press Undo again."),
            engine.run(ticket, confirmedClosed = true),
        )
        assertEquals("two", read())
        assertEquals(emptyList<Any>(), shadowOf(app).allStartedServices)
        assertEquals(Outcome.APPLIED, engine.run(undo(engine.undoCandidate(target())!!), confirmedClosed = true).outcome)
        assertEquals("one", read())
    }

    @Test
    fun aRootFoundOutsideTheRouteIsWrittenOnlyWithUncheckedWritesOn() = runBlocking {
        val elsewhere = root("elsewhere", outside = true)
        val both = opened(main, elsewhere)
        val refused = engine.run(write("one", elsewhere, into = both), confirmedClosed = true)
        assertEquals(Outcome.NOT_CHANGED, refused.outcome)
        assertEquals(
            "SaveSwap reaches /storage/emulated/0/elsewhere in a way that hasn't been checked on a Thor yet, so there it only reads and exports. " +
                "To test it, turn on \"Write through unchecked routes\" in Settings. Every write is still backed up first.",
            refused.failure,
        )
        assertEquals("zero", read(elsewhere))
        // A root the emulator doesn't list is no better.
        assertEquals(Outcome.NOT_CHANGED, engine.run(write("one", root("gone"), into = both), confirmedClosed = true).outcome)
        assertEquals(Outcome.APPLIED, engine.run(write("one", main, into = both), confirmedClosed = true).outcome)
        engine.prefs.allowUnverifiedWrites = true
        assertEquals(Outcome.APPLIED, engine.run(write("one", elsewhere, into = both), confirmedClosed = true).outcome)
        assertEquals("one", read(elsewhere))
    }

    @Test
    fun theWriteServiceRunsAroundAChange() = runBlocking {
        assertEquals(Outcome.APPLIED, engine.run(write("one"), confirmedClosed = true).outcome)
        val sent = shadowOf(app).allStartedServices
        assertEquals(listOf(WriteService::class.java.name, WriteService::class.java.name), sent.map { it.component?.className })
        assertEquals(listOf(null, WriteService.ACTION_STOP), sent.map { it.action })
        // Never stopService: it could land before the service's startForeground.
        assertNull(shadowOf(app).nextStoppedService)
        val service = Robolectric.buildService(WriteService::class.java, sent[0]).create().startCommand(0, 1).get()
        assertEquals("Changing melonDS › game", shadowOf(service).lastForegroundNotification.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun aRunCutShortIsSettledAndLeavesTheGateOpen() = runBlocking {
        val cut = runCatching {
            engine.run(write("one"), confirmedClosed = true) { stage, _ -> if (stage == RunStage.WRITING) throw IllegalStateException("cut short") }
        }.exceptionOrNull()
        assertEquals("cut short", cut?.message)
        assertFalse(engine.busy)
        assertEquals(WriteService.ACTION_STOP, shadowOf(app).allStartedServices.last().action)
        assertNull(engine.interrupted)

        allFilesAccess(false)
        engine.settleInterrupted()
        assertNull(engine.interrupted)
        allFilesAccess(true)
        engine.settleInterrupted()
        val entry = engine.interrupted!!
        assertEquals(Outcome.RESTORE_FAILED, entry.result)
        assertEquals(HistoryAction.REPLACE, entry.action)
        assertEquals(main.id, entry.root)
        // Nothing left to settle: what was found stays for the screens.
        engine.settleInterrupted()
        assertSame(entry, engine.interrupted)
        assertEquals(Outcome.APPLIED, engine.run(write("two"), confirmedClosed = true).outcome)
    }

    @Test
    fun aChangeCutShortIsNamedUntilDismissedAcrossRestarts() = runBlocking {
        runCatching {
            engine.run(write("one"), confirmedClosed = true) { stage, _ -> if (stage == RunStage.WRITING) throw IllegalStateException("cut short") }
        }
        engine.settleInterrupted()
        val entry = engine.interrupted!!
        // The next start: pending.json is settled already, and the notice still names the change.
        val restarted = Engine(app)
        restarted.settleInterrupted()
        assertEquals(entry.id, restarted.interrupted?.id)
        restarted.dismissInterrupted()
        val again = Engine(app)
        again.settleInterrupted()
        assertNull(again.interrupted)
    }

    @Test
    fun cacheLeftoversAreTakenOncePerProcess() {
        Engine.resetCleanup()
        val old = File(app.cacheDir, "stage-old").apply { mkdirs() }
        assertTrue(old in engine.cacheLeftovers())
        // A relaunched app, while the first one's run still reads the copy it staged.
        val live = File(app.cacheDir, "stage-live").apply { mkdirs() }
        assertEquals(emptyList<File>(), Engine(app).cacheLeftovers())
        assertTrue(live.isDirectory)
    }

    @Test
    fun aRunWhoseCallerIsGoneIsKeptForHome() = runBlocking {
        engine.unseenRun = null
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val caller = launch(Dispatchers.IO) {
            engine.run(write("one"), confirmedClosed = true) { stage, _ ->
                if (stage == RunStage.BACKING_UP) {
                    inside.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            }
        }
        assertTrue(withContext(Dispatchers.IO) { inside.await(5, TimeUnit.SECONDS) })
        caller.cancel()
        release.countDown()
        caller.join()
        assertEquals("one", read())
        assertEquals(Outcome.APPLIED, engine.unseenRun?.result?.outcome)
        // A caller that is still there gets its result itself.
        engine.unseenRun = null
        assertEquals(Outcome.APPLIED, engine.run(write("two"), confirmedClosed = true).outcome)
        assertNull(engine.unseenRun)
    }

    @Test
    fun retroArchSavingNextToGamesKeepsThePickedFolders() = runBlocking {
        val emu = engine.catalog.detect("com.retroarch.aarch64", emptyList(), "RetroArch").map { InstalledEmulator(it, "com.retroarch.aarch64", "RetroArch") }.single()
        val cfg = File(tmp.root, "storage/Android/data/com.retroarch.aarch64/files/retroarch.cfg")
        cfg.parentFile!!.mkdirs()
        cfg.writeText("savefiles_in_content_dir = \"true\"\n")
        val roms = tmp.newFolder("roms")
        engine.prefs.addPickedFolder(emu.key, roms.absolutePath)
        val o = engine.open(emu)
        assertEquals(listOf(roms.absolutePath), o.roots.map { it.label })
    }

    @Test
    fun targetsBackupsAndTicketsNameTheirDataRoot() = runBlocking {
        val card = root("card")
        val both = opened(main, card)
        val unit = SaveUnit(opened.emu.entry.id, GameSystem.NDS, UnitKind.FILE, RelPath.of("game.sav"), "game", null, 4, 0, listOf("nds.raw"))
        assertEquals(card.id, engine.target(both, card, unit).root)
        assertEquals(card.id, engine.addTarget(both, card, both.emu.entry.units.single(), "new", emptyMap()).root)
        engine.run(write("one", card, into = both), confirmedClosed = true)
        val backup = engine.backups().single()
        assertEquals(card.id, backup.manifest?.root)
        assertSame(card, engine.rootFor(both, backup))
        assertEquals("game · game.sav · /storage/emulated/0/card", both.detailIn(card, "game · game.sav"))
        assertEquals("game · game.sav", opened.detailIn(main, "game · game.sav"))
    }

    private fun allFilesAccess(on: Boolean) = shadowOf(app.getSystemService(AppOpsManager::class.java)).setMode(
        "android:manage_external_storage", app.applicationInfo.uid, app.packageName, if (on) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED,
    )
}
