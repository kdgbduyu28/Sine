package com.sine.player.backup

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupTest {
    @Test
    fun `reads typed values`() {
        val root = JSONObject("""{"prefs":{"settings":{"a":{"t":"b","v":true},"b":{"t":"l","v":5},"c":{"t":"f","v":1.5},"d":{"t":"ss","v":["x","y"]},"e":{"t":"new","v":1}}}}""")
        assertEquals(mapOf("settings" to mapOf("a" to true, "b" to 5L, "c" to 1.5f, "d" to setOf("x", "y"))), Backup.parse(root))
    }

    @Test
    fun `a damaged file is refused as a whole`() {
        val damaged = listOf(
            """{"prefs":{"settings":{"a":{"t":"b","v":true}},"smb_servers":{"servers":"oops"}}}""",
            """{"prefs":{"../files/x":{}}}""",
            """{"version":1}""",
        )
        damaged.forEach { assertTrue(runCatching { Backup.parse(JSONObject(it)) }.isFailure) }
    }
}
