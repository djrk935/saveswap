package dev.saveswap.app.feature.home

import dev.saveswap.app.access.ShizukuAccess
import dev.saveswap.app.access.Status
import dev.saveswap.app.ui.Format
import dev.saveswap.app.ui.components.StubInfo
import dev.saveswap.core.catalog.RouteKind
import dev.saveswap.core.pipeline.BackupInfo
import dev.saveswap.core.pipeline.HistoryAction
import dev.saveswap.core.pipeline.HistoryEntry
import java.time.DateTimeException
import java.time.OffsetDateTime

/** What A on an emulator row does: every status comes with the one step that clears it (design §5.1). */
internal enum class RowAction {
    /** Ready: the emulator's saves. */
    OPEN_EMULATOR,

    /** Ready, a PC app: its bottles. */
    OPEN_PC_APP,

    /** Tap to allow through the emulator's own provider: the system tree picker on its root. */
    PICK_PROVIDER,

    /** Tap to allow on shared storage without All files access: Android's switch for it. */
    ALL_FILES_SETTINGS,

    /** Tap to allow on shared storage with All files access: which folder to pick, then the tree picker. */
    PICK_FOLDER,

    /** Needs Shizuku: what it is for and how to start it. */
    SHIZUKU_HELP,

    /** Locked or not supported: the workaround. */
    EXPLAIN,
}

internal fun rowAction(status: Status, kind: RouteKind?, isPc: Boolean, allFiles: Boolean): RowAction = when (status) {
    Status.READY -> if (isPc) RowAction.OPEN_PC_APP else RowAction.OPEN_EMULATOR
    Status.TAP_TO_ALLOW -> when (kind) {
        RouteKind.PROVIDER -> RowAction.PICK_PROVIDER
        RouteKind.ALL_FILES -> if (allFiles) RowAction.PICK_FOLDER else RowAction.ALL_FILES_SETTINGS
        else -> RowAction.EXPLAIN
    }
    Status.NEEDS_SHIZUKU -> RowAction.SHIZUKU_HELP
    Status.LOCKED, Status.NOT_SUPPORTED -> RowAction.EXPLAIN
}

/** The save-count column: the last count of a ready emulator, else blank so the column keeps its place. */
internal fun countText(status: Status, isPc: Boolean, count: Int?): String =
    if (status == Status.READY && !isPc && count != null) Format.count(count, "save") else ""

/**
 * A row's second line: the launcher label when it isn't just [name] again (a fork, another build), else how SaveSwap
 * reaches the saves, which neither the name nor the status chip says.
 */
internal fun supportingText(name: String, appLabel: String, kind: RouteKind?): String = when {
    appLabel.isNotBlank() && !appLabel.equals(name, ignoreCase = true) -> appLabel
    kind == RouteKind.PROVIDER -> "Folder grant"
    kind == RouteKind.ALL_FILES -> "All files access"
    kind == RouteKind.SHIZUKU -> "Through Shizuku"
    kind == RouteKind.LOCKED -> "Can't be reached without root"
    else -> "No way into its saves yet"
}

/** Whether Home recounts saves itself: never through a provider, which would start the emulator (design §5.3). */
internal fun countsInBackground(status: Status, kind: RouteKind?, isPc: Boolean): Boolean =
    status == Status.READY && !isPc && (kind == RouteKind.ALL_FILES || kind == RouteKind.SHIZUKU)

/** The Prefs nickname key of a backup's game: "<emulator key>/<game key>"; null when the backup can't say. */
internal fun nicknameKey(backup: BackupInfo): String? {
    val m = backup.manifest ?: return null
    val game = m.gameKey?.takeIf { it.isNotEmpty() } ?: return null
    return "${m.emulatorId}/$game"
}

/** The newest backup as its stub prints it: "<emulator> · <game>", the time and the day it was taken. */
internal fun stubOf(backup: BackupInfo, emulatorName: String?, nickname: String?): StubInfo {
    val m = backup.manifest
    val emulator = emulatorName ?: m?.emulatorId ?: backup.emulatorId
    val game = nickname ?: m?.gameKey?.takeIf { it.isNotEmpty() } ?: backup.unitId
    val serial = Format.serial(backup.file)
    return StubInfo("$emulator · $game", serial?.first, serial?.second)
}

/**
 * The words of the notice for a change cut short before this start ([entry], recorded as failed): what it was doing,
 * to which save, in [emulator] (its installed name) and when; that the save may be half-written, and its backup kept.
 */
internal fun cutShortText(entry: HistoryEntry, emulator: String): String {
    val save = entry.gameKey?.takeIf { it.isNotEmpty() } ?: entry.unitPath ?: entry.unitId
    val change = when (entry.action) {
        HistoryAction.REPLACE -> "replacing $save in $emulator"
        HistoryAction.ADD -> "adding $save to $emulator"
        HistoryAction.RESTORE -> "restoring $save in $emulator"
        HistoryAction.UNDO -> "undoing the last change to $save in $emulator"
        HistoryAction.DELETE_BACKUP -> "changing $save in $emulator"
    }
    val at = try {
        " on " + Format.dateTime(OffsetDateTime.parse(entry.time).toInstant().toEpochMilli())
    } catch (e: DateTimeException) {
        "" // a history line written by hand or damaged: the change is still named
    } catch (e: ArithmeticException) {
        "" // a time beyond the epoch-millisecond range
    }
    return "SaveSwap stopped while $change$at. The save may be half-written. Its backup from just before is kept."
}

/** The dialog for a locked or unsupported emulator: a title, and the route's workaround when the catalog has one. */
internal fun explainText(name: String, status: Status, text: String?): Pair<String, String> {
    val title = if (status == Status.LOCKED) "$name is locked" else "$name isn't supported yet"
    return title to (text ?: "SaveSwap knows no way into $name's saves.")
}

/** A picked folder that isn't on this device's storage. */
internal const val PICK_ON_STORAGE = "Pick a folder on this Thor's storage or SD card."

/** What to pick before the folder picker opens: the catalog's words for the route, else where the folder went missing. */
internal fun pickFolderText(name: String, text: String?): String =
    text ?: "SaveSwap didn't find $name's folder on this Thor. Pick the folder $name keeps its data in."

/** Shizuku's state in a word or two, for chips. */
internal fun shizukuLabel(state: ShizukuAccess.State): String = when (state) {
    ShizukuAccess.State.NOT_INSTALLED -> "Not installed"
    ShizukuAccess.State.NOT_RUNNING -> "Not running"
    ShizukuAccess.State.NO_PERMISSION -> "Waiting for your OK"
    ShizukuAccess.State.READY -> "Ready"
}

/** The next step with Shizuku in [state]. */
internal fun shizukuStep(state: ShizukuAccess.State): String = when (state) {
    ShizukuAccess.State.NOT_INSTALLED -> "Install Shizuku, start it with Wireless debugging, then come back to SaveSwap."
    ShizukuAccess.State.NOT_RUNNING -> "Open Shizuku, start it with Wireless debugging, then come back to SaveSwap."
    ShizukuAccess.State.NO_PERMISSION -> "Shizuku is running. Allow SaveSwap to use it."
    ShizukuAccess.State.READY -> "Shizuku is running and SaveSwap may use it."
}

/** Why [name] needs Shizuku, and the next step. */
internal fun shizukuWhy(name: String, state: ShizukuAccess.State): String =
    "$name keeps its saves in Android/data, which SaveSwap reaches only through Shizuku, a free app. " + shizukuStep(state)
