package dev.saveswap.core.pipeline

import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.convert.Plans
import dev.saveswap.core.convert.Target
import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.walk
import dev.saveswap.core.model.UnitKind
import dev.saveswap.core.util.Hashes
import dev.saveswap.core.zip.ZipVerifier
import dev.saveswap.core.zip.ZipWriter
import dev.saveswap.core.zip.readEntry
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Clock
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.zip.ZipFile

/** One backed-up file: its [path] in the emulator's Vfs (like [BackupManifest.unitPath]), [size] and lower-case hex [sha256]. */
@Serializable
data class BackupFile(val path: String, val size: Long, val sha256: String)

/**
 * The "saveswap-backup.json" inside every backup zip (design §5.7). Every path is relative to the emulator's Vfs root,
 * like [unitPath]; the backed-up files sit in the zip under "unit/" (a folder unit's contents, or a file unit by name).
 * @property formatVersion [BackupStore.FORMAT_VERSION]; a backup with another version is not restored.
 * @property existed false for an add (design §5.4): the unit was missing, and this is the recorded empty state.
 * @property time when the backup was taken: ISO-8601 with the zone offset, to the second.
 * @property sourceName what the change came from: the picked item's name, or the path of the backup being restored.
 * @property files the files backed up: everything in the unit (a [BackupScope.WHOLE_UNIT] backup of an existing unit),
 *   else only the existing files the change overwrites or deletes.
 * @property folders the folders backed up, so empty ones come back.
 * @property createdFiles files the change creates (recorded unless this is a whole-unit backup of an existing unit).
 * @property createdFolders folders the change creates, parents first: each planned folder and every missing folder
 *   above it (a new unit's missing ancestors included), since creating a folder creates those too.
 * @property root the data root [unitPath] is in ([Target.root]); null when unknown, as in backups made before roots
 *   were recorded.
 */
@Serializable
data class BackupManifest(
    val formatVersion: Int,
    val emulatorId: String,
    val unitPath: String,
    val kind: UnitKind,
    val scope: BackupScope,
    val existed: Boolean,
    val gameKey: String?,
    val time: String,
    val sourceName: String?,
    val files: List<BackupFile>,
    val folders: List<String>,
    val createdFiles: List<String>,
    val createdFolders: List<String>,
    val root: String? = null,
)

/**
 * One zip in the Backups folder, for the Backups screen. [path] is relative to the SaveSwap folder; [emulatorId] and
 * [unitId] are the names of the folders it sits in. [manifest] is null when the zip can't be read, and [problem] says
 * why: such a zip is still listed, and only ever deleted on the user's request.
 */
class BackupInfo(
    val file: File,
    val path: String,
    val emulatorId: String,
    val unitId: String,
    val manifest: BackupManifest?,
    val problem: String?,
)

/** A backup just taken and verified, with its [path] relative to the SaveSwap folder. */
internal class Backup(val file: File, val path: String, val manifest: BackupManifest)

/**
 * SaveSwap's backups and exports, on shared storage so they survive uninstalling the app (design §5.7, safety rule 1).
 * Backups go to "Backups/<emulator id>/<unit id>/<yyyy-MM-dd_HH-mm-ss>.zip" in [saveSwapDir] ("-2", "-3"... when the
 * name is taken), exports to "Exports/". Times come from [clock], in its zone. Nothing here deletes a backup by itself.
 */
class BackupStore(val saveSwapDir: File, private val clock: Clock) {
    /** The folder all backups live in. */
    val backupsDir: File = File(saveSwapDir, "Backups")

    /** Where [target]'s backups go, relative to [saveSwapDir] ("Backups/<emulator id>/<unit id>"), for the replace preview. */
    fun backupFolder(target: Target): String = "Backups/${safeName(target.emulatorId)}/${unitId(target.path, target.gameKey, target.root)}"

    /**
     * Backs up what [change] is about to alter in [target] (design §5.4 step 5), then reopens the zip and checks every
     * entry against the sizes and SHA-256s in its manifest. The kind of backup follows [Target.exists] and
     * [Target.backupScope]:
     * - an existing unit, WHOLE_UNIT: everything in it (a FILE or CARD unit is one entry; empty folders kept);
     * - an existing unit, TOUCHED_FILES: only the existing files and folders the change overwrites or deletes, plus
     *   the list of files and folders it creates;
     * - an add ([Target.exists] false): no files, just the empty state and what the change creates.
     * Refuses a link or special file it would have to back up, a unit whose presence doesn't match [Target.exists],
     * and more than [Plans.MAX_ENTRIES] entries or [Plans.MAX_BYTES] bytes (a restore must always fit Plans' caps).
     * Any failure deletes the partial zip and throws [IOException]: no verified backup, no write.
     */
    internal fun backUp(target: Target, change: Change, sourceName: String?): Backup {
        val vfs = target.vfs
        val unit = target.path
        val there = vfs.stat(unit)
        if (target.exists && there == null) throw IOException("The save at $unit is gone; refresh the list")
        if (!target.exists && there != null) throw IOException("Something is already at $unit; refresh the list before adding")
        val snapshot = target.exists && target.backupScope == BackupScope.WHOLE_UNIT
        val files = LinkedHashMap<RelPath, Entry>()
        val folders = LinkedHashSet<RelPath>()
        val createdFiles = ArrayList<RelPath>()
        val createdFolders = ArrayList<RelPath>()
        if (snapshot) {
            when {
                there!!.isSymlink -> throw linkRefused(unit)
                target.kind == UnitKind.FOLDER && there.isDirectory -> collect(vfs, unit, files, folders)
                target.kind != UnitKind.FOLDER && !there.isDirectory -> files[unit] = there
                else -> throw IOException("$unit isn't the ${if (target.kind == UnitKind.FOLDER) "folder" else "file"} expected; refresh the list")
            }
        } else {
            for (d in change.deletes) {
                val e = vfs.stat(d) ?: continue
                when {
                    e.isSymlink -> throw linkRefused(d)
                    e.isDirectory -> {
                        folders += d
                        collect(vfs, d, files, folders)
                    }
                    else -> files[d] = e
                }
            }
            for (w in change.writes) {
                val e = vfs.stat(w.dst)
                when {
                    e == null -> createdFiles += w.dst
                    e.isSymlink -> throw linkRefused(w.dst)
                    e.isDirectory -> createdFiles += w.dst
                    else -> files.putIfAbsent(w.dst, e)
                }
            }
            // Vfs.mkdirs also creates every missing folder above d, so those are recorded too: undo must find them all.
            val created = LinkedHashSet<RelPath>()
            for (d in change.mkdirs) {
                var q: RelPath? = d
                while (q != null && !q.isRoot && q !in created) {
                    val e = vfs.stat(q)
                    if (e?.isSymlink == true) throw linkRefused(q)
                    if (e != null && e.isDirectory) break
                    created += q
                    q = q.parent
                }
            }
            created.sortedWith(compareBy<RelPath>({ it.segments.size }, { it.value })).forEach { createdFolders += it }
        }
        // Count what the zip will name, the folders implied by deeper names included, as SafeZip will on restore.
        val names = HashSet<RelPath>()
        for (p in files.keys + folders) {
            var q: RelPath? = p
            while (q != null && q.isInside(unit) && names.add(q)) q = q.parent
        }
        if (names.size > Plans.MAX_ENTRIES) throw tooMany()
        if (files.values.any { it.size > Plans.MAX_BYTES } || files.values.sumOf { it.size } > Plans.MAX_BYTES) {
            throw IOException("The save is larger than ${Plans.MAX_BYTES shr 30} GB; SaveSwap can't back it up")
        }

        val now = ZonedDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS)
        val file = createUnique(File(File(backupsDir, safeName(target.emulatorId)), unitId(unit, target.gameKey, target.root)), STAMP.format(now))
        val hashing = HashingVfs(vfs)
        val records = ArrayList<Pair<String, BackupFile>>()
        var manifest: BackupManifest? = null
        writeVerified(file, { zip ->
            val sizes = LinkedHashMap<String, Long>()
            if (snapshot && target.kind == UnitKind.FOLDER) {
                zip.addDirectory(UNIT_FOLDER)
                sizes["$UNIT_FOLDER/"] = 0L
            }
            for (d in folders) {
                val name = entryPath(target.kind, unit, d).value
                zip.addDirectory(name)
                sizes["$name/"] = 0L
            }
            for (p in files.keys) {
                val name = entryPath(target.kind, unit, p).value
                val size = zip.addFile(name, hashing, p)
                sizes[name] = size
                records += name to BackupFile(p.value, size, hashing.lastSha256)
            }
            val m = BackupManifest(
                formatVersion = FORMAT_VERSION,
                emulatorId = target.emulatorId,
                unitPath = unit.value,
                kind = target.kind,
                scope = target.backupScope,
                existed = target.exists,
                gameKey = target.gameKey,
                time = ISO.format(now),
                sourceName = sourceName,
                files = records.map { it.second },
                folders = folders.map { it.value },
                createdFiles = createdFiles.map { it.value },
                createdFolders = createdFolders.map { it.value },
                root = target.root,
            )
            val bytes = PipelineJson.encodeToString(BackupManifest.serializer(), m).toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_MANIFEST_BYTES) throw IOException("The list of files to back up is too long")
            zip.addBytes(MANIFEST, bytes)
            sizes[MANIFEST] = bytes.size.toLong()
            manifest = m
            sizes
        }) { zf -> records.filter { (name, record) -> entrySha256(zf, name) != record.sha256 }.map { "${it.first} doesn't match its SHA-256" } }
        return Backup(file, relative(file), manifest!!)
    }

    /**
     * Backups in the Backups folder, newest first, each with its manifest read (or the reason it can't be). Narrowed to
     * one emulator by [emulatorId] and to one unit by [unitId] (see [unitId]). Links in the folder are skipped.
     */
    fun list(emulatorId: String? = null, unitId: String? = null): List<BackupInfo> {
        if (unitId != null && RelPath.parseOrNull(unitId)?.segments?.size != 1) return emptyList()
        val emulators = if (emulatorId != null) listOf(File(backupsDir, safeName(emulatorId))).filter(::isRealFolder) else folders(backupsDir)
        val found = ArrayList<BackupInfo>()
        for (emulator in emulators) {
            val units = if (unitId != null) listOf(File(emulator, unitId)).filter(::isRealFolder) else folders(emulator)
            for (unit in units) {
                for (zip in unit.listFiles().orEmpty()) {
                    if (zip.name.endsWith(".zip") && zip.isFile && !Files.isSymbolicLink(zip.toPath())) found += info(zip, emulator, unit)
                }
            }
        }
        return found.sortedWith(compareByDescending<BackupInfo> { sortTime(it) }.thenByDescending { suffix(it.file.name) })
    }

    /**
     * The newest backup by the time in its name, with only its own manifest read: for a summary that needs one
     * backup, where [list] would read every manifest. Zips named another way, and links, are skipped.
     */
    fun newest(): BackupInfo? {
        val (emulator, unit, zip) = folders(backupsDir).asSequence()
            .flatMap { emulator -> folders(emulator).asSequence().map { emulator to it } }
            .flatMap { (emulator, unit) -> unit.listFiles().orEmpty().asSequence().map { Triple(emulator, unit, it) } }
            .filter { (_, _, zip) -> zip.isFile && !Files.isSymbolicLink(zip.toPath()) }
            .mapNotNull { place -> NAME.matchEntire(place.third.name)?.let { place to it } }
            // The stamp is fixed-width, so its text sorts by time; a "-2" suffix is the later of one second.
            .maxWithOrNull(compareBy({ it.second.groupValues[1] }, { it.second.groupValues[2].toIntOrNull() ?: 1 }))
            ?.first ?: return null
        return info(zip, emulator, unit)
    }

    /**
     * Zips [target]'s unit into "Exports/<emulator id>-<unit id>-<yyyy-MM-dd_HH-mm-ss>.zip" (design §5.7), which is
     * how a Thor save goes back to the PC: a FOLDER unit as a folder named like the unit, a FILE or CARD unit as the
     * file itself, no manifest. A unit holding a link or special file is refused, like a backup: leaving it out would
     * make an incomplete copy that could later replace the PC's save. Synced and verified like a backup; throws
     * [IOException] otherwise, leaving no partial zip.
     */
    fun export(target: Target): File {
        val e = target.vfs.stat(target.path) ?: throw IOException("Nothing to export at ${target.path}")
        if (e.isSymlink || e.isDirectory != (target.kind == UnitKind.FOLDER)) throw IOException("${target.path} isn't the save expected; refresh the list")
        if (e.isDirectory) target.vfs.walk(target.path).firstOrNull { it.isSymlink }?.let { throw linkRefused(it.path) }
        val stamp = STAMP.format(ZonedDateTime.now(clock))
        val file = createUnique(File(saveSwapDir, "Exports"), "${safeName(target.emulatorId)}-${unitId(target.path, target.gameKey, target.root)}-$stamp")
        writeVerified(file, { zip ->
            if (target.kind == UnitKind.FOLDER) {
                zip.writeTree(target.vfs, target.path, target.path.name.ifEmpty { "save" } + "/")
            } else {
                zip.writeTree(target.vfs, target.path)
            }
        })
        return file
    }

    /** Deletes [backup], which must be a zip in a unit folder of [backupsDir]; returns what it was. Throws [IOException]. */
    internal fun delete(backup: File): BackupInfo {
        val (emulator, unit) = placeOf(backup) ?: throw IOException("${backup.name} is not a backup in ${backupsDir.name}")
        val file = backup.absoluteFile.normalize()
        val info = info(file, emulator, unit)
        if (!file.delete()) throw IOException("Can't delete ${file.name}")
        return info
    }

    /**
     * The emulator and unit folders [zip] sits in when it is a ".zip" file in a unit folder of [backupsDir], with no
     * link on the way, else null.
     */
    internal fun placeOf(zip: File): Pair<File, File>? {
        val file = zip.absoluteFile.normalize()
        val unit = file.parentFile ?: return null
        val emulator = unit.parentFile ?: return null
        if (emulator.parentFile != backupsDir.absoluteFile.normalize() || !file.name.endsWith(".zip") ||
            listOf(file, unit, emulator).any { Files.isSymbolicLink(it.toPath()) } || !file.isFile
        ) {
            return null
        }
        return emulator to unit
    }

    /** [file]'s path relative to [saveSwapDir] with '/', or its absolute path when it is elsewhere. */
    internal fun relative(file: File): String {
        val base = saveSwapDir.absoluteFile.normalize()
        val abs = file.absoluteFile.normalize()
        return if (abs.startsWith(base)) abs.relativeTo(base).invariantSeparatorsPath else abs.path
    }

    private fun info(zip: File, emulator: File, unit: File): BackupInfo {
        val (manifest, problem) = try {
            readManifest(zip) to null
        } catch (e: IOException) {
            null to (e.message ?: "unreadable")
        }
        return BackupInfo(zip, relative(zip), emulator.name, unit.name, manifest, problem)
    }

    private fun sortTime(info: BackupInfo): Long {
        try {
            info.manifest?.let { return OffsetDateTime.parse(it.time).toInstant().toEpochMilli() }
            NAME.matchEntire(info.file.name)?.let { return LocalDateTime.parse(it.groupValues[1], STAMP).atZone(clock.zone).toInstant().toEpochMilli() }
        } catch (e: RuntimeException) {
            // DateTimeParseException, or ArithmeticException for a manifest time beyond toEpochMilli's range:
            // falls through, and an unknown time sorts last
        }
        return Long.MIN_VALUE
    }

    private fun suffix(name: String) = NAME.matchEntire(name)?.groupValues?.get(2)?.toIntOrNull() ?: 1

    /** Constants and helpers shared with the rest of the pipeline. */
    companion object {
        /** The manifest's name inside a backup zip. */
        const val MANIFEST = "saveswap-backup.json"

        /** The manifest format this version writes and restores. */
        const val FORMAT_VERSION = 1

        /**
         * The folder name for one unit's backups: [gameKey] (else the unit's name) cut to [A-Za-z0-9._-] and 60
         * characters, a '-', then the first 8 hex digits of the SHA-256 of [unitPath], or of [root], a newline and
         * [unitPath] when the data root is known ([Target.root]). One game key can name several units (Eden profiles,
         * RetroArch cores), and one unit path can be in several data roots, so the root and path are the identity.
         */
        fun unitId(unitPath: RelPath, gameKey: String?, root: String? = null): String {
            val identity = if (root == null) unitPath.value else root + "\n" + unitPath.value
            val hash = Hashes.toHex(MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8)))
            return safeName(gameKey?.takeIf { it.isNotEmpty() } ?: unitPath.name) + "-" + hash.take(8)
        }

        /**
         * Reads the manifest of a backup zip. Throws [IOException] when the zip or its manifest can't be read, is
         * damaged or too large, or was written in another [FORMAT_VERSION].
         */
        fun readManifest(zip: File): BackupManifest {
            val m = try {
                ZipFile(zip).use { zf ->
                    val entry = zf.getEntry(MANIFEST)?.takeIf { it.name == MANIFEST } ?: throw IOException("${zip.name} has no SaveSwap manifest")
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    readEntry(zf, entry, buf) { n ->
                        if (out.size() + n > MAX_MANIFEST_BYTES) throw IOException("The manifest in ${zip.name} is too large")
                        out.write(buf, 0, n)
                    }
                    PipelineJson.decodeFromString(BackupManifest.serializer(), String(out.toByteArray(), Charsets.UTF_8))
                }
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("The manifest in ${zip.name} can't be read: ${e.message}", e)
            }
            if (m.formatVersion != FORMAT_VERSION) throw IOException("${zip.name} was made by another SaveSwap version (format ${m.formatVersion})")
            return m
        }
    }
}

internal const val UNIT_FOLDER = "unit"
internal const val MAX_MANIFEST_BYTES = 64 shl 20
internal val PipelineJson = Json { ignoreUnknownKeys = true }
private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT)
private val ISO: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME
private val NAME = Regex("""(\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2})(?:-(\d+))?\.zip""")

/** Now from [clock], to the second, as ISO-8601 with the zone offset. */
internal fun isoNow(clock: Clock): String = ISO.format(ZonedDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS))

/** Where [path] of [unit] sits in a backup zip: under "unit/", relative to a folder unit, or by a file unit's name. */
internal fun entryPath(kind: UnitKind, unit: RelPath, path: RelPath): RelPath =
    RelPath.of(UNIT_FOLDER).resolve(if (kind == UnitKind.FOLDER) path.relativeTo(unit) else RelPath.of(path.name))

/** [raw] cut to [A-Za-z0-9._-] and 60 characters; "save" when nothing usable is left. */
internal fun safeName(raw: String): String {
    val s = raw.map { if (it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "._-") it else '_' }.joinToString("").take(60)
    return if (s.all { it == '.' }) "save" else s
}

private fun collect(vfs: Vfs, dir: RelPath, files: MutableMap<RelPath, Entry>, folders: MutableSet<RelPath>) {
    for (e in vfs.walk(dir)) {
        when {
            e.isSymlink -> throw linkRefused(e.path)
            e.isDirectory -> folders += e.path
            else -> files[e.path] = e
        }
        if (files.size + folders.size > Plans.MAX_ENTRIES) throw tooMany()
    }
}

private fun linkRefused(path: RelPath) = IOException("$path is a link or special file; SaveSwap won't copy it or touch it")

private fun tooMany() = IOException("The save has more than ${Plans.MAX_ENTRIES} files and folders; SaveSwap can't back it up")

private fun isRealFolder(f: File) = f.isDirectory && !Files.isSymbolicLink(f.toPath())

private fun folders(dir: File): List<File> = dir.listFiles().orEmpty().filter(::isRealFolder)

/** A new file "[stamp].zip" in [dir], else "[stamp]-2.zip", "[stamp]-3.zip"..., created atomically. */
private fun createUnique(dir: File, stamp: String): File {
    if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Can't create $dir")
    for (n in 1..999) {
        val file = File(dir, if (n == 1) "$stamp.zip" else "$stamp-$n.zip")
        if (file.createNewFile()) return file
    }
    throw IOException("Too many files named $stamp in $dir")
}

/**
 * Writes a zip to [file] through [write] (which returns entry name -> size), flushes and syncs it to the disk before
 * closing, then reopens it: [ZipVerifier] and [check] must find no problem. Any failure deletes [file] and throws.
 */
private fun writeVerified(file: File, write: (ZipWriter) -> Map<String, Long>, check: (ZipFile) -> List<String> = { emptyList() }) {
    try {
        val fos = FileOutputStream(file)
        val sizes = try {
            ZipWriter(SyncOnClose(fos)).use(write)
        } finally {
            fos.close()
        }
        val problems = ZipVerifier.verify(file, sizes).ifEmpty { ZipFile(file).use(check) }
        if (problems.isNotEmpty()) throw IOException("${file.name} didn't verify: ${problems.take(3).joinToString("; ")}")
    } catch (e: Exception) {
        file.delete()
        throw e as? IOException ?: IOException(e.message, e)
    }
}

private fun entrySha256(zf: ZipFile, name: String): String? {
    val entry = zf.getEntry(name)?.takeIf { it.name == name } ?: return null
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(64 * 1024)
    readEntry(zf, entry, buf) { n -> md.update(buf, 0, n) }
    return Hashes.toHex(md.digest())
}

/** Buffers writes, and on close flushes and syncs them to the disk before closing [fos]. */
private class SyncOnClose(private val fos: FileOutputStream) : BufferedOutputStream(fos, 64 * 1024) {
    override fun close() {
        flush()
        fos.fd.sync()
        super.close()
    }
}

/** [vfs], hashing each file as it is read; [lastSha256] is the SHA-256 of the last file read to the end and closed. */
private class HashingVfs(private val vfs: Vfs) : Vfs by vfs {
    var lastSha256 = ""

    override fun openRead(path: RelPath): InputStream {
        val md = MessageDigest.getInstance("SHA-256")
        return object : DigestInputStream(vfs.openRead(path), md) {
            override fun close() {
                super.close()
                lastSha256 = Hashes.toHex(md.digest())
            }
        }
    }
}
