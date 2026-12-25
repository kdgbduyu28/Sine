package com.sine.player.household

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HouseholdKeyTest {
    private val ours = HouseholdKey.from("ABCDEFGHJK")
    private val message = JSONObject().put("path", "/servers").put("body", "Señor ₱")

    @Test
    fun `codes are easy to type back`() {
        val code = HouseholdKey.newCode()
        assertEquals(HouseholdKey.CODE_LENGTH, code.length)
        assertTrue(code.none { it in "01IO" })
        assertEquals("ABCDE-FGHJK", HouseholdKey.pretty("ABCDEFGHJK"))
        assertEquals(code, HouseholdKey.clean(" ${HouseholdKey.pretty(code).lowercase()} "))
    }

    @Test
    fun `TVs with the same code recognise and understand each other`() {
        val theirs = HouseholdKey.from("ABCDEFGHJK")
        assertEquals(ours.tag, theirs.tag)
        val sent = ours.sealRequest(message)
        val opened = theirs.openRequest(sent.bytes)!!
        assertEquals("Señor ₱", opened.content.getString("body"))
        val reply = theirs.sealReply(JSONObject().put("status", 200), opened.id)
        assertEquals(200, ours.openReply(reply, sent.id)!!.getInt("status"))
    }

    @Test
    fun `another code can't read or make messages`() {
        val stranger = HouseholdKey.from("ABCDEFGHJL")
        assertNotEquals(ours.tag, stranger.tag)
        assertNull(stranger.openRequest(ours.sealRequest(message).bytes))
        assertNull(ours.openRequest(stranger.sealRequest(message).bytes))
        assertFalse(String(ours.sealRequest(message).bytes, Charsets.ISO_8859_1).contains("servers"))
    }

    @Test
    fun `changed, cut off and mixed up messages are refused`() {
        val sent = ours.sealRequest(message)
        val changed = sent.bytes.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNull(ours.openRequest(changed))
        assertNull(ours.openRequest(sent.bytes.copyOf(20)))
        assertNull(ours.openRequest(ByteArray(0)))
        // A request isn't a reply, and a reply only answers its own request.
        assertNull(ours.openReply(sent.bytes, sent.id))
        assertNull(ours.openReply(ours.sealReply(message, sent.id), ours.sealRequest(message).id))
    }

    @Test
    fun `a recorded request works once`() {
        val seen = SeenRequests(max = 2)
        assertTrue(seen.add(byteArrayOf(1)))
        assertFalse(seen.add(byteArrayOf(1)))
        assertTrue(seen.add(byteArrayOf(2)))
        assertTrue(seen.add(byteArrayOf(3)))
        assertFalse(seen.add(byteArrayOf(3)))
    }
}
