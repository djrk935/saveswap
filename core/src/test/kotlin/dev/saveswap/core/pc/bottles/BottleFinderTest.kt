package dev.saveswap.core.pc.bottles

import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import dev.saveswap.core.fs.VfsException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BottleFinderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun put(rel: String, text: String = "x") = File(tmp.root, rel).apply { parentFile.mkdirs(); writeText(text) }

    private fun dir(rel: String) = File(tmp.root, rel).apply { mkdirs() }

    private fun link(rel: String, target: File) {
        Files.createSymbolicLink(File(tmp.root, rel).toPath(), target.toPath())
    }

    @Test
    fun gameHubBottlesAreChildFoldersWithDriveCInside() {
        val home = "files/usr/home"
        dir("$home/virtual_containers/7281/drive_c/users/steamuser")
        dir("$home/virtual_containers/3939/drive_c")
        dir("$home/virtual_containers/empty")
        put("$home/virtual_containers/notes.txt")
        put("$home/virtual_containers/odd/drive_c")
        dir("$home/containers/1/drive_c")
        dir("$home/components/wine/drive_c")
        link("$home/virtual_containers/9999", dir("outside/9999/drive_c").parentFile)
        val vfs = LocalVfs(tmp.root)

        val bottles = BottleFinder.findGameHubBottles(
            vfs,
            listOf(
                RelPath.of("$home/virtual_containers"),
                RelPath.of("$home/containers"),
                RelPath.of("$home/missing"),
            ),
        )

        assertEquals(listOf("3939", "7281", "1"), bottles.map { it.label })
        assertEquals(RelPath.of("$home/virtual_containers/3939/drive_c"), bottles[0].driveC)
        assertEquals(RelPath.of("$home/containers/1/drive_c"), bottles[2].driveC)
        assertTrue(bottles.all { it.vfs === vfs })
        assertEquals("steamuser", bottles[1].user())
    }

    @Test
    fun neverListsTheProviderRoot() {
        dir("1/drive_c")
        assertFailsWith<IllegalArgumentException> { BottleFinder.findGameHubBottles(LocalVfs(tmp.root), listOf(RelPath.ROOT)) }
        assertFailsWith<IllegalArgumentException> { BottleFinder.findWinlatorBottles(LocalVfs(tmp.root), RelPath.ROOT) }
    }

    @Test
    fun winlatorBottlesAreNamedByTheirContainerJson() {
        val home = "files/imagefs/home"
        dir("$home/xuser-1/.wine/drive_c/users/xuser")
        put("$home/xuser-1/.container", """{"id":1,"name":"Elden Ring","screenSize":"1280x720","drives":"D:/storage/emulated/0/Download"}""")
        dir("$home/xuser-2/.wine/drive_c")
        dir("$home/xuser-10/.wine/drive_c")
        put("$home/xuser-10/.container", "{not json")
        dir("$home/xuser-3/.wine/drive_c")
        put("$home/xuser-3/.container", """{"id":3,"name":"   "}""")
        dir("$home/xuser-7/.wine/drive_c")
        put("$home/xuser-7/.container", """{"id":7,"name":42}""")
        dir("$home/xuser-6/.wine/drive_c")
        put("$home/xuser-6/.container", """{"name":"${"a".repeat(300_000)}"}""")
        dir("$home/xuser-4/.wine")
        dir("$home/xuser-5")
        dir("$home/other/.wine/drive_c")
        link("$home/xuser", File(tmp.root, "$home/xuser-1"))
        link("$home/xuser-8", File(tmp.root, "$home/xuser-1"))
        val vfs = LocalVfs(tmp.root)

        val bottles = BottleFinder.findWinlatorBottles(vfs, RelPath.of(home))

        assertEquals(
            listOf("Elden Ring", "Container 2", "Container 3", "Container 6", "Container 7", "Container 10"),
            bottles.map { it.label },
        )
        assertEquals(RelPath.of("$home/xuser-1/.wine/drive_c"), bottles[0].driveC)
        assertEquals("xuser", bottles[0].user())
        assertEquals(emptyList(), BottleFinder.findWinlatorBottles(vfs, RelPath.of("files/imagefs/missing")))
    }

    @Test
    fun oddContainerFilesAndNamesNeverCrash() {
        val home = "files/imagefs/home"
        dir("$home/xuser-1/.wine/drive_c")
        put("$home/xuser-1/.container", "[".repeat(200_000)) // nested far past any parser's stack
        dir("$home/xuser-2/.wine/drive_c")
        dir("$home/xuser-2/.container") // a folder where the JSON should be
        val labels = BottleFinder.findWinlatorBottles(LocalVfs(tmp.root), RelPath.of(home)).map { it.label }
        assertEquals(listOf("Container 1", "Container 2"), labels)

        dir("files/usr/home/virtual_containers/bad\\name/drive_c") // a name a RelPath can't carry
        assertFailsWith<VfsException> {
            BottleFinder.findGameHubBottles(LocalVfs(tmp.root), listOf(RelPath.of("files/usr/home/virtual_containers")))
        }
    }

    @Test
    fun aLinkedHomeFolderIsNotFollowed() {
        dir("real/xuser-1/.wine/drive_c")
        dir("files/imagefs")
        link("files/imagefs/home", File(tmp.root, "real"))
        assertEquals(emptyList(), BottleFinder.findWinlatorBottles(LocalVfs(tmp.root), RelPath.of("files/imagefs/home")))
    }
}
