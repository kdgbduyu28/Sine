package com.sine.player.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

class RedactTest {
    @Test
    fun `logs keep the server but not logins or tokens`() {
        assertEquals("Failed to open http://tv.example:8080/…", Redact.urls("Failed to open http://tv.example:8080/live/user/pass/12.ts"))
        assertEquals("open 'https://plex:32400/…' failed", Redact.urls("open 'https://plex:32400/library/parts/1?X-Plex-Token=abc' failed"))
        assertEquals("smb://nas/…", Redact.urls("smb://me:secret@nas/Media/a.mkv"))
    }

    @Test
    fun `local paths and plain text stay readable`() {
        val line = "Can't read file:///storage/emulated/0/a.mkv (No such file)"
        assertEquals(line, Redact.urls(line))
    }
}
