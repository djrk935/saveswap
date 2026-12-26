package dev.saveswap.app.access

import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.Settings
import androidx.core.net.toUri
import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import java.io.File

/**
 * "All files access" (MANAGE_EXTERNAL_STORAGE): shared storage, internal and SD card. It never
 * covers other apps' Android/data or Android/obb [VERIFIED, design §3].
 */
object AllFilesAccess {
    fun isGranted(): Boolean = Environment.isExternalStorageManager()

    /** Opens the system screen where the user turns All files access on for SaveSwap. */
    fun requestIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:${context.packageName}".toUri())

    /** Primary shared storage, /storage/emulated/0. */
    val storageRoot: File get() = Environment.getExternalStorageDirectory()

    /** A file system rooted at [folder] on primary shared storage. */
    fun vfs(folder: RelPath, label: String): Vfs = LocalVfs(File(storageRoot, folder.value), label)

    /** A file system rooted at an absolute folder (an SD card or a folder the user typed). */
    fun vfs(folder: File, label: String): Vfs = LocalVfs(folder, label)
}
