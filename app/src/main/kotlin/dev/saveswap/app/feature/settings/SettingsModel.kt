package dev.saveswap.app.feature.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import dev.saveswap.BuildConfig
import dev.saveswap.app.access.AllFilesAccess
import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.feature.home.askShizuku
import dev.saveswap.app.feature.home.canOpenShizuku
import dev.saveswap.app.feature.home.openAllFilesAccess
import dev.saveswap.app.feature.home.openShizuku
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.theme.FocusMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings (design §5.3, rule 8): All files access and Shizuku with the step that turns each on, the switch for
 * writing through unchecked routes, the folders and grants SaveSwap keeps, and about with the bundled licences.
 */
class SettingsModel(app: AppContext) : Dest(app) {
    override val title: String get() = "Settings"

    var ui by mutableStateOf<SettingsUi?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var dialog by mutableStateOf<SettingsDialog?>(null)
        private set
    val list = LazyListState()
    val focus = FocusMemory()

    /** Bumped on resume; the composition re-reads, since reading grants and Shizuku needs its Context. */
    private var resumed by mutableIntStateOf(0)
    private var job: Job? = null

    override fun onResume() {
        resumed++
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        LaunchedEffect(resumed) { load(context.applicationContext) }
        SettingsScreen(
            ui,
            error,
            list,
            focus,
            onAllFiles = { openAllFilesAccess(context, app) },
            onAllowShizuku = { askShizuku(app) },
            onOpenShizuku = { openShizuku(context, app) },
            onUnchecked = { on -> if (on) dialog = SettingsDialog.Unchecked else setUnchecked(context.applicationContext, false) },
            onRemove = { dialog = SettingsDialog.Remove(it) },
            onLicence = { nav.push(LicenceModel(app, it)) },
            onRetry = { load(context.applicationContext) },
        )
        dialog?.let { d ->
            SettingsDialogs(
                d,
                onTurnOnUnchecked = {
                    dialog = null
                    setUnchecked(context.applicationContext, true)
                },
                onRemove = { kept ->
                    dialog = null
                    remove(context.applicationContext, kept)
                },
                onDismiss = { dialog = null },
            )
        }
    }

    /** Reads everything again. A newer load cancels this one, so a late result never replaces a newer one. */
    private fun load(context: Context) {
        job?.cancel()
        if (ui == null) error = null
        job = scope.launch {
            try {
                val installed = engine.installed()
                ui = withContext(Dispatchers.IO) {
                    SettingsUi(
                        allFiles = AllFilesAccess.isGranted(),
                        shizuku = ShizukuAccess.state(context),
                        canOpenShizuku = canOpenShizuku(context),
                        unchecked = engine.prefs.allowUnverifiedWrites,
                        kept = keptRows(installed, engine.prefs::pickedFolders, held(context)),
                        version = BuildConfig.VERSION_NAME,
                        files = engine.saveSwapDir.path,
                    )
                }
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (ui == null) error = Format.problem(e) else app.say(Format.problem(e))
            }
        }
    }

    private fun held(context: Context): List<HeldGrant> = context.contentResolver.persistedUriPermissions.map {
        HeldGrant(it.uri.toString(), it.uri.authority.orEmpty(), it.isReadPermission, it.isWritePermission)
    }

    private fun setUnchecked(context: Context, on: Boolean) {
        engine.prefs.allowUnverifiedWrites = on
        ui = ui?.copy(unchecked = on)
        // A load already under way read the old value; reloading cancels it before it can show that value.
        load(context)
    }

    private fun remove(context: Context, kept: Kept) {
        try {
            when (kept) {
                is Kept.Folder -> engine.prefs.removePickedFolder(kept.emulatorKey, kept.path)
                is Kept.Grant -> {
                    val modes = (if (kept.read) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                        (if (kept.write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                    context.contentResolver.releasePersistableUriPermission(kept.uri.toUri(), modes)
                }
            }
        } catch (e: Exception) {
            app.say(Format.problem(e))
        }
        load(context)
    }
}
