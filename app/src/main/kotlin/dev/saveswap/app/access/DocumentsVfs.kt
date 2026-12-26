package dev.saveswap.app.access

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.VfsException
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

/**
 * A [Vfs] over a DocumentsProvider tree the user granted through the system picker (design §5.3).
 * Rules from the Android-side check [VERIFIED]:
 * - files are opened for writing with mode "wt" (plain "w" doesn't truncate through some providers);
 * - folders and files are found by listing their parent, then reused, never created twice (Eden's
 *   createDocument on an existing name makes "<name> (1).<name>", Winlator's makes "<name> (2)");
 * - deletes go children first (Winlator's delete isn't recursive).
 * SAF exposes no symlink flag, so [Entry.isSymlink] is always false here; the bottle walkers skip
 * dosdevices by name, and whether profile folders stay real folders is an on-device check (§8).
 */
class DocumentsVfs(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
    override val label: String,
) : Vfs {

    private val rootId: String = DocumentsContract.getTreeDocumentId(treeUri)

    /** Document id and folder-ness per path; both are stable, so they are safe to cache. */
    private class Doc(val id: String, val isDirectory: Boolean)

    private val docs = HashMap<RelPath, Doc>().apply { put(RelPath.ROOT, Doc(rootId, true)) }

    private class Child(val id: String, val name: String, val mime: String, val size: Long, val modified: Long)

    private fun docUri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)

    private inline fun <T> provider(what: String, block: () -> T): T = try {
        block()
    } catch (e: VfsException) {
        throw e
    } catch (e: FileNotFoundException) {
        throw VfsException("$what: not found (${e.message})", e)
    } catch (e: SecurityException) {
        throw VfsException("$what: access was refused; grant the folder again", e)
    } catch (e: RuntimeException) {
        throw VfsException("$what: ${e.message ?: e.javaClass.simpleName}", e)
    }

    private fun children(parentId: String): List<Child> = provider("Listing") {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val cursor: Cursor = resolver.query(uri, PROJECTION, null, null, null)
            ?: throw VfsException("The provider returned nothing for a folder listing")
        cursor.use { c ->
            val out = ArrayList<Child>(c.count)
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                out += Child(
                    id = c.getString(0) ?: continue,
                    name = name,
                    mime = c.getString(2) ?: "",
                    size = if (c.isNull(3)) 0L else c.getLong(3),
                    modified = if (c.isNull(4)) 0L else c.getLong(4),
                )
            }
            out
        }
    }

    private fun entry(path: RelPath, child: Child) = Entry(
        path = path,
        isDirectory = child.mime == Document.MIME_TYPE_DIR,
        size = if (child.mime == Document.MIME_TYPE_DIR) 0L else child.size,
        lastModified = child.modified,
    )

    private fun remember(path: RelPath, child: Child) = synchronized(docs) {
        docs[path] = Doc(child.id, child.mime == Document.MIME_TYPE_DIR)
    }

    /** Finds [path] by listing its parent (fresh size and date), and caches its document id. */
    private fun find(path: RelPath): Child? {
        val parent = path.parent ?: return null
        val parentDoc = doc(parent) ?: return null
        if (!parentDoc.isDirectory) return null
        val child = children(parentDoc.id).firstOrNull { it.name == path.name } ?: return null
        remember(path, child)
        return child
    }

    private fun doc(path: RelPath): Doc? {
        synchronized(docs) { docs[path] }?.let { return it }
        return find(path)?.let { Doc(it.id, it.mime == Document.MIME_TYPE_DIR) }
    }

    private fun forget(path: RelPath) = synchronized(docs) {
        docs.keys.removeAll { it.isInside(path) && !it.isRoot }
    }

    override fun stat(path: RelPath): Entry? {
        if (path.isRoot) return Entry(RelPath.ROOT, isDirectory = true, size = 0, lastModified = 0)
        return find(path)?.let { entry(path, it) }
    }

    override fun list(dir: RelPath): List<Entry> {
        val folder = doc(dir) ?: throw VfsException("Folder missing: $dir")
        if (!folder.isDirectory) throw VfsException("Not a folder: $dir")
        return children(folder.id).map { child ->
            // Same rule as LocalVfs: a folder holding a name we can't address is refused, not half-handled.
            val path = RelPath.parseOrNull(child.name)?.takeIf { it.segments.size == 1 }?.let { dir.resolve(it) }
                ?: throw VfsException("$dir holds a file named \"${child.name}\" that SaveSwap can't handle safely; rename it")
            remember(path, child)
            entry(path, child)
        }
    }

    override fun openRead(path: RelPath): InputStream {
        val child = find(path) ?: throw VfsException("File missing: $path")
        if (child.mime == Document.MIME_TYPE_DIR) throw VfsException("Not a file: $path")
        return provider("Reading $path") {
            resolver.openInputStream(docUri(child.id)) ?: throw VfsException("The provider gave no stream for $path")
        }
    }

    override fun openWrite(path: RelPath): OutputStream {
        require(!path.isRoot) { "Can't write to the root" }
        val parent = path.parent!!
        if (stat(parent)?.isDirectory != true) throw VfsException("Folder missing: $parent")
        val existing = find(path)
        if (existing?.mime == Document.MIME_TYPE_DIR) throw VfsException("A folder is in the way: $path")
        val uri = existing?.let { docUri(it.id) } ?: create(parent, path.name, "application/octet-stream")
        return provider("Writing $path") {
            resolver.openOutputStream(uri, "wt") ?: throw VfsException("The provider gave no stream for $path")
        }
    }

    override fun mkdirs(dir: RelPath) {
        var current = RelPath.ROOT
        for (segment in dir.segments) {
            val next = current.child(segment)
            val existing = find(next)
            when {
                existing == null -> create(current, segment, Document.MIME_TYPE_DIR)
                existing.mime != Document.MIME_TYPE_DIR -> throw VfsException("A file is in the way: $next")
            }
            current = next
        }
    }

    /** Creates [name] in [parent] and checks the provider kept that exact name. */
    private fun create(parent: RelPath, name: String, mime: String): Uri {
        val parentDoc = doc(parent) ?: throw VfsException("Folder missing: $parent")
        val uri = provider("Creating ${parent.child(name)}") {
            DocumentsContract.createDocument(resolver, docUri(parentDoc.id), mime, name)
        } ?: throw VfsException("The provider refused to create ${parent.child(name)}")
        val created = find(parent.child(name))
        if (created == null || created.id != DocumentsContract.getDocumentId(uri)) {
            provider("Cleaning up") { DocumentsContract.deleteDocument(resolver, uri) }
            forget(parent.child(name))
            throw VfsException("The provider stored ${parent.child(name)} under another name; nothing was written")
        }
        return uri
    }

    override fun delete(path: RelPath) {
        require(!path.isRoot) { "Refusing to delete the root" }
        val child = find(path) ?: return
        if (child.mime == Document.MIME_TYPE_DIR) {
            for (inner in list(path)) delete(inner.path)
        }
        provider("Deleting $path") {
            if (!DocumentsContract.deleteDocument(resolver, docUri(child.id))) throw VfsException("Can't delete $path")
        }
        forget(path)
    }

    private companion object {
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}
