package dev.saveswap.core.pipeline

import dev.saveswap.core.model.UnitKind
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile

/** What a history line records. */
@Serializable
enum class HistoryAction {
    /** A save replaced with a picked one. */
    @SerialName("replace") REPLACE,

    /** A save added where the Thor had none. */
    @SerialName("add") ADD,

    /** A chosen backup put back. */
    @SerialName("restore") RESTORE,

    /** The newest backup of a save put back. */
    @SerialName("undo") UNDO,

    /** A backup deleted on the user's request. */
    @SerialName("delete-backup") DELETE_BACKUP,
}

/**
 * One line of history.json (design §5.4 step 9, §5.7).
 * @property id unique per line.
 * @property time ISO-8601 with the zone offset, to the second.
 * @property unitPath the unit's path in the emulator's Vfs; null only for a deleted backup whose manifest couldn't be read.
 * @property unitId the backup folder name, see [BackupStore.unitId].
 * @property sourceName the picked item's name (replace, add), or the path of the backup put back (restore, undo).
 * @property backupPath the backup this line is about, relative to the SaveSwap folder: the one taken before the change,
 *   or the one deleted.
 * @property result how it ended.
 * @property root the data root [unitPath] is in, see [dev.saveswap.core.convert.Target.root]; null when unknown, as
 *   in lines written before roots were recorded.
 */
@Serializable
data class HistoryEntry(
    val id: String,
    val time: String,
    val action: HistoryAction,
    val emulatorId: String,
    val unitPath: String?,
    val unitId: String,
    val kind: UnitKind?,
    val gameKey: String?,
    val sourceName: String?,
    val backupPath: String?,
    val result: Outcome,
    val root: String? = null,
)

/** The readable [entries] of the history, oldest first, and the 1-based numbers of the lines that couldn't be read. */
class HistoryRead(val entries: List<HistoryEntry>, val unreadableLines: List<Int>)

/** SaveSwap/history.json: JSON Lines, one [HistoryEntry] per line, only ever appended to. */
class History(val file: File) {
    /** Appends [entry] as one line, then flushes and syncs it to the disk. A torn last line is first ended with '\n'. */
    @Synchronized
    fun append(entry: HistoryEntry) {
        val line = PipelineJson.encodeToString(HistoryEntry.serializer(), entry) + "\n"
        val torn = file.length() > 0 && RandomAccessFile(file, "r").use { it.seek(it.length() - 1); it.read() != '\n'.code }
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).use { out ->
            out.write(((if (torn) "\n" else "") + line).toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
    }

    /** Reads every line; blank lines are skipped, and lines that aren't an entry (or are over 64 KiB) are reported. Never writes. */
    fun read(): HistoryRead {
        val entries = ArrayList<HistoryEntry>()
        val unreadable = ArrayList<Int>()
        if (!file.isFile) return HistoryRead(entries, unreadable)
        val line = ByteArrayOutputStream()
        var number = 0
        var tooLong = false
        fun endLine() {
            number++
            val text = String(line.toByteArray(), Charsets.UTF_8)
            if (tooLong) {
                unreadable += number
            } else if (text.isNotBlank()) {
                try {
                    entries += PipelineJson.decodeFromString(HistoryEntry.serializer(), text)
                } catch (e: IllegalArgumentException) {
                    unreadable += number
                }
            }
            line.reset()
            tooLong = false
        }
        BufferedInputStream(FileInputStream(file)).use { input ->
            while (true) {
                val b = input.read()
                when {
                    b < 0 -> break
                    b == '\n'.code -> endLine()
                    line.size() < MAX_LINE -> line.write(b)
                    else -> tooLong = true
                }
            }
        }
        if (line.size() > 0 || tooLong) endLine()
        return HistoryRead(entries, unreadable)
    }

    private companion object {
        const val MAX_LINE = 64 * 1024
    }
}
