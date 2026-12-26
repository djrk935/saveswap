package dev.saveswap.core.pc

import dev.saveswap.core.fs.LocalVfs
import dev.saveswap.core.fs.RelPath
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals

class BottleTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun picksTheOneNonSystemUserElseSteamuser() {
        val vfs = LocalVfs(tmp.root)
        val bottle = Bottle(vfs, RelPath.of("c1/drive_c"), "c1")
        assertEquals("steamuser", bottle.user())
        vfs.mkdirs(RelPath.of("c1/drive_c/users/Public"))
        vfs.mkdirs(RelPath.of("c1/drive_c/users/xuser"))
        assertEquals("xuser", bottle.user())
        assertEquals(RelPath.of("c1/drive_c/users/xuser"), bottle.userHome())
        vfs.mkdirs(RelPath.of("c1/drive_c/users/other"))
        assertEquals("steamuser", bottle.user())
    }
}
