package app.futureme.core.crypto

import app.futureme.testutil.InMemoryKeyRing
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random

class StreamCryptoTest {
    private val ring = InMemoryKeyRing()
    private val sc = StreamCrypto(ring, chunkSize = 1024)

    private fun enc(data: ByteArray, ctx: String = "f"): ByteArray = ByteArrayOutputStream().also { sc.encrypt(ByteArrayInputStream(data), it, ctx) }.toByteArray()
    private fun dec(blob: ByteArray, ctx: String = "f"): ByteArray = ByteArrayOutputStream().also { sc.decrypt(ByteArrayInputStream(blob), it, ctx) }.toByteArray()
    private fun failure(blob: ByteArray, ctx: String = "f"): CryptoFailure = try { dec(blob, ctx); fail("expected failure"); throw IllegalStateException() } catch (e: CryptoException) { e.failure }

    @Test fun roundTripVariousSizes() {
        for (n in listOf(0, 1, 15, 16, 1023, 1024, 1025, 2048, 4097, 100_000)) {
            val data = ByteArray(n).also { Random(n.toLong()).nextBytes(it) }
            assertArrayEquals("size $n", data, dec(enc(data)))
        }
    }

    @Test fun ciphertextHidesContent() {
        val data = "PLAINTEXT-MARKER".repeat(200).toByteArray()
        assertFalse(String(enc(data), Charsets.ISO_8859_1).contains("PLAINTEXT-MARKER"))
    }

    @Test fun truncatedAtChunkBoundaryIsDetected() {
        val blob = enc(ByteArray(4096) { 1 })
        val cut = blob.copyOf(StreamCrypto.HEADER_SIZE + 2 * (1024 + 16)) // drop the final chunks
        assertEquals(CryptoFailure.AUTH_FAILED, failure(cut))
    }

    @Test fun truncatedMidChunkIsDetected() {
        val blob = enc(ByteArray(3000) { 1 })
        assertTrue(failure(blob.copyOf(blob.size - 5)) in setOf(CryptoFailure.AUTH_FAILED, CryptoFailure.MALFORMED))
    }

    @Test fun reorderedChunksAreDetected() {
        val blob = enc(ByteArray(3 * 1024 + 10) { it.toByte() })
        val h = StreamCrypto.HEADER_SIZE; val c = 1024 + 16
        val swapped = blob.copyOfRange(0, h) + blob.copyOfRange(h + c, h + 2 * c) + blob.copyOfRange(h, h + c) + blob.copyOfRange(h + 2 * c, blob.size)
        assertEquals(CryptoFailure.AUTH_FAILED, failure(swapped))
    }

    @Test fun anyFlippedByteIsDetected() {
        val blob = enc(ByteArray(2500) { 3 })
        for (i in blob.indices step 37) {
            val bad = blob.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            try { dec(bad); fail("byte $i not detected") } catch (e: CryptoException) { /* expected */ }
        }
    }

    @Test fun contextMismatchFails() = assertEquals(CryptoFailure.AUTH_FAILED, failure(enc(ByteArray(10)), "other"))

    @Test fun emptyOrShortInputIsMalformed() {
        assertEquals(CryptoFailure.MALFORMED, failure(ByteArray(0)))
        assertEquals(CryptoFailure.MALFORMED, failure(enc(ByteArray(5)).copyOf(10)))
    }

    @Test fun missingAndWrongKey() {
        val blob = enc(ByteArray(10))
        val id = StreamCrypto.keyIdOf(blob)!!
        ring.put(DataKey(id, ByteArray(32) { 9 }))
        assertEquals(CryptoFailure.WRONG_KEY, failure(blob))
        ring.forget(id)
        assertEquals(CryptoFailure.MISSING_KEY, failure(blob))
    }

    @Test fun oldKeyStillDecryptsAfterRotation() {
        val data = ByteArray(5000) { 2 }
        val blob = enc(data); ring.rotate()
        assertArrayEquals(data, dec(blob))
    }
}
