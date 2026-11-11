package app.futureme.core.crypto

import java.security.MessageDigest
import javax.crypto.spec.SecretKeySpec

/** A 256-bit data-encryption key with a stable id and a short check value (fingerprint) for wrong-key detection. */
class DataKey(val id: Int, material: ByteArray) {
    private val bytes: ByteArray = material.copyOf()

    init {
        require(bytes.size == 32) { "AES-256 key required" }
    }

    val fingerprint: ByteArray = fingerprintOf(bytes)

    fun secret(): SecretKeySpec = SecretKeySpec(bytes, "AES")
    fun material(): ByteArray = bytes.copyOf()

    companion object {
        fun fingerprintOf(material: ByteArray): ByteArray {
            val md = MessageDigest.getInstance("SHA-256")
            md.update("fm-kcv".toByteArray())
            md.update(material)
            return md.digest().copyOf(4)
        }
    }
}

/** Why a decryption failed. Safe to show to users; never contains plaintext or key material. */
enum class CryptoFailure {
    /** Not a Future Me envelope, or truncated. */
    MALFORMED,
    UNSUPPORTED_VERSION,
    /** The key id named in the envelope is not in the key ring. */
    MISSING_KEY,
    /** A key with that id exists but its fingerprint differs (different key material). */
    WRONG_KEY,
    /** Authentication tag mismatch: the data was modified or damaged. */
    AUTH_FAILED,
    /** Key storage itself is unusable (e.g. the Keystore master key is gone). */
    KEYS_UNAVAILABLE,
}

class CryptoException(val failure: CryptoFailure, message: String? = null) : Exception(message ?: failure.name)

sealed interface DecryptResult {
    class Ok(val plaintext: ByteArray) : DecryptResult
    class Failure(val reason: CryptoFailure) : DecryptResult
}

enum class KeyRingStatus { READY, LOST }

interface KeyRing {
    fun status(): KeyRingStatus

    /** Key used for all new encryption. Throws [CryptoException] (KEYS_UNAVAILABLE) if the ring is LOST. */
    fun current(): DataKey

    fun find(id: Int): DataKey?
    fun ids(): Set<Int>

    /** Creates and activates a new key. Older keys stay so existing data remains readable until re-encrypted. */
    fun rotate(): DataKey

    /** Removes a retired key. Only call after every envelope using it has been re-encrypted and verified. */
    fun discard(id: Int)
}
