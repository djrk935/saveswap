package dev.saveswap.app.access

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import dev.saveswap.BuildConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Shizuku: runs [FileService] as the shell user, which can read and write Android/data but not
 * /data/data. Free, no root, but it must be started through Wireless debugging (design §3).
 */
object ShizukuAccess {
    enum class State { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, READY }

    const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"
    const val PERMISSION_REQUEST_CODE = 4127

    private val mutex = Mutex()
    @Volatile private var service: IFileService? = null

    fun state(context: Context): State {
        val installed = try {
            context.packageManager.getPackageInfo(MANAGER_PACKAGE, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
        return when {
            !Shizuku.pingBinder() -> if (installed) State.NOT_RUNNING else State.NOT_INSTALLED
            Shizuku.isPreV11() -> State.NOT_RUNNING
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> State.NO_PERMISSION
            else -> State.READY
        }
    }

    /** Asks Shizuku for permission; the answer arrives through [Shizuku.addRequestPermissionResultListener]. */
    fun requestPermission() = Shizuku.requestPermission(PERMISSION_REQUEST_CODE)

    private fun args(context: Context) = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, FileService::class.java.name),
    ).daemon(false).processNameSuffix("files").debuggable(BuildConfig.DEBUG).version(BuildConfig.VERSION_CODE)

    /** The bound file service; binds on first use. Requires [State.READY]. */
    suspend fun service(context: Context): IFileService = mutex.withLock {
        service?.takeIf { it.asBinder().pingBinder() }?.let { return it }
        check(state(context) == State.READY) { "Shizuku isn't ready" }
        val bound = suspendCancellableCoroutine { cont ->
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    if (binder != null && binder.pingBinder() && cont.isActive) {
                        cont.resume(IFileService.Stub.asInterface(binder))
                    } else if (cont.isActive) {
                        cont.resumeWithException(IllegalStateException("The Shizuku file service didn't start"))
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    service = null
                }
            }
            Shizuku.bindUserService(args(context), connection)
        }
        service = bound
        bound
    }
}
