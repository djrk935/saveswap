package dev.saveswap.app.feature.emulator

import android.Manifest
import android.app.AppOpsManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import dev.saveswap.app.access.AllFilesAccess
import dev.saveswap.app.access.RouteState
import dev.saveswap.app.access.Status
import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.app.engine.DataRootView
import dev.saveswap.app.engine.Engine
import dev.saveswap.app.engine.Opened
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Dest
import dev.saveswap.app.ui.theme.SaveSwapTheme
import dev.saveswap.core.fs.LocalVfs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment

/** Add a save shown again through the rail reads the write block afresh. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddSaveModelTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun showingAgainPicksUpTheWritesSwitchTurnedOnInSettings() {
        val context = RuntimeEnvironment.getApplication()
        // Robolectric starts without shared storage, which All files access is checked against.
        ShadowEnvironment.addExternalDir("emulated")
        val op = checkNotNull(AppOpsManager.permissionToOp(Manifest.permission.MANAGE_EXTERNAL_STORAGE))
        shadowOf(context.getSystemService(AppOpsManager::class.java)).setMode(op, context.applicationInfo.uid, context.packageName, AppOpsManager.MODE_ALLOWED)
        assertTrue(AllFilesAccess.isGranted())
        val engine = Engine(context)
        val app = AppContext(engine, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) { a, _ ->
            object : Dest(a) {
                override val title: String get() = "Emulators"

                @Composable
                override fun Content() {
                }
            }
        }
        val entry = engine.catalog.emulators.first { it.id == "ppsspp" }
        val opened = Opened(InstalledEmulator(entry, "org.ppsspp.ppsspp", "PPSSPP"), RouteState(entry.routes[0], Status.READY), emptyList(), emptyList())
        val model = AddSaveModel(app, opened, DataRootView(LocalVfs(context.filesDir), "PSP", null, emptyList()))
        // PPSSPP's route isn't checked on a Thor yet, and "Write through unchecked routes" is off.
        assertNotNull(model.ui.block)
        // Turned on in the Settings section, which resumes nothing; then back to Emulators through the rail.
        engine.prefs.allowUnverifiedWrites = true
        compose.setContent { SaveSwapTheme { model.Content() } }
        compose.waitForIdle()
        assertNull(model.ui.block)
    }
}
