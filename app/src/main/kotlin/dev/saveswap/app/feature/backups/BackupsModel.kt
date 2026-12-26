package dev.saveswap.app.feature.backups

import androidx.compose.runtime.Composable
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.components.EmptyState

/** Backups: every stub, Restore and Delete. Placeholder: the constructor is fixed, the rest is built in wave 3. */
class BackupsModel(app: AppContext) : Dest(app) {
    override val title: String get() = "Backups"

    @Composable
    override fun Content() {
        EmptyState(title)
    }
}
