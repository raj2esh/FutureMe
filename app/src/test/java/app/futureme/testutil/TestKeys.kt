package app.futureme.testutil

import app.futureme.core.crypto.CryptoException
import app.futureme.core.crypto.CryptoFailure
import app.futureme.core.crypto.DataKey
import app.futureme.core.crypto.KeyRing
import app.futureme.core.crypto.KeyRingStatus
import app.futureme.core.crypto.KeyWrapper
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class InMemoryKeyRing(seed: Int = 1) : KeyRing {
    private val random = SecureRandom()
    private val keys = LinkedHashMap<Int, DataKey>()
    private var currentId = 0
    private var next = seed
    var lost = false

    init { rotate() }

    override fun status() = if (lost) KeyRingStatus.LOST else KeyRingStatus.READY
    override fun current(): DataKey = if (lost) throw CryptoException(CryptoFailure.KEYS_UNAVAILABLE) else keys.getValue(currentId)
    override fun find(id: Int) = keys[id]
    override fun ids() = keys.keys.toSet()
    override fun rotate(): DataKey {
        val k = DataKey(next++, ByteArray(32).also { random.nextBytes(it) })
        keys[k.id] = k; currentId = k.id
        return k
    }
    override fun discard(id: Int) { require(id != currentId); keys.remove(id) }
    fun forget(id: Int) { keys.remove(id) }
    fun put(key: DataKey) { keys[key.id] = key }
}

/** Software stand-in for the Keystore master key (JVM tests only). */
class SoftwareKeyWrapper(val master: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }) : KeyWrapper {
    var available = true
    override fun wrap(plain: ByteArray, aad: ByteArray): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(master, "AES"), GCMParameterSpec(128, iv)); c.updateAAD(aad)
        return iv + c.doFinal(plain)
    }
    override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray {
        if (!available) throw CryptoException(CryptoFailure.KEYS_UNAVAILABLE)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(master, "AES"), GCMParameterSpec(128, wrapped.copyOf(12))); c.updateAAD(aad)
            return c.doFinal(wrapped, 12, wrapped.size - 12)
        } catch (e: Exception) { throw CryptoException(CryptoFailure.AUTH_FAILED) }
    }
}
