package com.sine.player.household

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * What the household code protects messages between TVs with. The code itself never leaves a TV:
 * a message can only be read, or made, by a TV that has the same code. Requests and replies carry
 * server passwords, so both are encrypted (AES-GCM).
 */
class HouseholdKey private constructor(private val key: ByteArray) {
    /** Announced on the network so TVs only list peers from the same household. */
    val tag: String = MessageDigest.getInstance("SHA-256").run {
        update(key)
        digest("tag".toByteArray())
    }.take(8).joinToString("") { "%02x".format(it) }

    /** An encrypted message; [id] is its random part, which the reply is tied to. */
    class Sealed(val id: ByteArray, val bytes: ByteArray)

    class Opened(val id: ByteArray, val content: JSONObject)

    fun sealRequest(content: JSONObject): Sealed = seal(content, REQUEST)

    /** Null when it wasn't made with the same code. */
    fun openRequest(bytes: ByteArray): Opened? = open(bytes, REQUEST)

    fun sealReply(content: JSONObject, requestId: ByteArray): ByteArray = seal(content, REPLY + requestId).bytes

    fun openReply(bytes: ByteArray, requestId: ByteArray): JSONObject? = open(bytes, REPLY + requestId)?.content

    private fun seal(content: JSONObject, purpose: ByteArray): Sealed {
        val nonce = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
        return Sealed(nonce, nonce + cipher(Cipher.ENCRYPT_MODE, nonce, purpose).doFinal(content.toString().toByteArray()))
    }

    private fun open(bytes: ByteArray, purpose: ByteArray): Opened? {
        if (bytes.size <= NONCE_BYTES) return null
        val nonce = bytes.copyOf(NONCE_BYTES)
        return runCatching {
            Opened(nonce, JSONObject(String(cipher(Cipher.DECRYPT_MODE, nonce, purpose).doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES))))
        }.getOrNull()
    }

    private fun cipher(mode: Int, nonce: ByteArray, purpose: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        updateAAD(purpose)
    }

    companion object {
        const val CODE_LENGTH = 10
        private const val NONCE_BYTES = 12
        private const val ROUNDS = 100_000
        private val REQUEST = "sine request".toByteArray()
        private val REPLY = "sine reply".toByteArray()
        private val random = SecureRandom()

        /** Easy-to-type characters (no 0/O or 1/I). */
        private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun newCode(): String = (1..CODE_LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")

        /** The code as typed: any case, with or without the dash it's shown with. */
        fun clean(typed: String): String = typed.uppercase(java.util.Locale.US).filter { it.isLetterOrDigit() }

        /** "ABCDE-FGHJK" is easier to copy from one screen to another. */
        fun pretty(code: String): String = code.chunked(5).joinToString("-")

        /**
         * Slow on purpose (up to a second or so on a TV), so trying out codes against the
         * announced [tag] isn't practical. Not for the main thread.
         */
        fun from(code: String): HouseholdKey {
            // SHA-1 here because Android 7 has no PBKDF2 with SHA-256; it's sound for this use.
            val spec = PBEKeySpec(code.toCharArray(), "sine-household-2".toByteArray(), ROUNDS, 256)
            return HouseholdKey(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded)
        }
    }
}

/** Remembers the latest requests, so one recorded on the network can't be sent again. */
class SeenRequests(private val max: Int = 4096) {
    private val seen = LinkedHashSet<String>()

    /** True the first time [id] comes by. */
    @Synchronized
    fun add(id: ByteArray): Boolean {
        if (!seen.add(id.joinToString("") { "%02x".format(it) })) return false
        if (seen.size > max) seen.remove(seen.first())
        return true
    }
}
