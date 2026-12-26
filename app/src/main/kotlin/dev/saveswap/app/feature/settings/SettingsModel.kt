package dev.saveswap.app.feature.settings

import androidx.compose.runtime.Composable
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.components.EmptyState

/** Settings: access (All files, Shizuku), the unchecked-routes switch (rule 8), about and licences. Placeholder: the constructor is fixed, the rest is built in wave 3. */
class SettingsModel(app: AppContext) : Dest(app) {
    override val title: String get() = "Settings"

    @Composable
    override fun Content() {
        EmptyState(title)
    }
}
