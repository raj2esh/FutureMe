package app.futureme.data.maintenance

import app.futureme.core.crypto.CryptoException
import app.futureme.core.crypto.CryptoFailure
import app.futureme.core.crypto.DataKey
import app.futureme.core.crypto.KeyRing
import app.futureme.core.crypto.KeyRingStatus
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

enum class SecretMode(val code: Int) { PASSPHRASE(0), RECOVERY_KEY(1) }

/** One fixed key derived from the user's secret; lets [app.futureme.core.crypto.StreamCrypto] encrypt backups. */
class SingleKeyRing(private val key: DataKey) : KeyRing {
    override fun status() = KeyRingStatus.READY
    override fun current() = key
    override fun find(id: Int) = if (id == key.id) key else null
    override fun ids() = setOf(key.id)
    override fun rotate(): DataKey = throw UnsupportedOperationException()
    override fun discard(id: Int) = throw UnsupportedOperationException()
}

object RecoveryKey {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no 0/O/1/I
    fun generate(random: SecureRandom = SecureRandom()): String =
        (0 until 25).map { ALPHABET[random.nextInt(ALPHABET.length)] }.chunked(5).joinToString("-") { it.joinToString("") }

    fun normalize(s: String): String = s.uppercase().filter { it in ALPHABET }
    fun isValid(s: String) = normalize(s).length == 25
}

/**
 * Backup header: "FMBK" | version(1) | mode(1) | iterations(4) | salt(16) = 26 bytes, followed by a
 * StreamCrypto stream under a PBKDF2-HMAC-SHA256 derived key. A wrong secret is reported as WRONG_KEY
 * (key fingerprint mismatch); a damaged file as AUTH_FAILED / MALFORMED.
 */
object BackupCrypto {
    const val HEADER = 26
    const val DEFAULT_ITERATIONS = 600_000
    const val MIN_PASSPHRASE = 10
    private val MAGIC = byteArrayOf('F'.code.toByte(), 'M'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())

    fun normalize(secret: String, mode: SecretMode) = if (mode == SecretMode.RECOVERY_KEY) RecoveryKey.normalize(secret) else secret

    fun derive(secret: CharArray, salt: ByteArray, iterations: Int): DataKey {
        val spec = PBEKeySpec(secret, salt, iterations, 256)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return DataKey(1, bytes)
        } finally { spec.clearPassword() }
    }

    fun writeHeader(out: OutputStream, mode: SecretMode, iterations: Int, salt: ByteArray) {
        out.write(ByteBuffer.allocate(HEADER).put(MAGIC).put(1).put(mode.code.toByte()).putInt(iterations).put(salt).array())
    }

    class Header(val mode: SecretMode, val iterations: Int, val salt: ByteArray)

    fun readHeader(input: InputStream): Header {
        val b = ByteArray(HEADER)
        var off = 0
        while (off < HEADER) { val n = input.read(b, off, HEADER - off); if (n < 0) break; off += n }
        if (off != HEADER || !b.copyOf(4).contentEquals(MAGIC)) throw CryptoException(CryptoFailure.MALFORMED, "not a Future Me backup")
        val buf = ByteBuffer.wrap(b, 4, HEADER - 4)
        if (buf.get().toInt() != 1) throw CryptoException(CryptoFailure.UNSUPPORTED_VERSION)
        val modeCode = buf.get().toInt() // read once: reading inside the lookup lambda consumed a byte per candidate
        val mode = SecretMode.values().firstOrNull { it.code == modeCode } ?: throw CryptoException(CryptoFailure.MALFORMED)
        val iters = buf.getInt()
        if (iters < 100_000 || iters > 10_000_000) throw CryptoException(CryptoFailure.MALFORMED)
        return Header(mode, iters, ByteArray(16).also { buf.get(it) })
    }
}
