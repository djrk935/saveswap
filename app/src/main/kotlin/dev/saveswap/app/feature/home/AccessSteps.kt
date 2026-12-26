package dev.saveswap.app.feature.home

import android.content.ActivityNotFoundException
import android.content.Context
import dev.saveswap.app.access.AllFilesAccess
import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.ui.Format
import rikka.shizuku.Shizuku

/** Opens Android's All files access switch for SaveSwap. The screen re-reads in onResume when the user comes back. */
internal fun openAllFilesAccess(context: Context, app: AppContext) {
    try {
        context.startActivity(AllFilesAccess.requestIntent(context))
    } catch (e: ActivityNotFoundException) {
        app.say("Open Android Settings › Apps › Special app access › All files access, and turn it on for SaveSwap.")
    }
}

/** Asks Shizuku to allow SaveSwap. Shizuku shows its own prompt; the answer reloads the screen (AppViewModel). */
internal fun askShizuku(app: AppContext) {
    try {
        // After "Deny and don't ask again" Shizuku shows no prompt, so say where the answer can be changed.
        if (Shizuku.shouldShowRequestPermissionRationale()) {
            app.say("Shizuku is set to deny SaveSwap. Open Shizuku and allow SaveSwap in its list of apps.")
        } else {
            ShizukuAccess.requestPermission()
        }
    } catch (e: Exception) {
        app.say(Format.problem(e))
    }
}

/** Whether Shizuku's own app is installed and can be opened. */
internal fun canOpenShizuku(context: Context): Boolean =
    context.packageManager.getLaunchIntentForPackage(ShizukuAccess.MANAGER_PACKAGE) != null

/** Opens Shizuku's own app, where it is started with Wireless debugging. */
internal fun openShizuku(context: Context, app: AppContext) {
    val intent = context.packageManager.getLaunchIntentForPackage(ShizukuAccess.MANAGER_PACKAGE)
    if (intent == null) {
        app.say("Install Shizuku first, then start it with Wireless debugging.")
        return
    }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        app.say(Format.problem(e))
    }
}
