package dev.saveswap.core.pc.ludusavi

import dev.saveswap.core.convert.ConvertException
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LudusaviMappingTest {

    @Test
    fun readsAFullBackupExactlyAsLudusaviWritesIt() {
        // Ludusavi's own fixture, tests/backup/game1/mapping.yaml.
        val m = LudusaviMapping.parse(
            """
            ---
            name: game1
            drives:
              drive-X: "X:"
            backups:
              - name: "."
                when: "2000-01-02T03:04:05Z"
                files:
                  "X:/file1.txt":
                    hash: 3a52ce780950d4d969792a2559cd519d7ee8c727
                    size: 1
                  "X:/file2.txt":
                    hash: 9d891e731f75deae56884d79e9816736b7488080
                    size: 2
                registry:
                  hash: ~
                children: []
            """.trimIndent(),
        )
        assertEquals("game1", m.name)
        assertEquals(mapOf("drive-X" to "X:"), m.drives)
        val full = m.backups.single()
        assertEquals(".", full.name)
        assertEquals("2000-01-02T03:04:05Z", full.time)
        assertEquals(LudusaviFile("3a52ce780950d4d969792a2559cd519d7ee8c727", 1), full.files["X:/file1.txt"])
        assertEquals(LudusaviRegistry(null), full.registry)
        assertEquals(emptyList(), full.children)

        val state = m.newestState()
        assertEquals(
            listOf(
                LudusaviStateFile("X:/file1.txt", ".", "3a52ce780950d4d969792a2559cd519d7ee8c727", 1),
                LudusaviStateFile("X:/file2.txt", ".", "9d891e731f75deae56884d79e9816736b7488080", 2),
            ),
            state.files,
        )
        assertFalse(state.hasRegistry)
        assertEquals("2000-01-02T03:04:05Z", state.time)
    }

    @Test
    fun newestStateIsTheLastFullBackupPlusItsLastChild() {
        val m = LudusaviMapping.parse(
            """
            ---
            name: Game
            drives:
              drive-C: "C:"
            backups:
              - name: backup-20250101T000000Z
                when: "2025-01-01T00:00:00Z"
                files:
                  "C:/old.sav":
                    hash: ${sha1("old")}
                    size: 3
                registry:
                  hash: ~
                children: []
              - name: backup-20260101T000000Z
                when: "2026-01-01T00:00:00Z"
                files:
                  "C:/s/a.sav":
                    hash: ${sha1("a1")}
                    size: 2
                  "C:/s/b.sav":
                    hash: ${sha1("b1")}
                    size: 2
                  "C:/s/c.sav":
                    hash: ${sha1("c1")}
                    size: 2
                  "C:/s/d.sav":
                    hash: ${sha1("d1")}
                    size: 2
                registry:
                  hash: ${sha1("registry")}
                children:
                  - name: backup-20260102T000000Z-diff
                    when: "2026-01-02T00:00:00Z"
                    files:
                      "C:/s/a.sav":
                        hash: ${sha1("a2")}
                        size: 2
                      "C:/s/b.sav": ~
                    registry:
                      hash: ~
                  - name: backup-20260103T000000Z-diff
                    when: "2026-01-03T00:00:00Z"
                    files:
                      "C:/s/b.sav":
                        hash: ${sha1("b3")}
                        size: 2
                      "C:/s/c.sav": ~
                      "C:/s/e.sav":
                        hash: ${sha1("e3")}
                        size: 2
                    registry: ~
            """.trimIndent(),
        )
        val diff = m.backups.last().children.last()
        assertNull(diff.files["C:/s/c.sav"])
        assertTrue("C:/s/c.sav" in diff.files)
        assertNull(diff.registry)

        val state = m.newestState()
        val last = "backup-20260103T000000Z-diff"
        val full = "backup-20260101T000000Z"
        assertEquals(
            listOf(
                // The last child's own files first...
                LudusaviStateFile("C:/s/b.sav", last, sha1("b3"), 2),
                LudusaviStateFile("C:/s/e.sav", last, sha1("e3"), 2),
                // ...then what it inherits: a.sav from the full backup (the first child doesn't count), d.sav
                // unchanged; c.sav is removed ('~') and old.sav belongs to an older full backup.
                LudusaviStateFile("C:/s/a.sav", full, sha1("a1"), 2),
                LudusaviStateFile("C:/s/d.sav", full, sha1("d1"), 2),
            ),
            state.files,
        )
        assertTrue(state.hasRegistry, "registry: ~ in a child keeps the full backup's registry")
        assertEquals("2026-01-03T00:00:00Z", state.time)
    }

    @Test
    fun aChildDecidesTheRegistryWhenItSaysAnything() {
        fun mapping(fullHash: String, childRegistry: String) = LudusaviMapping.parse(
            "name: g\nbackups:\n  - name: full\n    registry:\n      hash: $fullHash\n" +
                "    children:\n      - name: diff\n        registry:$childRegistry\n",
        )
        assertFalse(mapping(sha1("r"), "\n          hash: ~").newestState().hasRegistry)
        assertTrue(mapping("~", "\n          hash: ${sha1("r2")}").newestState().hasRegistry)
        assertFalse(mapping("~", " ~").newestState().hasRegistry)
    }

    @Test
    fun everyFieldMayBeMissingAsInLudusavi() {
        val m = LudusaviMapping.parse("backups:\n  - name: \".\"\n    files:\n      \"C:/a\":\n        hash: abc\n")
        assertEquals("", m.name)
        assertEquals(emptyMap(), m.drives)
        assertEquals(
            LudusaviFullBackup(".", null, mapOf("C:/a" to LudusaviFile("abc", 0)), LudusaviRegistry(null), emptyList()),
            m.backups.single(),
        )
        assertEquals(LudusaviMapping("legacy", mapOf("drive-C" to "C:"), emptyList()), LudusaviMapping.parse("name: legacy\ndrives:\n  drive-C: \"C:\"\n"))
        assertEquals(emptyList(), LudusaviMapping("x", emptyMap(), emptyList()).newestState().files)
    }

    @Test
    fun scalarsStayTheTextThatWasWritten() {
        assertEquals("007", LudusaviMapping.parse("name: 007").name)
        assertEquals("\${HOME}", LudusaviMapping.parse("name: \${HOME}").name)
        assertEquals("true", LudusaviMapping.parse("name: true").name)
    }

    @Test
    fun refusesWhatLudusaviWouldNotWrite() {
        val nested = "[".repeat(20_000) + "]".repeat(20_000)
        for (bad in listOf(
            "",
            "~",
            "- a\n- b",
            "name: [unclosed",
            "name: g\nbackups: {}",
            "name: g\nname: h",
            "--- a\n--- b",
            "drives:\n  ../x: \"C:\"",
            "drives:\n  a/b: \"C:\"",
            "backups:\n  - name: ../x",
            "backups:\n  - name: a/b",
            "backups:\n  - files: {}",
            "backups:\n  - name: a\n    files:\n      \"C:/a\": ~",
            "backups:\n  - name: a\n    files:\n      \"C:/a\":\n        size: -1",
            "backups:\n  - name: a\n    files:\n      \"C:/a\":\n        size: lots",
            "backups:\n  - name: a\n    files:\n      \"C:/a\":\n        hash: [1]",
            "a: &a [x, x]\nb: [*a, *a]",
            "name: !!int 5",
            nested,
        )) {
            assertFailsWith<ConvertException>(bad.take(60)) { LudusaviMapping.parse(bad) }
        }
    }
}
