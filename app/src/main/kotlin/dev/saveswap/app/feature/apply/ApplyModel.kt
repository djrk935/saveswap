package dev.saveswap.app.feature.apply

import androidx.compose.runtime.Composable
import dev.saveswap.app.engine.WriteJob
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.components.EmptyState

/** The ticket: preview (From, To, backup stub), the emulator-closed check, the write, the result and Undo. Placeholder: the constructor is fixed, the rest is built in wave 3. */
class ApplyModel(app: AppContext, val job: WriteJob) : Dest(app) {
    override val title: String get() = job.action

    @Composable
    override fun Content() {
        EmptyState(title)
    }
}
