package dev.saveswap.app.access

import android.os.DeadObjectException
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.VfsException
import kotlinx.coroutines.runBlocking
import java.io.InputStream
import java.io.OutputStream

/**
 * A [Vfs] rooted at [base] (relative to /storage/emulated/0), served by [FileService] as the shell user. Each call
 * goes to [ShizukuAccess]'s live service, else [service] (the one it was opened with), so an open screen keeps
 * working after the service restarts.
 */
class ShizukuVfs(
    private val service: IFileService,
    private val base: RelPath,
    override val label: String,
) : Vfs {

    private fun abs(path: RelPath): String = base.resolve(path).value

    private inline fun <T> remote(call: (IFileService) -> T): T = try {
        try {
            call(ShizukuAccess.current() ?: service)
        } catch (e: DeadObjectException) {
            // The service died since: bind again once and retry, but never on the main thread, which mustn't wait for it.
            if (Looper.getMainLooper().isCurrentThread) throw e
            call(runBlocking { ShizukuAccess.rebind() } ?: throw e)
        }
    } catch (e: IllegalStateException) {
        throw VfsException(e.message ?: "File service error", e)
    } catch (e: IllegalArgumentException) {
        throw VfsException(e.message ?: "Bad path", e)
    } catch (e: RemoteException) {
        throw VfsException("Lost the Shizuku file service", e)
    } catch (e: SecurityException) {
        throw VfsException(e.message ?: "Shizuku refused", e)
    }

    override fun stat(path: RelPath): Entry? = remote { s ->
        s.stat(abs(path))?.let { FileService.decodeAt(path, it) }
    }

    override fun list(dir: RelPath): List<Entry> = remote { s ->
        s.list(abs(dir)).map { FileService.decode(dir, it) }
    }

    override fun openRead(path: RelPath): InputStream = remote { s ->
        ParcelFileDescriptor.AutoCloseInputStream(s.openRead(abs(path)))
    }

    override fun openWrite(path: RelPath): OutputStream = remote { s ->
        ParcelFileDescriptor.AutoCloseOutputStream(s.openWrite(abs(path)))
    }

    override fun mkdirs(dir: RelPath) = remote { s -> s.mkdirs(abs(dir)) }

    override fun delete(path: RelPath) {
        require(!path.isRoot) { "Refusing to delete the root" }
        remote { s -> s.delete(abs(path)) }
    }
}
