package dev.saveswap.app.feature.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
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
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.Ic
import dev.saveswap.app.ui.components.EmptyState
import dev.saveswap.app.ui.components.Loading
import dev.saveswap.app.ui.components.RowGap
import dev.saveswap.app.ui.components.ScreenPadding
import dev.saveswap.app.ui.theme.FocusMemory
import dev.saveswap.app.ui.theme.Palette
import dev.saveswap.app.ui.theme.focusRing
import dev.saveswap.app.ui.theme.focusSlot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One bundled licence in full, opened from Settings. */
class LicenceModel(app: AppContext, private val licence: Licence) : Dest(app) {
    override val title: String get() = licence.title
    override val subtitle: String get() = "${licence.what} · ${licence.licence}"

    var parts by mutableStateOf<List<LicencePart>?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val list = LazyListState()
    val focus = FocusMemory()

    @Composable
    override fun Content() {
        val assets = LocalContext.current.assets
        LaunchedEffect(Unit) {
            if (parts != null) return@LaunchedEffect
            try {
                parts = withContext(Dispatchers.IO) { assets.open(licence.asset).bufferedReader().use { licenceParts(it.readText()) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = Format.problem(e)
            }
        }
        LicenceScreen(parts, error, list, focus)
    }
}

/** A licence as paragraphs; each takes focus, so the D-pad scrolls through all of it. */
@Composable
fun LicenceScreen(parts: List<LicencePart>?, error: String?, list: LazyListState, focus: FocusMemory) {
    when {
        parts != null -> LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = ScreenPadding,
            verticalArrangement = Arrangement.spacedBy(RowGap),
        ) {
            itemsIndexed(parts) { i, part ->
                Text(
                    part.text,
                    Modifier
                        .focusSlot(focus, i, first = i == 0)
                        .focusRing()
                        .focusable()
                        .widthIn(max = 680.dp)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    style = if (part.heading) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                    color = if (part.heading) Palette.Ink else Palette.Ink2,
                )
            }
        }
        error != null -> EmptyState("Couldn't open the licence", body = error, icon = Ic.error)
        else -> Loading("Opening the licence…")
    }
}
