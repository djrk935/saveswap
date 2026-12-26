package dev.saveswap.core.parse

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IniFileTest {
    @Test
    fun readsSteamEmulatorStyleIni() {
        val ini = IniFile.parse(
            "\uFEFF; header art\n[Steam]\nAppId=335300\nM0 = steam_api64.dll\n\n[Settings]\nUserName=STEAMRIP\n" +
                "[user::saves]\n# comment\nlocal_save_path=./saves\nAppId=1\n",
        )
        assertEquals("335300", ini.get("steam", "APPID"))
        assertEquals("steam_api64.dll", ini.get("Steam", "m0"))
        assertEquals("STEAMRIP", ini.get("Settings", "UserName"))
        assertEquals("./saves", ini.get("user::saves", "local_save_path"))
        assertNull(ini.get("Steam", "missing"))
        assertEquals(setOf("steam", "settings", "user::saves"), ini.sectionNames)
    }
}
