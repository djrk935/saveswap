package dev.saveswap.app.engine

import dev.saveswap.core.convert.Target
import dev.saveswap.core.convert.WritePlan
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.pipeline.BackupInfo
import java.io.Closeable

/**
 * One write, ready for its ticket (the Apply screen): everything the preview shows and everything [Engine.run]
 * needs. Screens that prepare a write build one of these and open `ApplyModel(app, job)`.
 */
sealed interface WriteJob {
    /** The emulator written into: it must be closed (rule 4) and its route writable (rule 8). */
    val opened: Opened

    /** The button and the ticket's verb: "Replace", "Add save", "Restore", "Undo". */
    val action: String

    /** Where it goes, in names: "Eden › Player › The Legend of Zelda: TotK". */
    val toLabel: String

    /** Where it goes, in ids: the key and the unit's path (a Restore's or Undo's: and the root's, see [Opened.detailIn]). */
    val toDetail: String

    /** Where the backup of the current state goes: "SaveSwap/Backups/eden/0100F2C0115B6000-1a2b3c4d". */
    val backupFolder: String

    /** A replace, an add, a Ludusavi restore or a Steam-emulator import: [plan] from a picked source. */
    class Write(
        override val opened: Opened,
        override val action: String,
        override val toLabel: String,
        override val toDetail: String,
        override val backupFolder: String,
        val plan: WritePlan,
        /** The picked source's name: "0.zip". */
        val fromLabel: String,
        /** What it is: "Ryujinx save · 14 files · 12.6 MB". */
        val fromDetail: String,
        /** Recorded in history.json as the source. */
        val sourceName: String,
        /** Extra preview lines, such as a Ludusavi restore's file mapping and skipped entries. */
        val lines: List<String> = emptyList(),
        /** The staged copy behind [plan]; closed when the Apply screen goes away. */
        val staged: Closeable? = null,
    ) : WriteJob

    /** Puts back the backup taken before the last change to [target] ([backup] is Engine.undoCandidate's). */
    class Undo(
        override val opened: Opened,
        override val toLabel: String,
        override val toDetail: String,
        override val backupFolder: String,
        val target: Target,
        val backup: BackupInfo,
    ) : WriteJob {
        override val action: String get() = "Undo"
    }

    /** Puts [backup] back through [vfs], the emulator's data root it was taken from, whose [DataRootView.id] is [root]. */
    class Restore(
        override val opened: Opened,
        override val toLabel: String,
        override val toDetail: String,
        override val backupFolder: String,
        val vfs: Vfs,
        val root: String,
        val backup: BackupInfo,
    ) : WriteJob {
        override val action: String get() = "Restore"
    }
}
