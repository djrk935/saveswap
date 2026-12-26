package dev.saveswap.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import dev.saveswap.app.ShotTest
import dev.saveswap.app.THOR_LARGE
import dev.saveswap.app.access.Status
import dev.saveswap.app.nav.Section
import dev.saveswap.app.ui.Ic
import org.junit.Test
import org.robolectric.annotation.Config

/** The component layer at both Thor sizes: list furniture, chips, the stub, a notice, and the ticket whole and torn. */
class ComponentShots : ShotTest() {
    @Test
    fun list() = shoot("components-list") { ListGallery() }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun listLarge() = shoot("components-list") { ListGallery() }

    /** The focus ring on a row, as the D-pad shows it. */
    @Test
    fun listFocus() = shoot("components-list-focus", keyboard = true, act = {
        compose.onNodeWithText("Azahar").requestFocus()
        compose.onNodeWithText("Azahar").assertIsFocused()
    }) { ListGallery() }

    @Test
    fun ticket() = shoot("components-ticket") { TicketGallery(torn = false) }

    @Test
    @Config(qualifiers = THOR_LARGE)
    fun ticketLarge() = shoot("components-ticket") { TicketGallery(torn = false) }

    @Test
    fun ticketTorn() = shoot("components-ticket-torn") { TicketGallery(torn = true) }

    /** Toggle rows on and off, one focused through the D-pad as A would toggle it. */
    @Test
    fun toggleFocus() = shoot("components-toggle-focus", keyboard = true, act = {
        compose.onAllNodesWithText("Eden is closed")[0].requestFocus()
        compose.onAllNodesWithText("Eden is closed")[0].assertIsFocused()
    }) { ToggleGallery() }

}

@Composable
private fun ListGallery() {
    ShellFrame(title = "SaveSwap", subtitle = null, selected = Section.EMULATORS, onSelect = {}, onBack = null) {
        LazyColumn(contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(RowGap)) {
            item {
                Stub(StubInfo("Eden · Tears of the Kingdom", serial = "21:14", date = "Dec 25, 2026"), onClick = {})
            }
            item {
                ListRow("Eden", onClick = {}, supporting = "Eden", leading = { SystemCode("NSW") }, trailing = {
                    StatusChip(Status.READY)
                    Meta("14 saves")
                })
            }
            item {
                ListRow("Azahar", onClick = {}, supporting = "Citra fork", leading = { SystemCode("3DS") }, trailing = {
                    StatusChip(Status.TAP_TO_ALLOW)
                    Meta("–")
                })
            }
            item {
                ListRow("Dolphin", onClick = {}, supporting = "Dolphin Emulator", leading = { SystemCode("GC·WII") }, trailing = {
                    ReadOnlyChip()
                    StatusChip(Status.NEEDS_SHIZUKU)
                    Meta("–")
                })
            }
            item {
                ListRow(
                    "GameHub",
                    onClick = null,
                    supporting = "GameHub keeps its saves where no other app can reach them.",
                    enabled = false,
                    leading = { SystemCode("PC") },
                    trailing = { StatusChip(Status.LOCKED) },
                )
            }
            item {
                Notice(
                    "SaveSwap only reads Azahar for now",
                    body = "It hasn't been checked with Azahar on a Thor yet. Every write is still backed up first.",
                    tone = Tone.MARIGOLD,
                )
            }
        }
    }
}

@Composable
private fun ToggleGallery() {
    ShellFrame(title = "Settings", subtitle = null, selected = Section.SETTINGS, onSelect = {}, onBack = null) {
        ScreenColumn {
            ToggleRow("Write through unchecked routes", checked = true, onCheckedChange = {}, supporting = "Every write is still backed up first.")
            ToggleRow("Write through unchecked routes", checked = false, onCheckedChange = {}, supporting = "Off: unchecked routes only read and export.")
            ToggleRow("Eden is closed", checked = false, onCheckedChange = {}, kind = ToggleKind.CHECKBOX)
            ToggleRow("Eden is closed", checked = true, onCheckedChange = {}, kind = ToggleKind.CHECKBOX)
            ListRow("Ryujinx", onClick = null, supporting = "Right-click the game › Open User Save Directory", focusable = true)
        }
    }
}

@Composable
private fun TicketGallery(torn: Boolean) {
    ShellFrame(
        title = "Replace",
        subtitle = "Eden · The Legend of Zelda: Tears of the Kingdom",
        selected = Section.EMULATORS,
        onSelect = {},
        onBack = {},
    ) {
        ScreenColumn {
            Ticket(
                fields = listOf(
                    TicketField("FROM", "0100F2C0115B6000.zip", "Ryujinx save · 14 files · 12.6 MB"),
                    TicketField("TO", "Eden › Player › Tears of the Kingdom", "0100F2C0115B6000 · nand/user/save/0000000000000000"),
                ),
                stub = if (torn) {
                    StubInfo("SaveSwap/Backups/eden/0100F2C0115B6000-1a2b3c4d", serial = "21:14", date = "Dec 25, 2026")
                } else {
                    StubInfo("Taken before writing, in SaveSwap/Backups/eden")
                },
                torn = torn,
            )
            Notice("Eden is closed", body = "Shizuku checked: Eden isn't running.", tone = Tone.GREEN)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Replace", {}, icon = Ic.restore)
                QuietButton("Cancel", {})
            }
        }
    }
}
