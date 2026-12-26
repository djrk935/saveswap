package dev.saveswap.core.model

import dev.saveswap.core.fs.RelPath

enum class GameSystem(val label: String) {
    SWITCH("Switch"),
    N3DS("3DS"),
    NDS("DS"),
    WIIU("Wii U"),
    GAMECUBE("GameCube"),
    WII("Wii"),
    PS1("PS1"),
    PS2("PS2"),
    PS3("PS3"),
    PSP("PSP"),
    VITA("Vita"),
    MULTI("Multi-system"),
    PC("PC"),
}

/**
 * FOLDER: a folder holds one game's save. FILE: one file holds it.
 * CARD: a memory-card file shared by many games (replacing it replaces every game on it).
 */
enum class UnitKind { FOLDER, FILE, CARD }

/**
 * One game's save for one emulator, as found on the device. [path] is relative to that emulator's
 * data root (the root of its [dev.saveswap.core.fs.Vfs]). [key] follows [GameKeys].
 */
data class SaveUnit(
    val emulatorId: String,
    val system: GameSystem,
    val kind: UnitKind,
    val path: RelPath,
    val key: String,
    val name: String?,
    val sizeBytes: Long,
    val lastModified: Long,
    val converterIds: List<String>,
)

/**
 * The one format for each system's game key, shared by locators, converters and the UI.
 * - Switch: title ID, 16 hex digits, upper case ("0100F2C0115B6000").
 * - 3DS: full title ID, 16 hex digits, upper case ("0004000000055D00").
 * - Wii U: full title ID, 16 hex digits, upper case ("0005000010101C00").
 * - Wii: full title ID, 16 hex digits, upper case ("0001000052534245").
 * - GameCube: game code (4) + maker code (2), upper case ("GALE01").
 * - DS, RetroArch: ROM file name without its extension, case kept ("Pokemon - Platinum (USA)").
 * - PS1 (DuckStation): the card's file name without "_1.mcd" / extension, case kept.
 * - PS2: per-game cards use the serial ("SLUS-21274"); whole cards use the card file name ("Mcd001.ps2").
 * - PS3, PSP, Vita: the save folder's name ("BLUS30443-SAVE00", "ULUS10041DATA00", "PCSE00082").
 * - PC Steam-emulator saves: the Steam app ID, digits only ("335300").
 */
object GameKeys {
    private val HEX16 = Regex("^[0-9A-Fa-f]{16}$")

    /** Upper-cases a 16-hex-digit title ID, or returns null when [raw] isn't one. */
    fun titleId16(raw: String): String? = raw.trim().takeIf { HEX16.matches(it) }?.uppercase()
}
