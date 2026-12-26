package dev.saveswap.core.pc.bottles

import dev.saveswap.core.fs.Entry
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.Vfs
import dev.saveswap.core.fs.VfsException
import dev.saveswap.core.fs.readBytes
import dev.saveswap.core.pc.Bottle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

/**
 * Finds the Wine bottles of the PC-game apps (design §5.6 "Picking the bottle"). Only the folders given are
 * listed, never a provider's root, and no link is followed (walking rules). Throws [VfsException] when a given
 * folder can't be read or holds a name a path can't carry, and [IllegalArgumentException] for the root itself.
 */
object BottleFinder {
    /**
     * GameHub Lite / BannerHub: one bottle per child of each of [containerParents] that has drive_c directly
     * inside, labelled by the child's name. The parents are files/usr/home/virtual_containers (one bottle per
     * game, `<id>` likely a GameHub catalog ID [GUESS]) and files/usr/home/containers [LIKELY, §8].
     */
    fun findGameHubBottles(vfs: Vfs, containerParents: List<RelPath>): List<Bottle> = containerParents.flatMap { parent ->
        require(!parent.isRoot) { "Never list a provider's root" }
        if (!vfs.isRealFolder(parent)) return@flatMap emptyList()
        vfs.children(parent)
            .filter { it.isDirectory && !it.isSymlink && vfs.isRealFolder(it.path.child(DRIVE_C)) }
            .sortedBy { it.name }
            .map { Bottle(vfs, it.path.child(DRIVE_C), it.name) }
    }

    /**
     * Winlator Cmod and Ludashi: one bottle per `xuser-<N>/.wine/drive_c` in [homeDir] (files/imagefs/home),
     * labelled by the `name` in that container's `xuser-<N>/.container` JSON, else "Container <N>" [VERIFIED,
     * Winlator and Cmod Container.java]. The `xuser` link to the active container is skipped, as is a linked
     * [homeDir].
     */
    fun findWinlatorBottles(vfs: Vfs, homeDir: RelPath): List<Bottle> {
        require(!homeDir.isRoot) { "Never list a provider's root" }
        if (!vfs.isRealFolder(homeDir)) return emptyList()
        return vfs.children(homeDir)
            .filter { it.isDirectory && !it.isSymlink && CONTAINER.matches(it.name) }
            .sortedWith(compareBy({ it.name.length }, { it.name }))
            .mapNotNull { container ->
                val wine = container.path.child(".wine")
                if (!vfs.isRealFolder(wine) || !vfs.isRealFolder(wine.child(DRIVE_C))) return@mapNotNull null
                val label = containerName(vfs, container.path) ?: "Container ${container.name.removePrefix("xuser-")}"
                Bottle(vfs, wine.child(DRIVE_C), label)
            }
    }

    private const val DRIVE_C = "drive_c"
    private val CONTAINER = Regex("xuser-[0-9]+")

    /** Winlator's settings files are a few KB; anything bigger isn't one. */
    private const val MAX_CONTAINER_JSON = 256L * 1024

    /** The non-blank `name` string of [container]'s .container JSON, or null when it is missing or malformed. */
    private fun containerName(vfs: Vfs, container: RelPath): String? = try {
        val json = Json.parseToJsonElement(vfs.readBytes(container.child(".container"), MAX_CONTAINER_JSON).toString(Charsets.UTF_8))
        ((json as? JsonObject)?.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null // kotlinx.serialization's SerializationException, for text that isn't JSON
    }

    private fun Vfs.isRealFolder(path: RelPath) = stat(path)?.let { it.isDirectory && !it.isSymlink } == true

    /** [Vfs.list], with a child name RelPath refuses (such as one holding '\') reported as unreadable, not a crash. */
    private fun Vfs.children(dir: RelPath): List<Entry> = try {
        list(dir)
    } catch (e: IllegalArgumentException) {
        throw VfsException("Can't list $dir: ${e.message}", e)
    }
}
