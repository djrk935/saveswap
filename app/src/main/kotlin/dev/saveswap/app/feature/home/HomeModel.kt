package dev.saveswap.app.feature.home

import androidx.compose.runtime.Composable
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.components.EmptyState

/** Emulators, the home screen (design §5.1): installed emulators, their status and the one fix for each blocked one. Placeholder: the constructor is fixed, the rest is built in wave 3. */
class HomeModel(app: AppContext) : Dest(app) {
    override val title: String get() = "SaveSwap"

    @Composable
    override fun Content() {
        EmptyState(title)
    }
}
