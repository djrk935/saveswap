package dev.saveswap.app.feature.pc

import android.net.Uri
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.feature.apply.ApplyModel
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.Facts
import dev.saveswap.app.ui.components.GroupHeading
import dev.saveswap.app.ui.components.ListRow
import dev.saveswap.app.ui.components.Loading
import dev.saveswap.app.ui.components.Meta
import dev.saveswap.app.ui.components.Notice
import dev.saveswap.app.ui.components.PrimaryButton
import dev.saveswap.app.ui.components.RowGap
import dev.saveswap.app.ui.components.ScreenPadding
import dev.saveswap.app.ui.components.SecondaryButton
import dev.saveswap.app.ui.components.SourcePicker
import dev.saveswap.app.ui.components.StockChip
import dev.saveswap.app.ui.components.Tone
import dev.saveswap.app.ui.components.WritingNotice
import dev.saveswap.app.ui.components.rememberSourcePicker
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.focusSlot
import dev.saveswap.app.ui.theme.initialFocus
import dev.saveswap.core.pc.Bottle
import dev.saveswap.core.pipeline.StagedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File

/** Where a pick flow stands. */
sealed interface PickStep {
    /** Nothing picked yet. */
    data object Waiting : PickStep

    data class Working(val text: String) : PickStep

    /** The pick can't be used: what happened ([title]) and why or what to do ([body]). */
    data class Refused(val title: String, val body: String?) : PickStep

    /** The pick holds several things: the user chooses one row. [working] while a chosen row is planned; [problem] when it couldn't be. */
    data class Choose(val heading: String, val rows: List<ChoiceRow>, val working: String? = null, val problem: Refused? = null) : PickStep
}

/** One row to choose from, its numbers ([meta]: a date, then a size or count) in columns. A row with a [problem] can't be chosen, and shows why. */
data class ChoiceRow(
    val key: String,
    val title: String,
    val detail: String?,
    val chip: String? = null,
    val problem: String? = null,
    val meta: List<String> = emptyList(),
)

/**
 * A bottle's way in for a PC save (design §5.6 routes A and B): pick a file, zip or folder, stage it (safety rule 5),
 * work out what it is, maybe let the user choose, then hand the write to the ticket. The screen keeps one job: a new
 * pick or choice cancels the last one. A pick is closed when the flow ends without a write; once handed to
 * [ApplyModel], the ticket closes it.
 */
abstract class PickFlowModel(
    app: AppContext,
    protected val opened: Opened,
    protected val bottle: Bottle,
    protected val bottleLabel: String,
) : Dest(app) {
    override val subtitle: String get() = "${opened.name} › $bottleLabel"

    var step: PickStep by mutableStateOf(PickStep.Waiting)
        protected set

    /** Why nothing may be written now ([dev.saveswap.app.engine.Engine.writeBlock]); picking is off while it is set. */
    var block: String? by mutableStateOf(engine.writeBlock(opened))
        private set

    val list = LazyListState()
    val focus = FocusMemory()

    /** One sentence above the pick buttons: what to pick. */
    protected abstract val intro: String

    /** Where the save is on the PC and how to copy it (design §5.9), as label and value pairs. */
    protected abstract val hints: List<Pair<String, String>>

    private var staged: StagedSource? = null

    /** Zips inside the pick, staged while planning; they go with it. */
    private val inner = ArrayList<StagedSource>()

    /** Set once the screen is popped, under [inner]'s lock. */
    private var gone = false
    private var job: Job? = null

    /** A ticket ready while another rail section was showing; it opens when this screen shows again. */
    private var pending: WriteJob? = null

    /** The app's cache, where zips inside a pick are staged. */
    private var cacheDir: File? = null

    /** What to do with a staged pick, inside the screen's job: [refuse], plan and [handOver], or let the user choose. */
    protected abstract suspend fun onStaged(pick: StagedSource)

    /** The user chose [key] from a [PickStep.Choose]. */
    protected abstract fun choose(key: String)

    fun pickFile(uri: Uri, cache: File) = start(cache) { engine.stageFile(uri) }

    fun pickFolder(uri: Uri, cache: File) = start(cache) { engine.stageFolder(uri) }

    private fun start(cache: File, stage: suspend () -> StagedSource) {
        cacheDir = cache
        launchStep("SaveSwap can't open what you picked") {
            release()
            step = PickStep.Working("Reading what you picked…")
            val self = coroutineContext.job
            // Staging always finishes, so the copy is either kept for this flow or closed, never left in the cache.
            val pick = withContext(NonCancellable) { stage().also { if (self.isActive) staged = it else closeLater(listOf(it)) } }
            ensureActive()
            onStaged(pick)
        }
    }

    /**
     * Runs [work] as the screen's one job, cancelling the last. A failure ends the flow as [PickStep.Refused] titled
     * [failTitle], with the exception's message (a refusal's reason, written for the user), or goes to [onFail],
     * which keeps the pick, when given.
     */
    protected fun launchStep(failTitle: String, onFail: ((PickStep.Refused) -> Unit)? = null, work: suspend CoroutineScope.() -> Unit) {
        job?.cancel()
        job = scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A newer job owns the screen once this one is cancelled.
                ensureActive()
                closeLater(takeInner())
                val refused = PickStep.Refused(failTitle, Format.problem(e))
                if (onFail != null) onFail(refused) else refuse(refused.title, refused.body)
            }
        }
    }

    /** Ends the flow without a write: says why and closes the pick. */
    protected fun refuse(title: String, body: String?) {
        step = PickStep.Refused(title, body)
        release()
    }

    /** The staged pick, from [staged] until the flow ends. */
    protected fun pick(): StagedSource = checkNotNull(staged) { "Nothing is staged" }

    /** Stages something inside the pick (a backup zip in a Ludusavi game folder); it is closed with the pick. */
    protected fun stageInner(stage: (File) -> StagedSource): StagedSource {
        val zip = stage(checkNotNull(cacheDir) { "No cache folder" })
        // Planning runs on after Back; nothing would close a zip it stages then.
        val kept = synchronized(inner) { !gone && inner.add(zip) }
        if (!kept) {
            zip.close()
            throw CancellationException("The screen was closed")
        }
        return zip
    }

    /** Hands the pick to the ticket [build] makes, which closes it from then on, and replaces this screen with it. */
    protected fun handOver(build: (Closeable) -> WriteJob) {
        val all = takeInner() + pick()
        staged = null
        pending = build(Closeable { all.forEach(Closeable::close) })
        openPending()
    }

    private fun openPending() {
        val ticket = pending ?: return
        // Replace works on the section showing now, which may not be this screen's.
        if (nav.current !== this) return
        pending = null
        nav.replace(ApplyModel(app, ticket))
    }

    private fun takeInner(): List<StagedSource> = synchronized(inner) { inner.toList().also { inner.clear() } }

    /**
     * Deletes [copies] on IO, in the app's scope so it outlives this screen: a pick holds up to 50,000 files, too many
     * to delete on the main thread. Each copy is closed once, here.
     */
    private fun closeLater(copies: List<Closeable>) {
        if (copies.isEmpty()) return
        app.scope.launch(Dispatchers.IO) {
            for (copy in copies) {
                try {
                    copy.close()
                } catch (e: Exception) {
                    // left for the cache cleanup at the next start
                }
            }
        }
    }

    private fun release() {
        val all = takeInner() + listOfNotNull(staged)
        staged = null
        closeLater(all)
    }

    override fun onResume() {
        block = engine.writeBlock(opened)
    }

    override fun onPop() {
        super.onPop()
        synchronized(inner) { gone = true }
        release()
        // A ticket that never opened still owns its copy; nothing else will close it.
        closeLater(listOfNotNull((pending as? WriteJob.Write)?.staged))
        pending = null
    }

    @Composable
    override fun Content() {
        val cache = LocalContext.current.cacheDir
        val picker = rememberSourcePicker(onFile = { pickFile(it, cache) }, onFolder = { pickFolder(it, cache) })
        LaunchedEffect(Unit) {
            block = engine.writeBlock(opened)
            openPending()
        }
        PickScreen(step, block, intro, hints, picker, list, focus, ::choose, writing = engine.busy)
    }
}

private const val PICK_FILE = "pick-file"
private const val PICK_FOLDER = "pick-folder"

/**
 * A pick flow's body: what to pick, the two pickers (first focus), where the flow stands, the rows to choose from,
 * and where the save is on the PC. [block] turns the pickers off and says why; so does [writing], while another
 * change is written.
 */
@Composable
fun PickScreen(
    step: PickStep,
    block: String?,
    intro: String,
    hints: List<Pair<String, String>>,
    picker: SourcePicker,
    list: LazyListState,
    focus: FocusMemory,
    onChoose: (String) -> Unit,
    writing: Boolean = false,
) {
    val canPick = block == null && !writing
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(RowGap)) {
        // Focusable so the D-pad can scroll back up to it; it leads while the pickers are off.
        if (block != null) item("block") { ReadOnlyNotice(block, Modifier.initialFocus().focusRing().focusable()) }
        if (writing) item("writing") { WritingNotice(if (block == null) Modifier.initialFocus() else Modifier) }
        item("intro") { Text(intro, style = MaterialTheme.typography.bodyLarge, color = Palette.Ink) }
        // A new item once the change is written, so the pickers take the D-pad back from the notice.
        item(if (writing) "pick-waiting" else "pick") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Pick a file or zip", picker::pickFile, Modifier.focusSlot(focus, PICK_FILE, first = true), icon = Ic.file, enabled = canPick)
                SecondaryButton("Pick a folder", picker::pickFolder, Modifier.focusSlot(focus, PICK_FOLDER, first = false), icon = Ic.folder, enabled = canPick)
            }
        }
        when (step) {
            PickStep.Waiting -> {}
            is PickStep.Working -> item("working") { Loading(step.text) }
            is PickStep.Refused -> item("refused") { Notice(step.title, body = step.body, tone = Tone.RED) }
            is PickStep.Choose -> {
                item("heading") { GroupHeading(step.heading) }
                step.working?.let { item("working") { Loading(it) } }
                step.problem?.let { item("problem") { Notice(it.title, body = it.body, tone = Tone.RED) } }
                items(step.rows, key = { "row:" + it.key }) { row -> ChoiceListRow(row, focus, enabled = block == null, onChoose) }
            }
        }
        if (hints.isNotEmpty()) {
            item("hints") {
                // Focusable so the D-pad can scroll down to it.
                Column(Modifier.fillMaxWidth().focusRing().focusable(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GroupHeading("On your PC")
                    Facts(hints, labelWidth = 128.dp)
                }
            }
        }
    }
}

@Composable
private fun ChoiceListRow(row: ChoiceRow, focus: FocusMemory, enabled: Boolean, onChoose: (String) -> Unit) {
    val problem = row.problem
    ListRow(
        row.title,
        onClick = if (problem == null) ({ onChoose(row.key) }) else null,
        modifier = Modifier.focusSlot(focus, "row:" + row.key, first = false),
        supporting = problem ?: row.detail,
        enabled = enabled,
        focusable = problem != null,
        trailing = {
            if (problem != null) StockChip("Can't use", Tone.RED, icon = Ic.error) else row.chip?.let { StockChip(it, Tone.NEUTRAL) }
            row.meta.forEach { Meta(it, width = 88.dp) }
        },
    )
}

/** Why this screen only reads: the engine's reason, as an access notice. */
@Composable
fun ReadOnlyNotice(reason: String, modifier: Modifier = Modifier) {
    Notice("Writes are off for now", modifier, body = reason, tone = Tone.BLUE, icon = Ic.lock)
}
