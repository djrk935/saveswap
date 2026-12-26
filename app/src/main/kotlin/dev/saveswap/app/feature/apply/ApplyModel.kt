package dev.saveswap.app.feature.apply

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.saveswap.app.access.AllFilesAccess
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.TicketField
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pipeline.PipelineResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/**
 * The ticket for one write (design §5.1 Replace preview, §5.4 steps 4 to 9): FROM, TO and the backup stub, the
 * emulator-closed check (rule 4), the write itself through [dev.saveswap.app.engine.Engine.run], and its result.
 * The write runs in the app's scope, so leaving the screen can't cancel it; Back is held while it runs. The staged
 * source of a [WriteJob.Write] is closed when the screen goes away, or when the write ends if that comes later.
 */
class ApplyModel(app: AppContext, val job: WriteJob) : Dest(app), ApplyActions {
    override val title: String get() = job.action

    override val subtitle: String get() = job.opened.name

    private val name = job.opened.name
    private val plan = (job as? WriteJob.Write)?.plan
    private val kind = when (job) {
        is WriteJob.Write -> if (job.plan.target.exists) JobKind.REPLACE else JobKind.ADD
        is WriteJob.Undo -> JobKind.UNDO
        is WriteJob.Restore -> JobKind.RESTORE
    }
    private val fromField = when (job) {
        is WriteJob.Write -> TicketField("FROM", job.fromLabel, job.fromDetail)
        is WriteJob.Undo -> backupField(job.backup.file)
        is WriteJob.Restore -> backupField(job.backup.file)
    }
    private val isCard = when (job) {
        is WriteJob.Write -> job.plan.target.kind == UnitKind.CARD
        is WriteJob.Undo -> job.target.kind == UnitKind.CARD
        is WriteJob.Restore -> job.backup.manifest?.kind == UnitKind.CARD
    }

    private val warning = planWarning(kind, isCard, plan?.warnings.orEmpty())
    private val icon = when (kind) {
        JobKind.UNDO -> Ic.undo
        JobKind.ADD -> Ic.add
        else -> Ic.restore
    }

    private var phase by mutableStateOf(ApplyPhase.PREVIEW)
    private var block by mutableStateOf<ApplyBlock?>(null)
    private var closed by mutableStateOf(ClosedState.CHECKING)
    private var confirmedClosed by mutableStateOf(false)
    private var closing by mutableStateOf(false)
    private var lead by mutableStateOf(ApplyLead.NONE)
    private var askSecond by mutableStateOf(false)
    private var result by mutableStateOf<ApplyResult?>(null)
    private var backup by mutableStateOf<File?>(null)

    /** The one check (or close) in flight; a newer one cancels it, so a late answer can't overwrite a newer state. */
    private var checkJob: Job? = null
    private var writing = false
    private var popped = false

    val ui: ApplyUi
        get() = ApplyUi(
            action = job.action,
            emulator = name,
            fields = listOf(fromField, TicketField("TO", job.toLabel, job.toDetail)),
            stub = stubFor(job.backupFolder, backup),
            phase = phase,
            warning = warning,
            block = block,
            closed = closed,
            confirmedClosed = confirmedClosed,
            closing = closing,
            lead = lead,
            result = result,
            lines = (job as? WriteJob.Write)?.lines.orEmpty(),
            askSecond = if (askSecond) secondLook(warning) else null,
            icon = icon,
        )

    @Composable
    override fun Content() {
        // Each time the ticket comes into view (first open, back from Settings through the rail), re-read its gates.
        LaunchedEffect(Unit) { refresh() }
        BackHandler(enabled = phase == ApplyPhase.WORKING) {}
        val context = LocalContext.current
        val launch = remember { context.packageManager.getLaunchIntentForPackage(job.opened.emu.packageId) }
        ApplyScreen(ui, this, onOpenEmulator = launch?.let { intent -> { open(context, intent) } })
    }

    /** Back from another app: the emulator may have started, and a "closed" the user confirmed is stale. */
    override fun onResume() = refresh()

    override fun onPop() {
        super.onPop()
        popped = true
        if (!writing) closeStaged()
    }

    /** Re-reads the gates and drops a ticked "closed": the emulator may have started while the ticket was out of view. */
    private fun refresh() {
        if (phase != ApplyPhase.PREVIEW) return
        confirmedClosed = false
        // Opened.writable was read at open; the switch for unchecked routes may have been turned off since (rule 8).
        val opened = with(job.opened) { Opened(emu, route, roots, notes, writable && engine.canWrite(route.route)) }
        block = engine.writeBlock(opened)?.let { blockNotice(job.action, name, it, access = !AllFilesAccess.isGranted()) }
        if (block != null) {
            checkJob?.cancel()
            closing = false
            lead = ApplyLead.SETTINGS
            return
        }
        check { engine.isRunning(job.opened) }
    }

    /** Runs [step], which answers whether the emulator runs, as the screen's one check. */
    private fun check(step: suspend () -> Boolean?) {
        checkJob?.cancel()
        checkJob = scope.launch {
            closed = when (step()) {
                true -> ClosedState.RUNNING
                false -> ClosedState.CLOSED
                null -> ClosedState.ASK
            }
            closing = false
            lead = leadFor(blocked = false, closed = closed, confirmed = confirmedClosed)
        }
    }

    override fun confirmClosed(confirmed: Boolean) {
        if (phase == ApplyPhase.PREVIEW) confirmedClosed = confirmed
    }

    override fun closeEmulator() {
        if (closing || phase != ApplyPhase.PREVIEW) return
        closing = true
        check {
            val failed = try {
                engine.forceStop(job.opened)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Format.problem(e)
            }
            engine.isRunning(job.opened).also { running ->
                if (running == true) {
                    app.say(if (failed != null) "Couldn't close $name: $failed" else "$name is still running. Close it from Recents, then try again.")
                }
            }
        }
    }

    override fun act() {
        if (!ui.canAct) return
        if (plan?.needsSecondConfirm == true) askSecond = true else write()
    }

    override fun confirmSecond() {
        askSecond = false
        if (ui.canAct) write()
    }

    override fun dismissSecond() {
        askSecond = false
    }

    private fun write() {
        checkJob?.cancel()
        closing = false
        phase = ApplyPhase.WORKING
        lead = ApplyLead.NONE
        writing = true
        val confirmed = confirmedClosed
        app.scope.launch {
            var outcome: PipelineResult? = null
            var crash: String? = null
            try {
                outcome = engine.run(job, confirmed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                crash = Format.problem(e)
            } finally {
                writing = false
                if (popped) closeStaged()
            }
            val ended = resultFor(job.action, kind, job.backupFolder, outcome, crash)
            backup = outcome?.backup
            result = ended
            phase = ApplyPhase.RESULT
            lead = ApplyLead.DONE
            // The user moved on (Back by touch, or another section): the result still reaches them.
            if (nav.current !== this@ApplyModel) app.say(summary(ended, job.toLabel))
        }
    }

    override fun retry() {
        if (phase != ApplyPhase.RESULT || result?.canRetry != true) return
        result = null
        backup = null
        phase = ApplyPhase.PREVIEW
        lead = ApplyLead.NONE
        refresh()
    }

    override fun cancel() {
        if (phase == ApplyPhase.PREVIEW && nav.current === this) nav.pop()
    }

    override fun done() {
        if (nav.current === this) nav.pop()
    }

    override fun openSettings() = nav.select(Section.SETTINGS)

    override fun openBackups() = nav.select(Section.BACKUPS)

    private fun open(context: Context, intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            app.say("Can't open $name: ${Format.problem(e)}")
        } catch (e: SecurityException) {
            app.say("Can't open $name: ${Format.problem(e)}")
        }
    }

    private fun closeStaged() {
        val staged = (job as? WriteJob.Write)?.staged ?: return
        app.scope.launch(Dispatchers.IO) {
            try {
                staged.close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // left for the cache cleanup at the next start
            }
        }
    }
}
