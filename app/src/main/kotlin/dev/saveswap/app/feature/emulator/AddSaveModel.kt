package dev.saveswap.app.feature.emulator

import androidx.compose.runtime.Composable
import dev.saveswap.app.engine.DataRootView
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.components.EmptyState

/** Add a save for a game the emulator has no save for yet (design §5.4 add mode). Placeholder: the constructor is fixed, the rest is built in wave 3. */
class AddSaveModel(app: AppContext, val opened: Opened, val root: DataRootView) : Dest(app) {
    override val title: String get() = "Add a save"

    @Composable
    override fun Content() {
        EmptyState(title)
    }
}
