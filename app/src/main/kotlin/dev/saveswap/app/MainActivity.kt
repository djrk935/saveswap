package dev.saveswap.app

import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dev.saveswap.app.ui.components.AppShell
import dev.saveswap.app.ui.theme.SaveSwapTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent { SaveSwapTheme { AppShell(vm.app) } }
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }

    /*
     * Gamepad A presses (it is sent on as D-pad centre, which Compose clickables answer) and B goes back, here
     * rather than through each device's key-map fallbacks. These run only for keys the screen left unhandled. B
     * calls the back dispatcher directly: a made-up BACK key would skip the predictive-back path.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> {
            window.superDispatchKeyEvent(event.remapped(KeyEvent.KEYCODE_DPAD_CENTER))
            true
        }
        KeyEvent.KEYCODE_BUTTON_B -> true
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> {
            window.superDispatchKeyEvent(event.remapped(KeyEvent.KEYCODE_DPAD_CENTER))
            true
        }
        KeyEvent.KEYCODE_BUTTON_B -> {
            if (!event.isCanceled) onBackPressedDispatcher.onBackPressed()
            true
        }
        else -> super.onKeyUp(keyCode, event)
    }

    private fun KeyEvent.remapped(code: Int) =
        KeyEvent(downTime, eventTime, action, code, repeatCount, metaState, deviceId, scanCode, flags, source)
}
