package dev.saveswap.app.feature.backups

import dev.saveswap.app.feature.apply.backupWhen
import dev.saveswap.app.feature.apply.sentence
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.core.convert.BackupScope
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.parse.EdenProfile
import dev.saveswap.core.pipeline.BackupInfo
import dev.saveswap.core.pipeline.BackupManifest
import dev.saveswap.core.pipeline.HistoryAction
import dev.saveswap.core.pipeline.HistoryEntry
import dev.saveswap.core.pipeline.Outcome
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One row of the Backups list. [key] is the backup's path in the SaveSwap folder. */
data class BackupRow(val key: String, val serial: String, val title: String, val supporting: String, val date: String, val size: String)

/** One emulator's backups, newest first. [id] is the folder they sit in. */
data class BackupGroup(val id: String, val name: String, val rows: List<BackupRow>)

/** The Backups list as plain data. */
data class BackupsUi(
    val access: Boolean = true,
    val loading: Boolean = true,
    val error: String? = null,
    val groups: List<BackupGroup> = emptyList(),
) {
    val count: Int get() = groups.sumOf { it.rows.size }
}

/** A note on what kind of backup this is, or why it can't be used. */
data class BackupNotice(val title: String, val body: String, val error: Boolean)

/** One backup's screen as plain data. */
data class BackupUi(
    val stub: StubInfo,
    val facts: List<Pair<String, String>>,
    /** Restore can start: the backup is readable, its emulator installed, and no other change is being written. */
    val canRestore: Boolean,
    /** Why Restore is off, under the button. */
    val restoreNote: String? = null,
    val notice: BackupNotice? = null,
    val preparing: Boolean = false,
    val askDelete: Boolean = false,
    val deleteBody: String = "",
    /** Another change is being written: Restore and Delete wait for it (one at a time). */
    val writing: Boolean = false,
)

/** A backup with what the screens show about it, read once on the IO thread. */
internal class Listed(
    val info: BackupInfo,
    /** The group heading: the emulator's name. */
    val emulator: String,
    val game: String,
    val sizeBytes: Long,
    val takenAt: Long,
)

/** A backup's serial before its time is known: a blank clock, as the stub prints it. */
private const val BLANK_SERIAL = "--:--"

private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT)
private val STAMP_NAME = Regex("""(\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2})(?:-\d+)?\.zip""")

/** The emulator id a group's name comes from: the first readable manifest's, else the folder's name. */
internal fun nameId(infos: List<BackupInfo>): String = infos.firstNotNullOfOrNull { it.manifest?.emulatorId } ?: infos.first().emulatorId

/**
 * Each id's heading: its installed name, else its catalog name, else the id. Two ids that end up with one name (two
 * builds of one emulator) get their package added, so their groups can be told apart. [installed] maps installed
 * keys to names; [catalog] maps catalog entry ids to names.
 */
internal fun emulatorNames(ids: Collection<String>, installed: Map<String, String>, catalog: Map<String, String>): Map<String, String> {
    val base = ids.associateWith { id -> installed[id] ?: catalog[id.substringBefore('@')] ?: id }
    val clashes = base.values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    return base.mapValues { (id, name) -> if (name in clashes && '@' in id) "$name · ${id.substringAfter('@')}" else name }
}

/** A backup folder is named "<game key or save name>-<8 hex of its path>"; the hash means nothing to a reader. */
private val UNIT_HASH = Regex("-[0-9a-f]{8}$")

/** The game a backup holds: its nickname, else its game key, else the save's own name, else the backup folder's. */
internal fun gameTitle(info: BackupInfo, nickname: (String) -> String?): String {
    val folder = info.unitId.replace(UNIT_HASH, "").ifEmpty { info.unitId }
    val m = info.manifest ?: return folder
    val key = m.gameKey?.takeIf { it.isNotEmpty() }
    return key?.let { nickname("${m.emulatorId}/$it") }
        ?: key
        ?: RelPath.parseOrNull(m.unitPath)?.name?.takeIf { it.isNotEmpty() }
        ?: folder
}

/** When [info] was taken: its manifest's time, else the time in its name (in [zone]), else [fallback]. */
internal fun takenAt(info: BackupInfo, zone: ZoneId, fallback: () -> Long): Long {
    try {
        info.manifest?.let { return OffsetDateTime.parse(it.time).toInstant().toEpochMilli() }
    } catch (e: DateTimeException) {
        // a manifest written by hand or damaged: the name is the next best clock
    } catch (e: ArithmeticException) {
        // a time beyond the epoch-millisecond range
    }
    try {
        STAMP_NAME.matchEntire(info.file.name)?.let { return LocalDateTime.parse(it.groupValues[1], STAMP).atZone(zone).toInstant().toEpochMilli() }
    } catch (e: DateTimeException) {
        // a name that only looks like a stamp
    }
    return fallback()
}

internal fun rowOf(item: Listed): BackupRow = BackupRow(
    key = item.info.path,
    serial = Format.serial(item.info.file)?.first ?: BLANK_SERIAL,
    title = item.game,
    supporting = item.info.manifest?.let { lineOf(it, item.game) } ?: sentence(item.info.problem ?: "SaveSwap can't read this backup"),
    date = Format.date(item.takenAt),
    size = Format.size(item.sizeBytes),
)

/**
 * A backup's line in the list, from its manifest: its game key when the title is a nickname, the file of the change
 * it was taken before, then that change ("0100F2C0115B6000 · save.zip · before replacing"). What tells backups apart
 * comes first, so the largest text cuts only the end. Its path is on Backup detail.
 */
private fun lineOf(m: BackupManifest, title: String): String {
    val source = m.sourceName?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
    val change = when {
        source == null -> "a change"
        // Restore and Undo name the backup they put back by its path in the SaveSwap folder.
        m.sourceName?.startsWith("Backups/") == true -> "restoring"
        !m.existed -> "adding"
        else -> "replacing"
    }
    val parts = listOfNotNull(m.gameKey?.takeIf { it.isNotEmpty() && it != title }, source)
    return if (parts.isEmpty()) "Before $change" else (parts + "before $change").joinToString(" · ")
}

/** [items] (newest first) grouped by the emulator folder they sit in, groups in order of their newest backup. */
internal fun groupsOf(items: List<Listed>): List<BackupGroup> =
    items.groupBy { it.info.emulatorId }.map { (folder, group) -> BackupGroup(folder, group.first().emulator, group.map(::rowOf)) }

/** The Eden profile a Switch save belongs to, read from its path; null for other saves and unknown profiles. */
internal fun profileName(unitPath: String, profiles: List<EdenProfile>?): String? {
    val segments = unitPath.split('/')
    return profiles?.firstOrNull { p -> segments.any { it.equals(p.classicFolderName, ignoreCase = true) || it == p.accountFolderName } }?.name
}

/** Where a restore goes, in names: "Eden › Player › The Legend of Zelda: TotK". */
internal fun restoreLabel(emulator: String, profile: String?, game: String): String = listOfNotNull(emulator, profile, game).joinToString(" › ")

/** Where a restore goes, in ids: "<game key> · <unit path>". */
internal fun restoreDetail(gameKey: String?, unitPath: String): String =
    listOfNotNull(gameKey?.takeIf { it.isNotEmpty() }, unitPath).joinToString(" · ")

/**
 * Why Restore is off when the emulator isn't installed. When another build of it is installed, the package names the
 * build the backup belongs to.
 */
internal fun installNote(emulator: String, emulatorId: String, installedKeys: Collection<String>): String {
    val pkg = emulatorId.substringAfter('@', "")
    val otherBuild = pkg.isNotEmpty() && pkg !in emulator && installedKeys.any { it.substringBefore('@') == emulatorId.substringBefore('@') }
    return if (otherBuild) "Install $emulator ($pkg) to restore this backup" else "Install $emulator to restore this backup"
}

/** The change this backup was taken before, from its history line; from the manifest's source when there is none. */
internal fun takenBefore(entry: HistoryEntry?, manifestSource: String?): String? {
    if (entry == null) return manifestSource?.let { "A change from ${it.substringAfterLast('/')}" }
    val source = entry.sourceName?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
    val change = when (entry.action) {
        HistoryAction.REPLACE -> source?.let { "Replacing it with $it" } ?: "Replacing it"
        HistoryAction.ADD -> source?.let { "Adding the save from $it" } ?: "Adding a save"
        HistoryAction.RESTORE -> source?.let { "Restoring the backup $it" } ?: "Restoring a backup"
        HistoryAction.UNDO -> "Undoing the change before it"
        HistoryAction.DELETE_BACKUP -> return null
    }
    return when (entry.result) {
        Outcome.RESTORED -> "$change, which failed; the save was put back"
        Outcome.RESTORE_FAILED -> "$change, which failed; the save wasn't put back"
        else -> change
    }
}

/** What kind of backup this is, when restoring it does more or less than put a whole save back. */
internal fun noticeOf(info: BackupInfo): BackupNotice? {
    val m = info.manifest
        ?: return BackupNotice(
            "SaveSwap can't read this backup",
            "${sentence(info.problem ?: "Its manifest is missing")} It can't be restored; you can still delete it.",
            error = true,
        )
    return when {
        !m.existed -> BackupNotice(
            "Taken before a save was added",
            "It holds no files. Restoring it removes the save that was added, and nothing else.",
            error = false,
        )
        m.scope == BackupScope.TOUCHED_FILES -> BackupNotice(
            "Holds only the files one change touched",
            "Restoring it undoes that change and leaves the rest of the save as it is.",
            error = false,
        )
        else -> null
    }
}

/** The backup's facts: emulator, game, where its save goes, when, size, its file, and the change it came before. */
internal fun factsOf(item: Listed, before: String?): List<Pair<String, String>> {
    val m = item.info.manifest
    val key = m?.gameKey?.takeIf { it.isNotEmpty() && it != item.game }
    return listOfNotNull(
        "Emulator" to item.emulator,
        "Game" to (if (key != null) "${item.game} · $key" else item.game),
        m?.let { "Save" to it.unitPath },
        "Taken" to Format.dateTime(item.takenAt),
        "Size" to Format.size(item.sizeBytes),
        "File" to "SaveSwap/${item.info.path}",
        before?.let { "Taken before" to it },
    )
}

/** "Dec 25, 2026, 21:14", from the backup's name, else from its time. */
internal fun whenOf(item: Listed): String = backupWhen(item.info.file) ?: Format.dateTime(item.takenAt)

/**
 * One backup's screen: [installed] says whether its emulator is installed; [installedKeys] are the installed builds;
 * [writing] that another change is being written.
 */
internal fun backupUi(
    item: Listed,
    before: String?,
    installed: Boolean,
    installedKeys: Collection<String>,
    preparing: Boolean = false,
    askDelete: Boolean = false,
    writing: Boolean = false,
): BackupUi {
    val m = item.info.manifest
    val serial = Format.serial(item.info.file)
    return BackupUi(
        stub = StubInfo("${item.emulator} · ${item.game}", serial = serial?.first, date = serial?.second),
        facts = factsOf(item, before),
        canRestore = m != null && installed && !writing,
        restoreNote = when {
            writing -> "Another change is still being written"
            m != null && !installed -> installNote(item.emulator, m.emulatorId, installedKeys)
            else -> null
        },
        notice = noticeOf(item.info),
        preparing = preparing,
        askDelete = askDelete,
        deleteBody = "The backup of ${item.game} from ${whenOf(item)} is deleted from SaveSwap/Backups. It can't be undone.",
        writing = writing,
    )
}
