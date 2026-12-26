package dev.saveswap.app.feature.pc

import android.net.Uri
import android.os.Looper
import androidx.compose.runtime.Composable
import dev.saveswap.app.access.RouteState
import dev.saveswap.app.access.Status
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.engine.Engine
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pipeline.StagedSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import java.io.Closeable
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A pick flow's staged copies: deleted on Back, once each, and never on the main thread. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PickFlowTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun storage() {
        // Robolectric starts without shared storage, which the flow checks All files access against.
        ShadowEnvironment.addExternalDir("emulated")
    }

    @Test
    fun backDeletesATicketThatNeverOpenedOffTheMainThread() {
        val flow = Flow(toTicket = true)
        pick(flow)
        idleUntil { flow.copy != null }
        assertEquals(1, stages().size)
        // The ticket never showed (another rail section was in front), so its copy is still the flow's to delete.
        flow.onPop()
        val copy = flow.copy!!
        assertTrue("the copy was never deleted", copy.closed.await(5, TimeUnit.SECONDS))
        assertFalse("the copy was deleted on the main thread", copy.onMain)
        assertEquals(1, copy.closes)
        assertEquals(emptyList<File>(), stages())
    }

    @Test
    fun backDeletesAKeptPick() {
        val flow = Flow(toTicket = false)
        pick(flow)
        idleUntil { flow.kept }
        assertEquals(1, stages().size)
        flow.onPop()
        idleUntil { stages().isEmpty() }
    }

    private fun pick(flow: Flow) =
        flow.pickFile(Uri.fromFile(File(context.filesDir, "save.dat").apply { writeText("save") }), context.cacheDir)

    private fun stages(): List<File> = context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("stage-") }

    /** Runs the main thread's posted work, as the app's main loop would, until [done]. */
    private fun idleUntil(done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!done()) {
            check(System.nanoTime() < end) { "Timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** A flow that keeps each pick, or hands it straight to a ticket ([copy]) while this screen isn't the one showing. */
    private inner class Flow(private val toTicket: Boolean) : PickFlowModel(app(), opened(), Bottle(LocalVfs(context.filesDir), RelPath.of("drive_c"), "3939"), "3939") {
        override val title: String get() = "Pick"
        override val intro: String get() = ""
        override val hints: List<Pair<String, String>> get() = emptyList()
        var copy: Copy? = null
        var kept = false

        override suspend fun onStaged(pick: StagedSource) {
            if (!toTicket) {
                kept = true
                return
            }
            handOver { staged ->
                val target = Target(LocalVfs(context.filesDir), "gamehub-lite", UnitKind.FOLDER, RelPath.of("saves"), exists = true, gameKey = null)
                val plan = WritePlan(target, emptyList(), emptyList(), emptyList(), emptyList(), needsSecondConfirm = false)
                WriteJob.Write(opened, "Replace", "", "", "", plan, "save.dat", "", "save.dat", staged = Copy(staged).also { copy = it })
            }
        }

        override fun choose(key: String) {}
    }

    private fun app() = AppContext(Engine(context), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) { a, _ ->
        object : Dest(a) {
            override val title: String get() = "Emulators"

            @Composable
            override fun Content() {
            }
        }
    }

    private fun opened(): Opened {
        val entry = Engine(context).catalog.emulators.first { it.id == "gamehub-lite" }
        return Opened(InstalledEmulator(entry, "gamehub.lite", "GameHub Lite"), RouteState(entry.routes[0], Status.READY), emptyList(), emptyList())
    }
}

/** Records how often and on which thread [inner] is closed. */
private class Copy(private val inner: Closeable) : Closeable {
    val closed = CountDownLatch(1)

    @Volatile var closes = 0

    @Volatile var onMain = false

    override fun close() {
        closes++
        onMain = Looper.getMainLooper().isCurrentThread
        inner.close()
        closed.countDown()
    }
}
