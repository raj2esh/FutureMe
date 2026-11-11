package app.futureme.core.crypto

import app.futureme.testutil.InMemoryKeyRing
import org.junit.Assert.*
import org.junit.Test

class FieldCipherTest {
    private val ring = InMemoryKeyRing()
    private val cipher = FieldCipher(ring)

    private fun failure(blob: ByteArray, ctx: String = "c") = (cipher.decrypt(blob, ctx) as DecryptResult.Failure).reason

    @Test fun roundTrip() {
        val blob = cipher.encryptString("Dear future me — ünïcode ✓", "c")
        assertEquals("Dear future me — ünïcode ✓", cipher.decryptString(blob, "c").getOrThrow())
    }

    @Test fun emptyPlaintextRoundTrips() {
        assertEquals("", cipher.decryptString(cipher.encryptString("", "c"), "c").getOrThrow())
    }

    @Test fun ciphertextDoesNotContainPlaintext() {
        val blob = cipher.encryptString("SECRET-LETTER-TEXT", "c")
        assertFalse(String(blob, Charsets.ISO_8859_1).contains("SECRET"))
    }

    @Test fun noncesAreUnique() {
        val nonces = (1..2000).map { cipher.encryptString("x", "c").copyOfRange(11, 23).toList() }.toSet()
        assertEquals(2000, nonces.size)
    }

    @Test fun sameInputGivesDifferentCiphertext() {
        assertNotEquals(cipher.encryptString("x", "c").toList(), cipher.encryptString("x", "c").toList())
    }

    @Test fun headerCarriesVersionAndKeyId() {
        val blob = cipher.encryptString("x", "c")
        assertEquals(1, blob[2].toInt())
        assertEquals(ring.current().id, FieldCipher.keyIdOf(blob))
    }

    @Test fun everyFlippedByteIsDetected() {
        val blob = cipher.encryptString("tamper me", "c")
        for (i in blob.indices) {
            val bad = blob.copyOf().also { it[i] = (it[i].toInt() xor 0x01).toByte() }
            assertTrue("byte $i", cipher.decrypt(bad, "c") is DecryptResult.Failure)
        }
    }

    @Test fun flippedCiphertextByteIsAuthFailure() {
        val blob = cipher.encryptString("tamper me", "c")
        blob[blob.size - 1] = (blob[blob.size - 1].toInt() xor 1).toByte()
        assertEquals(CryptoFailure.AUTH_FAILED, failure(blob))
    }

    @Test fun truncationIsMalformedOrAuthFailure() {
        val blob = cipher.encryptString("abcdefghijkl", "c")
        assertEquals(CryptoFailure.MALFORMED, failure(blob.copyOf(20)))
        assertEquals(CryptoFailure.AUTH_FAILED, failure(blob.copyOf(blob.size - 1)))
        assertEquals(CryptoFailure.MALFORMED, failure(ByteArray(0)))
    }

    @Test fun contextBindingStopsBlobSwapping() {
        val blob = cipher.encryptString("x", "capsule:1:content")
        assertEquals(CryptoFailure.AUTH_FAILED, failure(blob, "capsule:2:content"))
    }

    @Test fun garbageIsMalformed() {
        assertEquals(CryptoFailure.MALFORMED, failure(ByteArray(64) { 7 }))
    }

    @Test fun unknownVersionIsReported() {
        val blob = cipher.encryptString("x", "c"); blob[2] = 9
        assertEquals(CryptoFailure.UNSUPPORTED_VERSION, failure(blob))
    }

    @Test fun missingKeyIsReported() {
        val blob = cipher.encryptString("x", "c")
        ring.forget(FieldCipher.keyIdOf(blob)!!)
        assertEquals(CryptoFailure.MISSING_KEY, failure(blob))
    }

    @Test fun wrongKeyIsDistinguishedFromCorruption() {
        val blob = cipher.encryptString("x", "c")
        val id = FieldCipher.keyIdOf(blob)!!
        ring.put(DataKey(id, ByteArray(32) { 5 })) // same id, different material
        assertEquals(CryptoFailure.WRONG_KEY, failure(blob))
    }

    @Test fun lostRingCannotEncrypt() {
        ring.lost = true
        try { cipher.encryptString("x", "c"); fail() } catch (e: CryptoException) { assertEquals(CryptoFailure.KEYS_UNAVAILABLE, e.failure) }
    }

    @Test fun rotationKeepsOldDataReadableAndFlagsMigration() {
        val old = cipher.encryptString("old", "c")
        assertFalse(cipher.needsMigration(old))
        ring.rotate()
        assertTrue(cipher.needsMigration(old))
        assertEquals("old", cipher.decryptString(old, "c").getOrThrow())
        val fresh = cipher.encryptString("new", "c")
        assertFalse(cipher.needsMigration(fresh))
        assertEquals(ring.current().id, FieldCipher.keyIdOf(fresh))
    }
}
