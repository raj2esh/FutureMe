package app.futureme.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.futureme.core.crypto.CryptoException
import app.futureme.core.crypto.CryptoFailure
import app.futureme.core.crypto.KeyWrapper
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Wraps data keys with a non-exportable AES-256-GCM key in the Android Keystore (hardware-backed where the
 * device supports it). The key is NOT bound to biometrics or screen lock, so enrolling a new fingerprint can
 * never make letters unreadable; the optional app lock is a separate UI gate.
 *
 * [unwrap] never creates a key: if the Keystore key has vanished, that is reported, not papered over.
 */
class KeystoreKeyWrapper(private val alias: String = "futureme_master_v1") : KeyWrapper {
    private val ks: KeyStore get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun hasMasterKey(): Boolean = ks.containsAlias(alias)

    private fun getOrCreate(): SecretKey {
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return gen.generateKey()
    }

    override fun wrap(plain: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, getOrCreate())
        c.updateAAD(aad)
        return c.iv + c.doFinal(plain)
    }

    override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray {
        val key = ks.getKey(alias, null) as? SecretKey ?: throw CryptoException(CryptoFailure.KEYS_UNAVAILABLE, "Keystore master key missing")
        if (wrapped.size < 12 + 16) throw CryptoException(CryptoFailure.MALFORMED)
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wrapped, 0, 12))
            c.updateAAD(aad)
            c.doFinal(wrapped, 12, wrapped.size - 12)
        } catch (e: Exception) {
            throw CryptoException(CryptoFailure.AUTH_FAILED)
        }
    }
}
