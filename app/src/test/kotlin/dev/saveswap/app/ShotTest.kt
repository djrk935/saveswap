package dev.saveswap.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import dev.saveswap.app.ui.theme.SaveSwapTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The Thor's 1920×1080 top screen at its two likely densities: layouts must hold from 731×411 dp to 960×540 dp. */
const val THOR_SMALL = "w731dp-h411dp-land-420dpi"
const val THOR_LARGE = "w960dp-h540dp-land-xhdpi"

/**
 * Base for screenshot tests: Robolectric with real rendering, at [THOR_SMALL]; a test annotated
 * `@Config(qualifiers = THOR_LARGE)` renders at the other size. [shoot] writes app/build/screens/<name>-<width>dp.png
 * for review. Screens render through their stateless composable with sample data, inside ShellFrame. [act] runs
 * after the first frame and before the capture (move focus, open a dialog). With [keyboard], Compose is in the
 * D-pad's input mode, so clickables take focus and the focus ring can be shown. A dialog is its own window: the
 * shot holds only the dialog, on white. A text field inside a dialog never lets Robolectric idle, so such a dialog
 * can't be shot; shoot the screen behind it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = THOR_SMALL)
abstract class ShotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    fun shoot(name: String, keyboard: Boolean = false, act: () -> Unit = {}, content: @Composable () -> Unit) {
        compose.setContent {
            SaveSwapTheme {
                if (keyboard) CompositionLocalProvider(LocalInputModeManager provides KeyboardMode, content = content) else content()
            }
        }
        compose.waitForIdle()
        act()
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val width = RuntimeEnvironment.getApplication().resources.configuration.screenWidthDp
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "$name-${width}dp.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

/**
 * The D-pad's input mode. On a device a D-pad press leaves touch mode through ViewRootImpl; test key events skip
 * ViewRootImpl, so screenshot tests provide the mode Compose reads instead.
 */
@OptIn(ExperimentalComposeUiApi::class)
private object KeyboardMode : InputModeManager {
    override val inputMode: InputMode get() = InputMode.Keyboard

    override fun requestInputMode(inputMode: InputMode): Boolean = inputMode == InputMode.Keyboard
}
