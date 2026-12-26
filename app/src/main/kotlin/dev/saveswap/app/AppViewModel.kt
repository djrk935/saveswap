package dev.saveswap.app

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.saveswap.app.engine.Engine
import dev.saveswap.app.feature.backups.BackupsModel
import dev.saveswap.app.feature.home.HomeModel
import dev.saveswap.app.feature.settings.SettingsModel
import dev.saveswap.app.nav.AppContext
import dev.saveswap.app.nav.Section
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

/** Holds the app (engine, back stacks, screens) across configuration changes. */
class AppViewModel(application: Application) : AndroidViewModel(application) {
    val app = AppContext(Engine(application), viewModelScope) { ctx, section ->
        when (section) {
            Section.EMULATORS -> HomeModel(ctx)
            Section.BACKUPS -> BackupsModel(ctx)
            Section.SETTINGS -> SettingsModel(ctx)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var started = false

    // Shizuku calls these on its own threads; screens re-read on the main thread.
    private val onBinder = Shizuku.OnBinderReceivedListener { main.post(::refresh) }
    private val onBinderDead = Shizuku.OnBinderDeadListener { main.post(::refresh) }
    private val onPermission = Shizuku.OnRequestPermissionResultListener { _, _ -> main.post(::refresh) }

    init {
        val leftovers = app.engine.cacheLeftovers()
        viewModelScope.launch(Dispatchers.IO) { app.engine.deleteLeftovers(leftovers) }
        viewModelScope.launch {
            try {
                app.engine.settleInterrupted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Every write settles it first too, and says why when it still can't.
            }
        }
        Shizuku.addBinderReceivedListener(onBinder)
        Shizuku.addBinderDeadListener(onBinderDead)
        Shizuku.addRequestPermissionResultListener(onPermission)
    }

    /** The activity is in front again. Its first resume is the start, which the screens load anyway. */
    fun onResume() {
        if (started) refresh() else started = true
    }

    private fun refresh() = app.nav.current.onResume()

    override fun onCleared() {
        Shizuku.removeBinderReceivedListener(onBinder)
        Shizuku.removeBinderDeadListener(onBinderDead)
        Shizuku.removeRequestPermissionResultListener(onPermission)
        main.removeCallbacksAndMessages(null)
    }
}
