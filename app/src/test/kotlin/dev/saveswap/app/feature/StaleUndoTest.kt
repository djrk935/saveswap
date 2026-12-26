package dev.saveswap.app.feature

import android.os.Looper
import androidx.compose.runtime.Composable
import dev.saveswap.app.access.RouteState
import dev.saveswap.app.access.Status
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.engine.DataRootView
import dev.saveswap.app.engine.Engine
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.feature.apply.ApplyModel
import dev.saveswap.app.feature.emulator.GameModel
import dev.saveswap.app.feature.emulator.UndoState
import dev.saveswap.app.feature.pc.SteamSaveModel
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.core.catalog.AccessRoute
import dev.saveswap.core.catalog.RouteKind
import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.FileWrite
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pc.steamemu.SaveOrigin
import dev.saveswap.core.pc.steamemu.SteamEmuSave
import dev.saveswap.core.pc.steamemu.SteamEmuScan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.io.File
import java.util.concurrent.TimeUnit

/** While a save screen reads its save again, Undo puts back nothing: the backup it had may no longer be the one to put back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StaleUndoTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var engine: Engine
    private lateinit var app: AppContext
    private lateinit var folder: File
    private lateinit var root: DataRootView
    private lateinit var opened: Opened

    private class Blank(app: AppContext) : Dest(app) {
        override val title: String get() = ""

        @Composable
        override fun Content() {
        }
    }

    @Before
    fun setUp() {
        ShadowEnvironment.setExternalStorageDirectory(tmp.newFolder("storage").toPath())
        // All files access is on in a test only when storage has a volume to check it for.
        ShadowEnvironment.addExternalDir("volume")
        engine = Engine(RuntimeEnvironment.getApplication())
        app = AppContext(engine, CoroutineScope(SupervisorJob() + Dispatchers.Main)) { context, _ -> Blank(context) }
        folder = tmp.newFolder("data")
        root = DataRootView(LocalVfs(folder), "/storage/emulated/0/data", null, emptyList())
        val entry = engine.catalog.emulators.first { it.id == "melonds" }
        val route = RouteState(AccessRoute(RouteKind.ALL_FILES, verified = true), Status.READY)
        opened = Opened(InstalledEmulator(entry, entry.packages.first().id, "melonDS"), route, listOf(root), emptyList())
    }

    @After
    fun tearDown() {
        app.scope.cancel()
    }

    /** Runs the main looper until [done]: the screens read on IO threads and come back to it. */
    private fun until(done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done()) {
            check(System.nanoTime() < end) { "timed out" }
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun aGameOffersUndoOnlyOnceItsSaveIsReadAgain() {
        File(folder, "game.sav").writeText("zero")
        val unit = runBlocking { engine.units(opened, root) }.units.single()
        engine.pipeline.write(Plans.filePlan(engine.target(opened, root, unit), Content.Bytes("one".toByteArray())), "game.sav")
        val game = GameModel(app, opened, root, unit)
        game.onResume()
        until { game.ui.undo == UndoState.READY }
        // Back from the emulator, or from a ticket that changed the save.
        game.onResume()
        assertEquals(UndoState.LOADING, game.ui.undo)
        until { game.ui.undo == UndoState.READY }
    }

    @Test
    fun aSteamSaveOffersUndoOnlyOnceItIsReadAgain() {
        val unit = RelPath.of("c/drive_c/users/Public/Documents/Steam/CODEX/1245620")
        File(folder, "${unit.value}/save.dat").apply { parentFile!!.mkdirs() }.writeText("zero")
        val target = Target(root.vfs, opened.emu.key, UnitKind.FOLDER, unit, exists = true, gameKey = "1245620", root = root.id)
        val write = FileWrite(unit.child("save.dat"), Content.Bytes("one".toByteArray()))
        engine.pipeline.write(WritePlan(target, emptyList(), emptyList(), listOf(write), emptyList(), needsSecondConfirm = false), "1245620")
        val save = SteamEmuSave("1245620", unit, "users/Public/Documents/Steam/CODEX", 3, 0L, SaveOrigin.KNOWN_ROOT)
        val scan = SteamEmuScan(listOf(save), emptyList(), emptySet(), emptyList())
        // The bottle is found in the data root's own Vfs, so its backups are keyed on that root.
        val model = SteamSaveModel(app, opened, Bottle(root.vfs, RelPath.of("c/drive_c"), "3939"), "3939", save, "ELDEN RING", "CODEX", scan)
        model.onResume()
        until { model.ui.undo != null }
        model.onResume()
        // The stub stays, so a focused Undo keeps the D-pad, but it opens nothing until the backup is read again.
        assertNotNull(model.ui.undo)
        model.undo()
        assertFalse(app.nav.current is ApplyModel)
        until {
            model.undo()
            app.nav.current is ApplyModel
        }
    }
}
