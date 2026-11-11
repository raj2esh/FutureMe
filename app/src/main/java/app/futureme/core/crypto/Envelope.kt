package app.futureme.core.crypto

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/**
 * Versioned authenticated field encryption (AES-256-GCM).
 *
 * Layout v1:  "FM" | version(1) | keyId(4, BE) | keyFingerprint(4) | nonce(12) | ciphertext+tag(16)
 * AAD = the 11 header bytes + a caller-supplied context string (e.g. "capsule:<id>:content"),
 * so a blob cannot be moved to another record/field without failing authentication.
 */
class FieldCipher(private val ring: KeyRing, private val random: SecureRandom = SecureRandom()) {

    fun encrypt(plaintext: ByteArray, context: String): ByteArray {
        val key = ring.current()
        val header = ByteBuffer.allocate(HEADER_SIZE)
            .put(MAGIC_0).put(MAGIC_1).put(VERSION.toByte())
            .putInt(key.id).put(key.fingerprint).array()
        val nonce = ByteArray(NONCE_SIZE).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key.secret(), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(header)
        cipher.updateAAD(context.toByteArray(Charsets.UTF_8))
        return header + nonce + cipher.doFinal(plaintext)
    }

    fun encryptString(text: String, context: String): ByteArray = encrypt(text.toByteArray(Charsets.UTF_8), context)

    fun decrypt(blob: ByteArray, context: String): DecryptResult {
        if (blob.size < HEADER_SIZE + NONCE_SIZE + TAG_BITS / 8) return DecryptResult.Failure(CryptoFailure.MALFORMED)
        val buf = ByteBuffer.wrap(blob)
        if (buf.get() != MAGIC_0 || buf.get() != MAGIC_1) return DecryptResult.Failure(CryptoFailure.MALFORMED)
        if (buf.get().toInt() != VERSION) return DecryptResult.Failure(CryptoFailure.UNSUPPORTED_VERSION)
        val keyId = buf.getInt()
        val fp = ByteArray(4).also { buf.get(it) }
        val key = ring.find(keyId) ?: return DecryptResult.Failure(CryptoFailure.MISSING_KEY)
        if (!fp.contentEquals(key.fingerprint)) return DecryptResult.Failure(CryptoFailure.WRONG_KEY)
        val nonce = ByteArray(NONCE_SIZE).also { buf.get(it) }
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key.secret(), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(blob, 0, HEADER_SIZE)
            cipher.updateAAD(context.toByteArray(Charsets.UTF_8))
            DecryptResult.Ok(cipher.doFinal(blob, HEADER_SIZE + NONCE_SIZE, blob.size - HEADER_SIZE - NONCE_SIZE))
        } catch (e: AEADBadTagException) {
            DecryptResult.Failure(CryptoFailure.AUTH_FAILED)
        } catch (e: javax.crypto.BadPaddingException) {
            DecryptResult.Failure(CryptoFailure.AUTH_FAILED)
        }
    }

    fun decryptString(blob: ByteArray, context: String): Result<String> = when (val r = decrypt(blob, context)) {
        is DecryptResult.Ok -> Result.success(r.plaintext.toString(Charsets.UTF_8))
        is DecryptResult.Failure -> Result.failure(CryptoException(r.reason))
    }

    /** True if [blob] should be re-encrypted: older format version or not under the current key. */
    fun needsMigration(blob: ByteArray): Boolean {
        val id = keyIdOf(blob) ?: return false
        val version = if (blob.size > 2) blob[2].toInt() else return false
        return version != VERSION || id != ring.current().id
    }

    companion object {
        const val VERSION = 1
        const val HEADER_SIZE = 11
        const val NONCE_SIZE = 12
        const val TAG_BITS = 128
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val MAGIC_0: Byte = 'F'.code.toByte()
        private const val MAGIC_1: Byte = 'M'.code.toByte()

        fun keyIdOf(blob: ByteArray): Int? {
            if (blob.size < HEADER_SIZE || blob[0] != MAGIC_0 || blob[1] != MAGIC_1) return null
            return ByteBuffer.wrap(blob, 3, 4).getInt()
        }
    }
}
