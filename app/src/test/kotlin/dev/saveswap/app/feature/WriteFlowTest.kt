package dev.saveswap.app.feature

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import androidx.compose.runtime.Composable
import dev.saveswap.app.access.RouteState
import dev.saveswap.app.access.Status
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.engine.DataRootView
import dev.saveswap.app.engine.Engine
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.engine.UnseenRun
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.feature.apply.ApplyModel
import dev.saveswap.app.feature.apply.ApplyPhase
import dev.saveswap.app.feature.apply.ClosedState
import dev.saveswap.app.feature.backups.BackupModel
import dev.saveswap.app.feature.backups.openBackup
import dev.saveswap.app.feature.home.HomeModel
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.nav.Section
import dev.saveswap.core.catalog.AccessRoute
import dev.saveswap.core.catalog.RouteKind
import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pipeline.HistoryEntry
import dev.saveswap.core.pipeline.Outcome
import dev.saveswap.core.pipeline.PipelineResult
import dev.saveswap.core.pipeline.RunStage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A change as the screens see it while it is written: the ticket's steps and backup, one change at a time, and one cut short. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WriteFlowTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var engine: Engine
    private lateinit var app: AppContext
    private lateinit var folder: File

    private class Blank(app: AppContext) : Dest(app) {
        override val title: String get() = ""

        @Composable
        override fun Content() {
        }
    }

    /** Lets its first caller through only once [open] (or, after [fail], throws at it); later callers pass. */
    private class Gate {
        private val held = CountDownLatch(1)

        @Volatile
        private var failing = false

        fun <T> pass(go: () -> T): T {
            check(held.await(5, TimeUnit.SECONDS)) { "never let through" }
            if (failing) throw IOException("Input/output error")
            return go()
        }

        fun open() = held.countDown()

        fun fail() {
            failing = true
            held.countDown()
        }
    }

    /** [vfs] with its first read (the backup's) and its first write (the change's) held at a [Gate]. */
    private class Held(private val vfs: Vfs) : Vfs by vfs {
        val read = Gate()
        val write = Gate()

        override fun openRead(path: RelPath): InputStream = read.pass { vfs.openRead(path) }

        override fun openWrite(path: RelPath): OutputStream = write.pass { vfs.openWrite(path) }
    }

    @Before
    fun setUp() {
        ShadowEnvironment.setExternalStorageDirectory(tmp.newFolder("storage").toPath())
        // All files access is on in a test only when storage has a volume to check it for.
        ShadowEnvironment.addExternalDir("volume")
        engine = Engine(RuntimeEnvironment.getApplication())
        // Process-wide, like the run it names.
        engine.unseenRun = null
        app = newApp()
        folder = tmp.newFolder("data")
        File(folder, "game.sav").writeText("zero")
    }

    /** The app's screens, as a start (or a relaunch over the same engine) builds them. */
    private fun newApp() = AppContext(engine, CoroutineScope(SupervisorJob() + Dispatchers.Main)) { context, section ->
        if (section == Section.EMULATORS) HomeModel(context) else Blank(context)
    }

    @After
    fun tearDown() {
        app.scope.cancel()
    }

    /** Runs the main looper until [done]: the screens work on IO threads and come back to it. */
    private fun until(done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done()) {
            check(System.nanoTime() < end) { "timed out" }
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun opened(vfs: Vfs = LocalVfs(folder)): Opened {
        val entry = engine.catalog.emulators.first { it.id == "melonds" }
        val route = RouteState(AccessRoute(RouteKind.ALL_FILES, verified = true), Status.READY)
        val root = DataRootView(vfs, "/storage/emulated/0/data", null, emptyList())
        return Opened(InstalledEmulator(entry, entry.packages.first().id, "melonDS"), route, listOf(root), emptyList())
    }

    private fun write(opened: Opened, text: String, staged: Closeable? = null): WriteJob.Write {
        val root = opened.roots.single()
        val target = Target(root.vfs, opened.emu.key, UnitKind.FILE, RelPath.of("game.sav"), exists = true, gameKey = "game", root = root.id)
        return WriteJob.Write(
            opened, "Replace", "melonDS › game", "game · game.sav", engine.backupFolder(target),
            Plans.filePlan(target, Content.Bytes(text.toByteArray())), "game.sav", "", "game.sav", staged = staged,
        )
    }

    /** The ticket for [job], on top of Emulators, with the emulator confirmed closed (no Shizuku in a test). */
    private fun ticket(job: WriteJob): ApplyModel {
        val ticket = ApplyModel(app, job)
        app.nav.push(ticket)
        ticket.onResume()
        until { ticket.ui.closed == ClosedState.ASK }
        ticket.confirmClosed(true)
        return ticket
    }

    /** A change that died after its backup, while the save was written, as the next start finds it. */
    private fun cutShort(): HistoryEntry {
        val cut = runCatching {
            runBlocking {
                engine.run(write(opened(), "one"), confirmedClosed = true) { stage, _ -> if (stage == RunStage.WRITING) throw IllegalStateException("cut short") }
            }
        }
        assertEquals("cut short", cut.exceptionOrNull()?.message)
        runBlocking { engine.settleInterrupted() }
        return engine.interrupted!!
    }

    private val BackupModel.file: String? get() = ui.facts.toMap()["File"]

    @Test
    fun aTicketShowsEachStepThenOpensItsBackup() {
        val held = Held(LocalVfs(folder))
        val ticket = ticket(write(opened(held), "one"))
        ticket.act()
        until { ticket.ui.stage == RunStage.BACKING_UP }
        assertEquals(ApplyPhase.WORKING, ticket.ui.phase)
        assertNull(ticket.ui.stub.serial)

        held.read.open()
        until { ticket.ui.stage == RunStage.WRITING }
        // The save is still being written, and the stub already names the backup made for it.
        val zip = runBlocking { engine.backups() }.single().file
        assertEquals(ApplyPhase.WORKING, ticket.ui.phase)
        assertNull(ticket.ui.result)
        assertTrue(ticket.ui.stub.detail, ticket.ui.stub.detail.endsWith("\n${zip.name}"))
        assertNotNull(ticket.ui.stub.serial)

        held.write.open()
        until { ticket.ui.phase == ApplyPhase.RESULT }
        assertTrue(ticket.ui.result!!.success)
        assertTrue(ticket.ui.hasBackup)

        // The torn stub opens that backup over the ticket; Back returns to it.
        ticket.openBackup()
        until { app.nav.current is BackupModel }
        assertEquals("SaveSwap/${zip.relativeTo(engine.saveSwapDir).invariantSeparatorsPath}", (app.nav.current as BackupModel).file)
        app.nav.pop()
        assertSame(ticket, app.nav.current)
    }

    @Test
    fun aRetriedTicketStartsItsStepsAgain() {
        val held = Held(LocalVfs(folder))
        val ticket = ticket(write(opened(held), "one"))
        ticket.act()
        until { ticket.ui.stage == RunStage.BACKING_UP }
        held.read.fail()
        until { ticket.ui.phase == ApplyPhase.RESULT }
        assertTrue(ticket.ui.result!!.canRetry)
        ticket.retry()
        assertEquals(ApplyPhase.PREVIEW, ticket.ui.phase)
        assertNull(ticket.ui.stage)
        assertFalse(ticket.ui.hasBackup)
    }

    @Test
    fun whileOneChangeIsWrittenTheOthersWait() {
        val opened = opened()
        runBlocking { engine.run(write(opened, "one"), confirmedClosed = true) }
        val backup = runBlocking { engine.backups() }.single().file
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writer = thread {
            runBlocking {
                engine.run(write(opened, "two"), confirmedClosed = true) { stage, _ ->
                    if (stage == RunStage.BACKING_UP) {
                        inside.countDown()
                        release.await(5, TimeUnit.SECONDS)
                    }
                }
            }
        }
        val ticket: ApplyModel
        val detail: BackupModel
        try {
            assertTrue(inside.await(5, TimeUnit.SECONDS))
            ticket = ticket(write(opened, "three"))
            assertTrue(ticket.ui.busy)
            assertFalse(ticket.ui.canAct)
            ticket.act()
            assertEquals(ApplyPhase.PREVIEW, ticket.ui.phase)

            runBlocking { app.openBackup(ticket, backup) }
            detail = app.nav.current as BackupModel
            assertTrue(detail.ui.writing)
            assertFalse(detail.ui.canRestore)
            assertEquals("Another change is still being written", detail.ui.restoreNote)
        } finally {
            release.countDown()
            writer.join(5_000)
        }
        // Done: both screens can go ahead.
        assertFalse(engine.busy)
        assertFalse(detail.ui.writing)
        assertTrue(ticket.ui.canAct)
    }

    @Test
    fun homeNamesAChangeCutShortAndOpensItsBackup() {
        val entry = cutShort()
        val home = app.nav.current as HomeModel
        // melonDS isn't installed: the notice names it by its id.
        assertTrue(home.cutShort!!, home.cutShort!!.startsWith("SaveSwap stopped while replacing game in ${entry.emulatorId} on "))
        val pkg = entry.emulatorId.substringAfter('@')
        val info = ApplicationInfo().apply {
            packageName = pkg
            nonLocalizedLabel = "melonDS"
        }
        shadowOf(RuntimeEnvironment.getApplication().packageManager).installPackage(
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = info
            },
        )
        home.load()
        until { !home.ui.loading }
        assertTrue(home.cutShort!!, home.cutShort!!.startsWith("SaveSwap stopped while replacing game in melonDS on "))

        home.openCutShort()
        until { app.nav.current is BackupModel }
        assertEquals("SaveSwap/${entry.backupPath}", (app.nav.current as BackupModel).file)
        app.nav.pop()
        // Seen, it stays until dismissed.
        assertNotNull(home.cutShort)
        home.dismissCutShort()
        assertNull(engine.interrupted)
        assertNull(home.cutShort)
    }

    @Test
    fun aRunWhoseScreensWereClearedIsShownOnHomeAndItsCopyClosed() {
        val held = Held(LocalVfs(folder))
        val closed = CountDownLatch(1)
        val ticket = ticket(write(opened(held), "one", staged = Closeable { closed.countDown() }))
        ticket.act()
        until { ticket.ui.stage == RunStage.BACKING_UP }
        // The screens are cleared (the app left for good) while the change is written; the run goes on.
        app.scope.cancel()
        held.read.fail()
        until { closed.count == 0L && engine.unseenRun != null }

        // The relaunched app's Home says how it ended, in the ticket's words.
        app = newApp()
        val home = app.nav.current as HomeModel
        assertEquals("Nothing was changed: melonDS › game", home.lastRun?.title)
        assertTrue(home.lastRun!!.body!!, home.lastRun!!.body!!.endsWith(" The save is untouched."))
        home.dismissLastRun()
        assertNull(home.lastRun)

        // An applied one needs no notice: history and Backups have it.
        engine.unseenRun = UnseenRun(write(opened(), "two"), PipelineResult(Outcome.APPLIED))
        assertNull(home.lastRun)
    }

    @Test
    fun aCutShortBackupThatIsGoneIsSaidAndTheNoticeStays() {
        val entry = cutShort()
        val zip = File(engine.saveSwapDir, entry.backupPath!!)
        assertTrue(zip.delete())
        val home = app.nav.current as HomeModel
        home.openCutShort()
        until { app.snackbar.currentSnackbarData != null }
        assertEquals("${zip.name} isn't in SaveSwap/Backups any more.", app.snackbar.currentSnackbarData!!.visuals.message)
        assertSame(home, app.nav.current)
        assertSame(entry, engine.interrupted)
    }
}
