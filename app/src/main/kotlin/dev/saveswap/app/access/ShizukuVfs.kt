package dev.saveswap.app.access

import android.os.ParcelFileDescriptor
import android.os.RemoteException
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.VfsException
import java.io.InputStream
import java.io.OutputStream

/** A [Vfs] rooted at [base] (relative to /storage/emulated/0), served by [FileService] as the shell user. */
class ShizukuVfs(
    private val service: IFileService,
    private val base: RelPath,
    override val label: String,
) : Vfs {

    private fun abs(path: RelPath): String = base.resolve(path).value

    private inline fun <T> remote(block: () -> T): T = try {
        block()
    } catch (e: IllegalStateException) {
        throw VfsException(e.message ?: "File service error", e)
    } catch (e: IllegalArgumentException) {
        throw VfsException(e.message ?: "Bad path", e)
    } catch (e: RemoteException) {
        throw VfsException("Lost the Shizuku file service", e)
    } catch (e: SecurityException) {
        throw VfsException(e.message ?: "Shizuku refused", e)
    }

    override fun stat(path: RelPath): Entry? = remote {
        service.stat(abs(path))?.let { FileService.decodeAt(path, it) }
    }

    override fun list(dir: RelPath): List<Entry> = remote {
        service.list(abs(dir)).map { FileService.decode(dir, it) }
    }

    override fun openRead(path: RelPath): InputStream = remote {
        ParcelFileDescriptor.AutoCloseInputStream(service.openRead(abs(path)))
    }

    override fun openWrite(path: RelPath): OutputStream = remote {
        ParcelFileDescriptor.AutoCloseOutputStream(service.openWrite(abs(path)))
    }

    override fun mkdirs(dir: RelPath) = remote { service.mkdirs(abs(dir)) }

    override fun delete(path: RelPath) {
        require(!path.isRoot) { "Refusing to delete the root" }
        remote { service.delete(abs(path)) }
    }
}
