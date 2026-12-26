package dev.saveswap.core.convert.nintendo

import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.Converter
import dev.saveswap.core.convert.ConverterIds
import dev.saveswap.core.convert.Detection
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Source
import dev.saveswap.core.convert.SourceTree
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.HEX8
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.filesText
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.mismatchWarning
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.reading
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.requireKind
import dev.saveswap.core.convert.nintendo.DsWiiUDolphinKit.sizeText
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.VfsException
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.parse.WiiUMeta
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/**
 * wiiu.cemu: Cemu keeps a game's save in mlc01/usr/save/00050000/<tidLow8>/, holding meta/, user/common/ and
 * user/<8-hex persistent account id>/ [VERIFIED: Cemu iosu_acp.cpp]. Takes a <tidLow8> folder holding user/ and/or
 * meta/; a tree holding exactly one .../save/00050000/<tidLow8>/ save folder (a picked 00050000 folder counts); or a
 * folder holding user/, whose game then comes from meta/meta.xml. A game's install folder (it holds code/) is not a save.
 *
 * The PC account folder is renamed to the Thor's: the one account folder in the current save, else 80000001, Cemu's
 * default on both sides [VERIFIED]; a current save with several account folders, none of them 80000001, is refused,
 * since nothing says which one is the user's. A picked save holding several account folders is refused, and so is one
 * with no file in user/: Cemu makes meta/ and the empty user folders when a game sets up its save folder
 * [VERIFIED: iosu_acp.cpp _ACPCreateSaveDir], so such a pick holds no save data. user/common/ and meta/ are copied as
 * they are; when the pick has no meta/, the Thor's is kept, and other accounts' folders on the Thor always stay.
 */
class CemuConverter : Converter {
    override val id: String = ConverterIds.WIIU_CEMU

    override fun detect(source: Source): Detection? = DsWiiUDolphinKit.detectOrNull {
        val save = read(source)
        val tree = save.tree
        val what = save.name?.let { "Cemu save for $it" } ?: save.gameKey?.let { "Cemu save $it" } ?: "Cemu save"
        Detection(id, "$what, ${filesText(tree.files.size)}, ${sizeText(tree.totalBytes)}", save.gameKey, tree.files.size, tree.totalBytes)
    }

    override fun plan(source: Source, target: Target): WritePlan {
        requireKind(target, UnitKind.FOLDER, "a Cemu save folder")
        val save = read(source)
        val thorIds = targetAccounts(target)
        if (thorIds.size > 1 && DEFAULT_ACCOUNT !in thorIds) {
            throw ConvertException(
                "This game's save on the Thor has ${thorIds.size} Cemu accounts (${thorIds.joinToString()}) and none is " +
                    "Cemu's default, $DEFAULT_ACCOUNT, so SaveSwap can't tell which one is yours. On the Thor, move the " +
                    "other accounts' folders out of user/ in this save, then replace again.",
            )
        }
        val thorId = thorIds.singleOrNull() ?: DEFAULT_ACCOUNT
        val user = save.folder.child(USER)
        val pick = if (save.accountId == null || save.accountId == thorId) {
            source
        } else {
            Source(RenamedFolderVfs(source.vfs, user.child(save.accountId), user.child(thorId)), save.folder, source.displayName)
        }
        val warnings = listOfNotNull(
            if (thorIds.size > 1) {
                "This game's save on the Thor has ${thorIds.size} Cemu accounts (${thorIds.joinToString()}); " +
                    "the picked save goes to account $thorId and the others stay as they are."
            } else {
                null
            },
            mismatchWarning(save.gameKey, target.gameKey),
        )
        val keepMeta = !save.hasMeta
        return Plans.folderPlan(
            pick,
            if (pick === source) save.tree else Plans.sourceTree(pick, save.folder),
            target,
            keep = { rel -> isOtherAccount(rel, thorId) || (keepMeta && rel.isInside(META)) },
            warnings = warnings,
            needsSecondConfirm = warnings.isNotEmpty(),
        )
    }

    /**
     * A picked save: its [folder] in the source and the files under it, game key and name, its one account folder's id
     * and whether it has meta/.
     */
    private class CemuSave(
        val folder: RelPath,
        val tree: SourceTree,
        val gameKey: String?,
        val name: String?,
        val accountId: String?,
        val hasMeta: Boolean,
    )

    private fun read(source: Source): CemuSave = reading("the picked save") {
        val vfs = source.vfs
        val (folder, tidLow) = saveFolder(source)
        val accounts = realFolder(vfs, folder.child(USER))?.let { vfs.list(it) }.orEmpty().filter { HEX8.matches(it.name) }
        if (accounts.size > 1) {
            throw ConvertException(
                "The picked save holds several account folders (${accounts.map { it.name }.sorted().joinToString()}); " +
                    "copy only your own account's folder: remove the others from user/ in the copy, keep user/common " +
                    "and meta/, then pick it again.",
            )
        }
        val tree = Plans.sourceTree(source, folder)
        if (tree.files.none { tree.relative(it).segments.first() == USER }) {
            throw ConvertException(
                "The picked Cemu save holds no save data: there are no files in its user folder. Play the game on your " +
                    "PC until it saves, then copy its folder from mlc01/usr/save/00050000 again.",
            )
        }
        val metaFolder = realFolder(vfs, folder.child(META_DIR))
        val meta = metaFolder?.let { metaXml(vfs, it.child("meta.xml")) }
        CemuSave(
            folder = folder,
            tree = tree,
            gameKey = tidLow?.let { TITLE_HIGH + it.uppercase(Locale.ROOT) } ?: meta?.titleId,
            name = meta?.shortNameEn ?: meta?.longNameEn,
            accountId = accounts.singleOrNull()?.takeIf { it.isDirectory && !it.isSymlink }?.name,
            hasMeta = metaFolder != null,
        )
    }

    /** The save folder in the pick, with its <tidLow8> name when the folder is named by it. */
    private fun saveFolder(source: Source): Pair<RelPath, String?> {
        val vfs = source.vfs
        val root = source.root
        val top = vfs.stat(root) ?: throw ConvertException("The picked item is gone: ${source.displayName}")
        if (!top.isDirectory || top.isSymlink) throw ConvertException(EXPECTED)
        if (HEX8.matches(root.name) && isSaveFolder(vfs, root)) return root to root.name
        if (realFolder(vfs, root.child(USER)) != null && isSaveFolder(vfs, root)) return root to null
        // Count path segments from the picked folder's own name, so a picked "00050000" folder matches too.
        val prefix = if (root.isRoot) emptyList() else listOf(root.name)
        val found = Plans.sourceTree(source).folders.filter { rel ->
            val s = prefix + rel.segments
            s.size >= 2 && HEX8.matches(s[s.size - 1]) && s[s.size - 2] == TITLE_HIGH &&
                (s.size == 2 || s[s.size - 3] == "save") && isSaveFolder(vfs, root.resolve(rel))
        }
        return when (found.size) {
            0 -> throw ConvertException(EXPECTED)
            1 -> root.resolve(found[0]) to found[0].name
            else -> throw ConvertException(
                "The picked folder holds saves for ${found.size} Wii U games (${found.joinToString { it.name }}); " +
                    "pick one game's folder from mlc01/usr/save/00050000.",
            )
        }
    }

    /** Holds user/ or meta/, and isn't a game's install folder, which holds code/. */
    private fun isSaveFolder(vfs: Vfs, folder: RelPath): Boolean {
        val names = vfs.list(folder).filter { it.isDirectory && !it.isSymlink }.map { it.name }
        return (USER in names || META_DIR in names) && "code" !in names
    }

    private fun realFolder(vfs: Vfs, path: RelPath): RelPath? = vfs.stat(path)?.takeIf { it.isDirectory && !it.isSymlink }?.path

    private fun metaXml(vfs: Vfs, path: RelPath): WiiUMeta? = try {
        vfs.stat(path)?.takeIf { !it.isDirectory && !it.isSymlink }?.let { WiiUMeta.parse(vfs.readBytes(path, WiiUMeta.MAX_BYTES.toLong())) }
    } catch (e: IOException) {
        null // only the name is lost
    }

    /** The 8-hex account folders in the current save, sorted; empty in add mode. */
    private fun targetAccounts(target: Target): List<String> = reading("the current save") {
        val user = if (target.exists) realFolder(target.vfs, target.path.child(USER)) else null
        user?.let { target.vfs.list(it) }.orEmpty()
            .filter { it.isDirectory && !it.isSymlink && HEX8.matches(it.name) }
            .map { it.name }
            .sorted()
    }

    private fun isOtherAccount(rel: RelPath, thorId: String): Boolean {
        val s = rel.segments
        return s.size >= 2 && s[0] == USER && HEX8.matches(s[1]) && s[1] != thorId
    }

    /** [vfs], read-only, with the folder [from] shown at the sibling path [to], so Plans copies it under the new name. */
    private class RenamedFolderVfs(private val vfs: Vfs, private val from: RelPath, private val to: RelPath) : Vfs {
        override val label: String get() = vfs.label

        private fun real(path: RelPath) = if (path.isInside(to)) from.resolve(path.relativeTo(to)) else path

        private fun shown(e: Entry) = if (e.path.isInside(from)) e.copy(path = to.resolve(e.path.relativeTo(from))) else e

        override fun stat(path: RelPath): Entry? = if (path.isInside(from)) null else vfs.stat(real(path))?.let(::shown)

        override fun list(dir: RelPath): List<Entry> = vfs.list(real(dir)).map(::shown)

        override fun openRead(path: RelPath): InputStream = vfs.openRead(real(path))

        override fun openWrite(path: RelPath): OutputStream {
            throw VfsException("The picked save is read-only")
        }

        override fun mkdirs(dir: RelPath) {
            throw VfsException("The picked save is read-only")
        }

        override fun delete(path: RelPath) {
            throw VfsException("The picked save is read-only")
        }
    }

    private companion object {
        const val USER = "user"
        const val META_DIR = "meta"
        const val TITLE_HIGH = "00050000"
        const val DEFAULT_ACCOUNT = "80000001"
        val META: RelPath = RelPath.of(META_DIR)
        const val EXPECTED = "Expected a Cemu save: the game's folder from mlc01/usr/save/00050000 " +
            "(8 hex digits, holding user/ and meta/), or a folder holding user/."
    }
}
