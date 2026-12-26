package dev.saveswap.app.access

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import dev.saveswap.core.catalog.AccessRoute
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.VfsException
import java.io.InputStream
import java.io.OutputStream

/** System picker helpers (design §5.3: providers are reachable only through the picker). */
object Pickers {
    /** Where the tree picker opens for a provider route: its root when the catalog knows the root id, else null. */
    fun initialUri(route: AccessRoute): Uri? {
        val authority = route.authority ?: return null
        val rootId = route.rootId ?: return null
        return DocumentsContract.buildRootUri(authority, rootId)
    }

    /** Keeps a tree grant for [route]'s provider. False when the user picked a folder of another app. */
    fun keepProviderGrant(context: Context, route: AccessRoute, tree: Uri): Boolean {
        if (tree.authority != route.authority) return false
        context.contentResolver.takePersistableUriPermission(
            tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        return true
    }

    /**
     * The absolute path of a folder picked on shared storage or an SD card, for use with All files access;
     * null when [tree] is not from Android's own storage provider.
     */
    fun storagePath(tree: Uri): String? {
        if (tree.authority != "com.android.externalstorage.documents") return null
        val id = DocumentsContract.getTreeDocumentId(tree)
        val volume = id.substringBefore(':', "")
        val rest = id.substringAfter(':', "").trim('/')
        if (volume.isEmpty() || rest.split('/').any { it == ".." }) return null
        val root = if (volume == "primary") Routes.STORAGE else "/storage/$volume"
        return if (rest.isEmpty()) root else "$root/$rest"
    }

    /** A picked single document as a read-only [Vfs] holding one file at its root, named [SingleDocumentVfs.path]. */
    fun singleDocument(resolver: ContentResolver, uri: Uri): SingleDocumentVfs {
        var name: String? = null
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0)
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        return SingleDocumentVfs(resolver, uri, name ?: "picked file", size)
    }
}

/**
 * One picked document as a read-only [Vfs]. [displayName] is the document's own name; [path] is a safe
 * one-segment version of it. [size] may be -1 (unknown): the stager counts real bytes.
 */
class SingleDocumentVfs(
    private val resolver: ContentResolver,
    private val uri: Uri,
    val displayName: String,
    private val size: Long,
) : Vfs {
    val path: RelPath = RelPath.parseOrNull(displayName)?.takeIf { it.segments.size == 1 }
        ?: RelPath.of(displayName.map { if (it == '/' || it == '\\' || it == '\u0000') '_' else it }.joinToString("").trim('.').ifEmpty { "picked file" })

    override val label: String get() = displayName

    override fun stat(path: RelPath): Entry? = when (path) {
        RelPath.ROOT -> Entry(RelPath.ROOT, true, 0, 0)
        this.path -> Entry(this.path, false, size.coerceAtLeast(0), 0)
        else -> null
    }

    override fun list(dir: RelPath): List<Entry> =
        if (dir.isRoot) listOf(Entry(path, false, size.coerceAtLeast(0), 0)) else throw VfsException("Not a folder: $dir")

    override fun openRead(path: RelPath): InputStream {
        if (path != this.path) throw VfsException("File missing: $path")
        return resolver.openInputStream(uri) ?: throw VfsException("Can't open $displayName")
    }

    override fun openWrite(path: RelPath): OutputStream = throw VfsException("A picked file is read-only")

    override fun mkdirs(dir: RelPath) = throw VfsException("A picked file is read-only")

    override fun delete(path: RelPath) = throw VfsException("A picked file is read-only")
}
