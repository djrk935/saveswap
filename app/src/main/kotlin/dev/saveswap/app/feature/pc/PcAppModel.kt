package dev.saveswap.app.feature.pc

import androidx.compose.runtime.Composable
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.components.EmptyState

/** A PC app (GameHub Lite, Winlator): its bottles. Placeholder: the constructor is fixed, the rest is built in wave 3. */
class PcAppModel(app: AppContext, val emu: InstalledEmulator) : Dest(app) {
    override val title: String get() = emu.entry.displayName

    @Composable
    override fun Content() {
        EmptyState(title)
    }
}
