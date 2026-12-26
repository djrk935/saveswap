package dev.saveswap.app.nav

import androidx.annotation.DrawableRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import dev.saveswap.app.engine.Engine
import dev.saveswap.app.ui.Ic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** The navigation rail's destinations. Each keeps its own back stack. */
enum class Section(val label: String, @DrawableRes val icon: Int) {
    EMULATORS("Emulators", Ic.emulators),
    BACKUPS("Backups", Ic.backups),
    SETTINGS("Settings", Ic.settings),
}

/** What every screen can reach: the engine, navigation, the app-wide scope and the snackbar. */
class AppContext(val engine: Engine, val scope: CoroutineScope, root: (AppContext, Section) -> Dest) {
    val snackbar = SnackbarHostState()
    val nav = Nav { root(this, it) }

    init {
        // After [nav] is set, so a root screen's constructor can already use it.
        nav.start()
    }

    /** A short message at the bottom of the screen (Material snackbar). */
    fun say(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }
}

/**
 * One screen on a back stack, holding its own state (Compose state fields) and work. A screen is dropped when it
 * is popped: [scope] is cancelled then, so work it started stops with it.
 */
abstract class Dest(protected val app: AppContext) {
    /** The top bar's title. */
    abstract val title: String

    /** A second line under the title, or null. */
    open val subtitle: String? get() = null

    /** True while the screen must stay (a write runs): B and the back arrow do nothing, and the rail can't pop it. */
    open val holdsBack: Boolean get() = false

    /** Work this screen started. Runs on the main thread; switch to Dispatchers.IO for files. */
    protected val scope: CoroutineScope =
        CoroutineScope(SupervisorJob(app.scope.coroutineContext[Job]) + Dispatchers.Main.immediate)

    protected val engine: Engine get() = app.engine
    protected val nav: Nav get() = app.nav

    @Composable
    abstract fun Content()

    /** Buttons at the end of the top bar. */
    @Composable
    open fun Actions() {
    }

    /** The app came back to the front (from a system screen, the picker or Shizuku): re-read what may have changed. */
    open fun onResume() {}

    /** The screen left its back stack for good. */
    open fun onPop() {
        scope.cancel()
    }
}

/** Back stacks, one per [Section]. B (or Back) pops; at a section's root it returns to Emulators, then leaves. */
class Nav(private val root: (Section) -> Dest) {
    private val stacks = HashMap<Section, SnapshotStateList<Dest>>()

    var selected by mutableStateOf(Section.EMULATORS)
        private set

    private fun stack(section: Section): SnapshotStateList<Dest> = stacks.getOrPut(section) { mutableStateListOf(root(section)) }

    /** Creates the Emulators root. Called once by [AppContext]. */
    fun start() {
        stack(Section.EMULATORS)
    }

    val current: Dest get() = stack(selected).last()

    /** How many screens the selected section has stacked (1 at its root). */
    val depth: Int get() = stack(selected).size

    val canGoBack: Boolean get() = depth > 1 || selected != Section.EMULATORS

    /** Opens [dest] on top of the selected section. */
    fun push(dest: Dest) {
        stack(selected).add(dest)
    }

    /** Replaces the top screen with [dest] (a flow moving on, such as a pick turning into its preview). */
    fun replace(dest: Dest) {
        val s = stack(selected)
        if (s.size > 1) s.removeAt(s.lastIndex).onPop()
        s.add(dest)
    }

    /** Pops the top screen; false at the section's root. */
    fun pop(): Boolean {
        val s = stack(selected)
        if (s.size <= 1) return false
        s.removeAt(s.lastIndex).onPop()
        return true
    }

    /** Pops screens until [keep] is on top, or the root is. */
    fun popTo(keep: Dest) {
        val s = stack(selected)
        while (s.size > 1 && s.last() !== keep) s.removeAt(s.lastIndex).onPop()
    }

    /** What Back does. False when there is nothing left to go back to (the app then closes). */
    fun back(): Boolean {
        if (pop()) return true
        if (selected != Section.EMULATORS) {
            selected = Section.EMULATORS
            return true
        }
        return false
    }

    /** A rail item: switches to [section], or returns to its root when it is already selected (unless held). */
    fun select(section: Section) {
        if (section == selected) {
            val s = stack(section)
            if (s.last().holdsBack) return
            while (s.size > 1) s.removeAt(s.lastIndex).onPop()
        } else {
            stack(section)
            selected = section
        }
    }
}
