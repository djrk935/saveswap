package dev.saveswap.app.feature.emulator

import androidx.compose.runtime.Composable
import dev.saveswap.app.engine.DataRootView
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.components.EmptyState
import dev.saveswap.core.model.SaveUnit

/** One game's save: Replace, Export, Undo, and "On your PC" hints. Placeholder: the constructor is fixed, the rest is built in wave 3. */
class GameModel(app: AppContext, val opened: Opened, val root: DataRootView, val unit: SaveUnit) : Dest(app) {
    override val title: String get() = unit.name ?: unit.key

    @Composable
    override fun Content() {
        EmptyState(title)
    }
}
