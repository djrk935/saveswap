package dev.saveswap.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.DocumentsContract
import dev.saveswap.core.catalog.Catalog
import dev.saveswap.core.catalog.EmulatorEntry

/** A catalog entry found on this device, its "{pkg}" placeholders filled for [packageId]. */
class InstalledEmulator(val entry: EmulatorEntry, val packageId: String, val appLabel: String) {
    /**
     * Stable id for backups, history and settings: the entry id, plus the package when the entry covers
     * several packages (two GameHub Lite variants must never share a backup folder).
     */
    val key: String get() = if (entry.packages.size > 1) "${entry.id}@$packageId" else entry.id
}

/** Finds the catalog's emulators among installed apps (design §5.2). Visibility comes from the manifest's queries. */
object Installed {
    @Suppress("DEPRECATION") // the flag-object overloads need API 33; minSdk is 30
    fun find(context: Context, catalog: Catalog): List<InstalledEmulator> {
        val pm = context.packageManager
        val authorities = pm.queryIntentContentProviders(Intent(DocumentsContract.PROVIDER_INTERFACE), 0)
            .mapNotNull { it.providerInfo }
            .groupBy({ it.packageName }, { it.authority.orEmpty() })
            .mapValues { (_, values) -> values.flatMap { it.split(';') }.filter { it.isNotEmpty() } }
        val found = ArrayList<InstalledEmulator>()
        for (pkg in catalog.emulators.flatMap { e -> e.packages.map { it.id } }.distinct()) {
            val info = try {
                pm.getApplicationInfo(pkg, 0)
            } catch (e: PackageManager.NameNotFoundException) {
                continue
            }
            val label = info.loadLabel(pm).toString()
            catalog.detect(pkg, authorities[pkg].orEmpty(), label).forEach { found += InstalledEmulator(it, pkg, label) }
        }
        return found.sortedBy { it.entry.displayName.lowercase() }
    }
}
