package dev.saveswap.app.access

import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.VfsException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.concurrent.thread

/** ShizukuVfs once the file service it was opened with has stopped: it follows the live one, and binds again once off the main thread. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShizukuVfsTest {
    private val save = RelPath.of("a.sav")

    @After
    fun forget() {
        field("service", null)
        field("appContext", null)
    }

    @Test
    fun followsTheLiveServiceRatherThanTheOneItWasOpenedWith() {
        val fresh = Service()
        bound(fresh)
        val old = Service(dies = {})
        assertEquals(3L, ShizukuVfs(old, RelPath.ROOT, "Shizuku").stat(save)?.size)
        assertEquals(0, old.calls)
        assertEquals(1, fresh.calls)
    }

    @Test
    fun bindsAgainOnceOffTheMainThread() {
        val fresh = Service()
        // Stops during the call; meanwhile another screen bound the restarted service.
        val old = Service(dies = { field("service", fresh) })
        bound(old)
        assertEquals(3L, offMain { ShizukuVfs(old, RelPath.ROOT, "Shizuku").stat(save) }.getOrThrow()?.size)
        assertEquals(1, old.calls)
        assertEquals(1, fresh.calls)

        // Shizuku itself stopped too: one bind, which fails with its own reason.
        val gone = Service(dies = {})
        bound(gone)
        val e = offMain { ShizukuVfs(gone, RelPath.ROOT, "Shizuku").stat(save) }.exceptionOrNull()
        assertEquals(VfsException::class.java, e?.javaClass)
        assertEquals("Shizuku isn't ready", e?.message)
        assertEquals(1, gone.calls)
    }

    @Test
    fun neverBindsOnTheMainThread() {
        val fresh = Service()
        val old = Service(dies = { field("service", fresh) })
        bound(old)
        val e = runCatching { ShizukuVfs(old, RelPath.ROOT, "Shizuku").stat(save) }.exceptionOrNull()
        assertEquals("Lost the Shizuku file service", e?.message)
        assertEquals(0, fresh.calls)
    }

    /** A first bind that got [service]: it is cached, with the context a later bind uses. */
    private fun bound(service: IFileService) {
        field("service", service)
        runBlocking { ShizukuAccess.service(RuntimeEnvironment.getApplication()) }
    }

    private fun field(name: String, value: Any?) =
        ShizukuAccess::class.java.getDeclaredField(name).run {
            isAccessible = true
            set(null, value)
        }

    /** Runs [work] on another thread, as the screens' file work does. */
    private fun <T> offMain(work: () -> T): Result<T> {
        var result: Result<T>? = null
        thread { result = runCatching(work) }.join()
        return checkNotNull(result)
    }
}

/** A file service whose stat finds a 3-byte file. With [dies], every call fails as a dead binder's does, after [dies] ran. */
private class Service(private val dies: (() -> Unit)? = null) : IFileService.Stub() {
    @Volatile var calls = 0

    @Volatile private var dead = false

    override fun stat(path: String): String? {
        calls++
        if (dies != null) {
            dead = true
            dies.invoke()
            throw DeadObjectException()
        }
        return "f-\u00003\u00000\u0000a.sav"
    }

    override fun isBinderAlive(): Boolean = !dead

    override fun pingBinder(): Boolean = !dead

    override fun destroy() {}

    override fun list(path: String): Array<String> = emptyArray()

    override fun openRead(path: String): ParcelFileDescriptor = throw UnsupportedOperationException()

    override fun openWrite(path: String): ParcelFileDescriptor = throw UnsupportedOperationException()

    override fun mkdirs(path: String) {}

    override fun delete(path: String) {}

    override fun isRunning(packageName: String): Boolean = false

    override fun forceStop(packageName: String) {}
}
