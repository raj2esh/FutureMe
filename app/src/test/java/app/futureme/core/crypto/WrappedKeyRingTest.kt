package app.futureme.core.crypto

import app.futureme.testutil.SoftwareKeyWrapper
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WrappedKeyRingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val wrapper = SoftwareKeyWrapper()
    private fun file() = File(tmp.root, "keyring.json")

    @Test fun createsAndPersistsKeys() {
        val a = WrappedKeyRing(file(), wrapper)
        val blob = FieldCipher(a).encryptString("hi", "c")
        val b = WrappedKeyRing(file(), wrapper) // "process restart"
        assertEquals(KeyRingStatus.READY, b.status())
        assertEquals("hi", FieldCipher(b).decryptString(blob, "c").getOrThrow())
    }

    @Test fun fileDoesNotContainRawKey() {
        val a = WrappedKeyRing(file(), wrapper)
        val raw = java.util.Base64.getEncoder().encodeToString(a.current().material())
        assertFalse(file().readText().contains(raw))
    }

    @Test fun rotationAddsKeyAndPersists() {
        val a = WrappedKeyRing(file(), wrapper)
        val first = a.current().id
        val second = a.rotate().id
        assertTrue(second > first)
        val b = WrappedKeyRing(file(), wrapper)
        assertEquals(second, b.current().id)
        assertEquals(setOf(first, second), b.ids())
    }

    @Test fun discardRefusesCurrentAndRemovesOld() {
        val a = WrappedKeyRing(file(), wrapper)
        val first = a.current().id
        a.rotate()
        a.discard(first)
        assertEquals(1, WrappedKeyRing(file(), wrapper).ids().size)
        try { a.discard(a.current().id); fail() } catch (e: IllegalArgumentException) {}
    }

    @Test fun lostMasterKeyReportsLostAndDoesNotOverwriteFile() {
        WrappedKeyRing(file(), wrapper)
        val before = file().readText()
        val broken = WrappedKeyRing(file(), SoftwareKeyWrapper()) // different master key = Keystore key gone
        assertEquals(KeyRingStatus.LOST, broken.status())
        assertEquals(before, file().readText())
        try { broken.current(); fail() } catch (e: CryptoException) { assertEquals(CryptoFailure.KEYS_UNAVAILABLE, e.failure) }
        try { broken.rotate(); fail() } catch (e: CryptoException) {}
        assertEquals(before, file().readText())
    }

    @Test fun corruptKeyFileReportsLostAndIsKept() {
        WrappedKeyRing(file(), wrapper)
        file().writeText("{ not json")
        val r = WrappedKeyRing(file(), wrapper)
        assertEquals(KeyRingStatus.LOST, r.status())
        assertEquals("{ not json", file().readText())
    }

    @Test fun resetLostKeysMovesFileAsideAndNeverReusesIds() {
        val a = WrappedKeyRing(file(), wrapper)
        a.rotate()
        val oldMax = a.ids().max()
        val oldBlob = FieldCipher(a).encryptString("old", "c")
        val lost = WrappedKeyRing(file(), SoftwareKeyWrapper())
        val aside = lost.resetLostKeys()
        assertNotNull(aside); assertTrue(aside!!.exists())
        assertEquals(KeyRingStatus.READY, lost.status())
        assertTrue(lost.current().id > oldMax)
        val r = FieldCipher(lost).decrypt(oldBlob, "c")
        assertTrue(r is DecryptResult.Failure) // old data stays unreadable, never mis-decrypted
        assertEquals(CryptoFailure.MISSING_KEY, (r as DecryptResult.Failure).reason)
    }

    @Test fun unreadableKeyBlobsSurviveRotation() {
        val a = WrappedKeyRing(file(), wrapper)
        a.rotate()
        // second wrapper can read nothing -> LOST, cannot rotate (blobs preserved)
        val partial = WrappedKeyRing(file(), wrapper)
        assertEquals(2, partial.ids().size)
        partial.rotate()
        assertEquals(3, WrappedKeyRing(file(), wrapper).ids().size)
    }

    @Test(expected = IllegalStateException::class) fun resetRequiresLost() {
        WrappedKeyRing(file(), wrapper).resetLostKeys()
    }
}
