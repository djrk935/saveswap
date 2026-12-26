package dev.saveswap.app

import dev.saveswap.core.catalog.Catalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The manifest must make every catalog app visible (design §5.3) and keep INTERNET out (rule 7). */
class ManifestTest {
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    @Test
    fun everyCatalogPackageIsQueried() {
        val queried = Regex("<package android:name=\"([^\"]+)\"").findAll(manifest).map { it.groupValues[1] }.toSet()
        // The Shizuku manager is looked up by ShizukuAccess.state().
        val needed = Catalog.bundled().emulators.flatMap { e -> e.packages.map { it.id } }.toSet() + "moe.shizuku.privileged.api"
        assertEquals(emptySet<String>(), needed - queried)
        assertTrue(manifest.contains("android.content.action.DOCUMENTS_PROVIDER"))
    }

    @Test
    fun internetPermissionIsRemoved() {
        assertTrue(Regex("android:name=\"android.permission.INTERNET\"\\s+tools:node=\"remove\"").containsMatchIn(manifest))
    }
}
