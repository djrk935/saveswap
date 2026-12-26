package dev.saveswap.app.feature.settings

import dev.saveswap.app.data.InstalledEmulator
import dev.saveswap.core.catalog.AccessRoute
import dev.saveswap.core.catalog.EmulatorEntry
import dev.saveswap.core.catalog.PackageRef
import dev.saveswap.core.catalog.RouteKind
import dev.saveswap.core.model.GameSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The folders and grants list, the questions before removing one, and licences as paragraphs. */
class SettingsLogicTest {
    private val azahar = emulator("azahar", "Azahar", GameSystem.N3DS, authority = null)
    private val eden = emulator("eden", "Eden", GameSystem.SWITCH, authority = "dev.eden.eden_emulator.user")
    private val dolphin = emulator("dolphin", "Dolphin", GameSystem.GAMECUBE, GameSystem.WII, authority = "org.dolphinemu.dolphinemu.user")

    @Test
    fun foldersAndGrantsAreNamedByTheirEmulator() {
        val picked = mapOf("azahar" to listOf("/storage/emulated/0/Azahar", "/storage/1234-ABCD/Azahar"))
        val rows = keptRows(
            listOf(azahar, dolphin, eden),
            { picked[it].orEmpty() },
            listOf(
                HeldGrant("content://dev.eden.eden_emulator.user/tree/root", "dev.eden.eden_emulator.user", read = true, write = true),
                HeldGrant("content://org.dolphinemu.dolphinemu.user/tree/root", "org.dolphinemu.dolphinemu.user", read = true, write = false),
            ),
        )
        assertEquals(listOf("Azahar", "Azahar", "Dolphin", "Eden"), rows.map { it.name })
        assertEquals(Kept.Folder("azahar", "Azahar", "3DS", "/storage/emulated/0/Azahar"), rows[0])
        val dolphinGrant = rows[2] as Kept.Grant
        assertEquals("GC·WII", dolphinGrant.code)
        assertTrue(dolphinGrant.read)
        assertFalse(dolphinGrant.write)
        assertEquals("NSW", rows[3].code)
        assertEquals(rows.size, rows.map { it.id }.toSet().size)
    }

    @Test
    fun aGrantNoInstalledEmulatorClaimsShowsItsProvider() {
        val rows = keptRows(listOf(azahar), { emptyList() }, listOf(HeldGrant("content://com.example.docs/tree/x", "com.example.docs", read = true, write = true)))
        assertEquals("com.example.docs", rows.single().name)
        assertNull(rows.single().code)
        assertEquals("Remove this grant?", removeText(rows.single()).first)
    }

    @Test
    fun removingSaysWhatChangesAndWhatDoesNot() {
        val (folderTitle, folderBody) = removeText(Kept.Folder("azahar", "Azahar", "3DS", "/storage/emulated/0/Azahar"))
        assertEquals("Remove Azahar's folder?", folderTitle)
        assertTrue(folderBody.startsWith("SaveSwap stops reading /storage/emulated/0/Azahar for Azahar."))
        val (grantTitle, grantBody) = removeText(Kept.Grant("content://x/tree/root", "x", read = true, write = true, "Eden", "NSW"))
        assertEquals("Remove Eden's grant?", grantTitle)
        assertTrue(grantBody.endsWith("To allow it again, choose Eden on Emulators."))
    }

    @Test
    fun licenceLinesBecomeParagraphsAndHeadings() {
        val parts = licenceParts(
            """
            Copyright 2020 The Archivo Project Authors

            -----------------------------------------------------------
            SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007
            -----------------------------------------------------------

            PREAMBLE
            The goals of the Open Font License (OFL) are to stimulate worldwide
            development of collaborative   font projects.

            DISCLAIMER
            THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
            OTHER DEALINGS IN THE FONT SOFTWARE.
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                LicencePart("Copyright 2020 The Archivo Project Authors", heading = false),
                LicencePart("SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007", heading = false),
                LicencePart("PREAMBLE", heading = true),
                LicencePart("The goals of the Open Font License (OFL) are to stimulate worldwide development of collaborative font projects.", heading = false),
                LicencePart("DISCLAIMER", heading = true),
                LicencePart("THE FONT SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, OTHER DEALINGS IN THE FONT SOFTWARE.", heading = false),
            ),
            parts,
        )
    }

    @Test
    fun theBundledLicencesReadWhole() {
        for (licence in Licence.entries) {
            val text = File("src/main/assets/${licence.asset}").readText()
            val parts = licenceParts(text)
            assertTrue(licence.name, parts.size > 10)
            assertTrue(licence.name, parts.none { p -> p.text.all { it == '-' } })
            // Every word outside the ruler lines is kept, in order.
            val words = text.lines().map { it.trim() }.filterNot { it.isNotEmpty() && it.all { c -> c == '-' || c == '=' } }
                .flatMap { it.split(Regex("\\s+")) }.filter { it.isNotEmpty() }
            assertEquals(licence.name, words, parts.flatMap { it.text.split(" ") })
        }
        val ofl = licenceParts(File("src/main/assets/${Licence.ARCHIVO.asset}").readText())
        assertTrue(LicencePart("PERMISSION & CONDITIONS", heading = true) in ofl)
        assertTrue(ofl.last().text.startsWith("THE FONT SOFTWARE IS PROVIDED"))
        val apache = licenceParts(File("src/main/assets/${Licence.SYMBOLS.asset}").readText())
        assertTrue(LicencePart("END OF TERMS AND CONDITIONS", heading = true) in apache)
    }

    private fun emulator(id: String, name: String, vararg systems: GameSystem, authority: String?): InstalledEmulator {
        val routes = listOfNotNull(
            authority?.let { AccessRoute(RouteKind.PROVIDER, authority = it, rootId = "root", verified = false) },
            AccessRoute(RouteKind.ALL_FILES, userPicks = true, verified = false),
        )
        val pkg = "dev.example.$id"
        return InstalledEmulator(EmulatorEntry(id, name, systems.toList(), listOf(PackageRef(pkg)), routes = routes), pkg, name)
    }
}
