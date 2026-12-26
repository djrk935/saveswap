package dev.saveswap.core.pc.ludusavi

import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.Content
import dev.saveswap.core.convert.ConvertException
import dev.saveswap.core.convert.FileWrite
import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.pc.Bottle
import java.io.IOException

/** One file a restore writes: [windowsPath] (its mapping.yaml key) goes to [bottlePath] in the bottle's Vfs. */
data class LudusaviMappedFile(val windowsPath: String, val bottlePath: RelPath, val size: Long, val sha1: String)

/** Something in the backup that the restore leaves out ([what]: a Windows path or "Windows registry"), and [why]. */
data class LudusaviSkipped(val what: String, val why: String)

/**
 * A checked restore of one Ludusavi game into one bottle: [writePlan] for the pipeline, plus [mapped] and [skipped]
 * for the preview (design §5.1 bottle screen).
 */
class LudusaviRestorePlan(val writePlan: WritePlan, val mapped: List<LudusaviMappedFile>, val skipped: List<LudusaviSkipped>)

/** Plans a Ludusavi restore into a Wine bottle (design §5.6 route A, steps 3 to 6). */
object LudusaviRestorePlanner {
    /** Most files in the state one restore reads from a backup. */
    const val MAX_FILES = 20_000

    /** Most bytes one restore writes. */
    const val MAX_TOTAL_BYTES = 4L * 1024 * 1024 * 1024

    /**
     * Plans the restore of [game]'s newest state ([newestState]) into [bottle]. Each file is placed by
     * [WinePathMapper]; files it can't place, and any registry data, are listed in [LudusaviRestorePlan.skipped].
     * Every file to write is read once here and must match its size and SHA-1 in mapping.yaml; each write is limited to
     * that size. Two files that would land on one place (same file, or a file where another needs a folder) keep the
     * first: the last child's files before inherited ones, then by key.
     *
     * The plan's unit is the whole drive_c ([Target.path] = [Bottle.driveC], kind FOLDER, scope
     * [BackupScope.TOUCHED_FILES]): it only writes, never deletes, and creates only missing folders inside drive_c.
     * Writes read their bytes later through [Content.FromSource], so the source Vfs (and any zip opened) must stay
     * readable until the pipeline is done.
     *
     * @param emulatorId the [Target.emulatorId] of the bottle's app, e.g. "gamehub.lite".
     * @param openZip opens a backup whose name ends in ".zip" (a file in [game]'s folder) as a Vfs rooted at the zip's
     *   root. Ludusavi writes every entry with ZIP64 fields; Android's reading of a real one is still to be checked on
     *   the device (design §8).
     * @param steamEmuFolderFor see [WinePathMapper]; only used when [allowSteamUserdata] is set ([GUESS], off by default).
     * @param root the [Target.root] of the data root the bottle is in.
     * @throws ConvertException when the game's mapping.yaml can't be used, nothing can be restored, a limit is passed,
     *   or a backed-up file is missing, unreadable or doesn't match mapping.yaml; [java.io.IOException] when the
     *   bottle itself can't be listed.
     */
    fun plan(
        game: LudusaviGame,
        bottle: Bottle,
        emulatorId: String,
        openZip: (Vfs, RelPath) -> Vfs,
        steamEmuFolderFor: (String) -> RelPath?,
        allowSteamUserdata: Boolean = false,
        root: String? = null,
    ): LudusaviRestorePlan {
        val mapping = game.mapping ?: throw ConvertException(game.problem ?: "This Ludusavi backup can't be read")
        val state = mapping.newestState()
        if (state.files.size > MAX_FILES) throw ConvertException("This backup has more than $MAX_FILES files")
        val mapper = WinePathMapper(bottle, steamEmuFolderFor, allowSteamUserdata)
        val skipped = ArrayList<LudusaviSkipped>()
        val kept = ArrayList<Pair<LudusaviStateFile, WineMapping.Mapped>>()
        // Lowercase bottle path to the key that took it, for files and for the folders a write creates. Wine matches
        // names ignoring case, so two keys that land on one place keep the first, as Ludusavi does with files.
        val files = HashMap<String, String>()
        val folders = HashMap<String, String>()
        for (file in state.files) {
            when (val m = mapper.map(file.key)) {
                is WineMapping.Skipped -> skipped += LudusaviSkipped(file.key, m.reason)
                is WineMapping.Mapped -> {
                    val path = m.path.value.lowercase()
                    val taken = files[path] ?: folders[path] ?: m.newFolders.firstNotNullOfOrNull { files[it.value.lowercase()] }
                    if (taken != null) {
                        skipped += LudusaviSkipped(file.key, "Goes to the same place as $taken")
                    } else {
                        files[path] = file.key
                        for (f in m.newFolders) folders.putIfAbsent(f.value.lowercase(), file.key)
                        kept += file to m
                    }
                }
            }
        }
        if (state.hasRegistry) skipped += LudusaviSkipped("Windows registry", "Registry data is not restored (not supported in v1)")
        if (kept.isEmpty()) {
            val why = skipped.map { it.why }.distinct().take(3).joinToString("; ")
            throw ConvertException(if (why.isEmpty()) "This backup has no files" else "Nothing in this backup can go into this bottle: $why")
        }
        // Checking each size first keeps the sum from overflowing on made-up sizes.
        if (kept.any { it.first.size > MAX_TOTAL_BYTES } || kept.sumOf { it.first.size } > MAX_TOTAL_BYTES) {
            throw ConvertException("This backup is larger than ${MAX_TOTAL_BYTES shr 30} GB")
        }

        val zips = HashMap<String, Vfs>()
        val writes = kept.map { (file, m) ->
            val (vfs, path) = source(game, mapping, file, zips, openZip)
            verify(vfs, path, file)
            FileWrite(m.path, Content.FromSource(vfs, path, length = file.size))
        }
        val target = Target(
            vfs = bottle.vfs,
            emulatorId = emulatorId,
            kind = UnitKind.FOLDER,
            path = bottle.driveC,
            exists = true,
            gameKey = mapping.name,
            backupScope = BackupScope.TOUCHED_FILES,
            root = root,
        )
        val warnings = if (skipped.isEmpty()) emptyList() else listOf("${skipped.size} item(s) in the backup are not restored; see the list")
        val plan = WritePlan(target, emptyList(), kept.flatMap { it.second.newFolders }.distinct(), writes, warnings, needsSecondConfirm = false)
        plan.validate()
        return LudusaviRestorePlan(plan, kept.map { (f, m) -> LudusaviMappedFile(f.key, m.path, f.size, f.sha1) }, skipped)
    }

    /** Where the bytes of [file] (a C: file, so its key starts "C:/") are: the Vfs and path [VERIFIED, layout.rs game_file]. */
    private fun source(
        game: LudusaviGame,
        mapping: LudusaviMapping,
        file: LudusaviStateFile,
        zips: MutableMap<String, Vfs>,
        openZip: (Vfs, RelPath) -> Vfs,
    ): Pair<Vfs, RelPath> {
        val drive = file.key.substring(0, 2)
        // Ludusavi looks the folder up in `drives`, else names it from the drive.
        val folder = mapping.drives.filterValues { it.equals(drive, ignoreCase = true) }.keys.maxOrNull() ?: "drive-${drive[0].uppercaseChar()}"
        val inBackup = RelPath.of(folder).resolve(RelPath.of(file.key.substring(3)))
        return when {
            file.backupName == "." -> game.vfs to game.folder.resolve(inBackup)
            file.backupName.endsWith(".zip") -> {
                val zip = zips.getOrPut(file.backupName) {
                    try {
                        openZip(game.vfs, game.folder.child(file.backupName))
                    } catch (e: IOException) {
                        throw ConvertException("Can't open ${file.backupName}: ${e.message}")
                    }
                }
                zip to inBackup
            }
            else -> game.vfs to game.folder.child(file.backupName).resolve(inBackup)
        }
    }

    private fun verify(vfs: Vfs, path: RelPath, file: LudusaviStateFile) {
        val where = "${file.key} (backup ${file.backupName})"
        val damaged = "the backup is damaged or incomplete"
        try {
            val entry = vfs.stat(path)
            if (entry == null || entry.isDirectory || entry.isSymlink) throw ConvertException("$where is missing from the backup")
            if (entry.size != file.size) throw ConvertException("$where has ${entry.size} bytes, mapping.yaml says ${file.size}: $damaged")
            val (hash, size) = sha1(vfs, path)
            if (size != file.size || !hash.equals(file.sha1, ignoreCase = true)) {
                throw ConvertException("$where doesn't match its SHA-1 in mapping.yaml: $damaged")
            }
        } catch (e: IOException) {
            throw ConvertException("Can't read $where: ${e.message}")
        }
    }
}
