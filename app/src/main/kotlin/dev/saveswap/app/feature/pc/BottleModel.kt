package dev.saveswap.app.feature.pc

import androidx.compose.runtime.Composable
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.components.EmptyState
import dev.saveswap.core.pc.Bottle

/** One bottle: Steam-emulator saves, Ludusavi restore, Steam-emulator import. Placeholder: the constructor is fixed, the rest is built in wave 3. */
class BottleModel(app: AppContext, val opened: Opened, val bottle: Bottle) : Dest(app) {
    override val title: String get() = bottle.label

    @Composable
    override fun Content() {
        EmptyState(title)
    }
}
