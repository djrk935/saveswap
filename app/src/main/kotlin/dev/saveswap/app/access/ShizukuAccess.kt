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
import kotlinx.coroutines.withTimeoutOrNull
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

    /** How long a bind may wait for the file service to start [GUESS: a cold start takes a few seconds]. */
    private const val BIND_TIMEOUT_MS = 15_000L

    private val mutex = Mutex()
    @Volatile private var service: IFileService? = null

    /** The application context of the first bind, so [rebind] can bind again for a caller that has none. */
    @Volatile private var appContext: Context? = null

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

    /** The bound file service while it is alive, without binding or waiting; null before the first bind and once it died. */
    fun current(): IFileService? = service?.takeIf { it.asBinder().isBinderAlive }

    /** [service] with the first bind's context, after the file service restarted; null before any bind. */
    suspend fun rebind(): IFileService? = appContext?.let { service(it) }

    /**
     * The bound file service; binds on first use, and again once it died. Requires [State.READY]. Throws
     * IllegalStateException when the service doesn't start within [BIND_TIMEOUT_MS] or stops before it connects.
     */
    suspend fun service(context: Context): IFileService = mutex.withLock {
        if (appContext == null) appContext = context.applicationContext
        service?.takeIf { it.asBinder().pingBinder() }?.let { return it }
        check(state(context) == State.READY) { "Shizuku isn't ready" }
        // Not withTimeout: its exception is a CancellationException, which callers pass on instead of handling.
        val bound = withTimeoutOrNull(BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine<IFileService> { cont ->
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
                        // A service that dies before it connects is reported only here.
                        if (cont.isActive) cont.resumeWithException(IllegalStateException("The Shizuku file service stopped"))
                    }
                }
                Shizuku.bindUserService(args(context), connection)
                // A bind given up on (timed out, or its caller left) must not start the service later, unseen.
                cont.invokeOnCancellation {
                    try {
                        Shizuku.unbindUserService(args(context), connection, true)
                    } catch (e: RuntimeException) {
                        // Shizuku itself is gone: there is nothing left to ask.
                    }
                }
            }
        } ?: error("The Shizuku file service didn't start")
        service = bound
        bound
    }
}
