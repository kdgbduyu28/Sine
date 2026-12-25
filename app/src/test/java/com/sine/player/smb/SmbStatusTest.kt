package com.sine.player.smb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbStatusTest {
    @Test
    fun `a missing file keeps the connection, an expired session doesn't`() {
        assertTrue(SmbConnections.isAboutTheFile("STATUS_OBJECT_NAME_NOT_FOUND"))
        assertTrue(SmbConnections.isAboutTheFile("STATUS_ACCESS_DENIED"))
        assertFalse(SmbConnections.isAboutTheFile("STATUS_USER_SESSION_DELETED"))
        assertFalse(SmbConnections.isAboutTheFile("STATUS_NETWORK_NAME_DELETED"))
    }
}
