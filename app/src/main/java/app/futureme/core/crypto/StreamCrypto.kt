package app.futureme.core.crypto

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/**
 * Versioned chunked AES-256-GCM stream encryption for attachments and backups.
 *
 * Header v1 (24 bytes): "FMS" | version(1) | keyId(4) | fingerprint(4) | noncePrefix(8) | chunkSize(4)
 * Then chunks of (chunkSize plaintext -> +16 byte tag). Chunk nonce = noncePrefix || chunkIndex(4).
 * AAD per chunk = header + context + lastFlag(1), so reordering, truncation and cross-file swaps fail.
 *
 * Decryption hands out verified chunks as it goes; on any [CryptoException] the caller must discard what it
 * already received (the stores always write to a temp file and rename only after success).
 */
class StreamCrypto(
    private val ring: KeyRing,
    private val random: SecureRandom = SecureRandom(),
    private val chunkSize: Int = DEFAULT_CHUNK,
) {
    fun encrypt(input: InputStream, output: OutputStream, context: String) {
        encryptingStream(output, context).use { out -> input.copyTo(out) }
    }

    fun decrypt(input: InputStream, output: OutputStream, context: String) {
        decryptingStream(input, context).use { it.copyTo(output) }
        output.flush()
    }

    /** Plaintext written here is encrypted into [output]. Closing finalises the stream (and closes [output]). */
    fun encryptingStream(output: OutputStream, context: String): OutputStream = Encrypting(output, context)

    /** Reads verified plaintext from an encrypted [input]. Throws [CryptoException] while reading on failure. */
    fun decryptingStream(input: InputStream, context: String): InputStream = Decrypting(input, context)

    private inner class Encrypting(private val out: OutputStream, context: String) : OutputStream() {
        private val key = ring.current()
        private val prefix = ByteArray(8).also { random.nextBytes(it) }
        private val header = ByteBuffer.allocate(HEADER_SIZE)
            .put('F'.code.toByte()).put('M'.code.toByte()).put('S'.code.toByte()).put(VERSION.toByte())
            .putInt(key.id).put(key.fingerprint).put(prefix).putInt(chunkSize).array()
        private val ctx = context.toByteArray(Charsets.UTF_8)
        private val buf = ByteArray(chunkSize)
        private var len = 0
        private var index = 0
        private var closed = false

        init { out.write(header) }

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, n: Int) {
            check(!closed)
            var o = off; var left = n
            while (left > 0) {
                // A full buffer is only emitted once more data proves it is not the last chunk.
                if (len == chunkSize) { emit(last = false); len = 0 }
                val take = minOf(left, chunkSize - len)
                System.arraycopy(b, o, buf, len, take)
                len += take; o += take; left -= take
            }
        }

        private fun emit(last: Boolean) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key.secret(), GCMParameterSpec(128, nonce(prefix, index++)))
            cipher.updateAAD(header); cipher.updateAAD(ctx); cipher.updateAAD(byteArrayOf(if (last) 1 else 0))
            out.write(cipher.doFinal(buf, 0, len))
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            emit(last = true)
            out.flush()
            out.close()
        }
    }

    private inner class Decrypting(private val src: InputStream, context: String) : InputStream() {
        private val ctx = context.toByteArray(Charsets.UTF_8)
        private val header = ByteArray(HEADER_SIZE)
        private val prefix = ByteArray(8)
        private val key: DataKey
        private val encSize: Int
        private var cur: ByteArray
        private var plain = ByteArray(0)
        private var pos = 0
        private var index = 0
        private var finished = false

        init {
            if (readFully(src, header) != HEADER_SIZE) throw CryptoException(CryptoFailure.MALFORMED)
            val b = ByteBuffer.wrap(header)
            if (b.get() != 'F'.code.toByte() || b.get() != 'M'.code.toByte() || b.get() != 'S'.code.toByte()) throw CryptoException(CryptoFailure.MALFORMED)
            if (b.get().toInt() != VERSION) throw CryptoException(CryptoFailure.UNSUPPORTED_VERSION)
            val keyId = b.getInt()
            val fp = ByteArray(4).also { b.get(it) }
            b.get(prefix)
            val cs = b.getInt()
            if (cs < 1 || cs > MAX_CHUNK) throw CryptoException(CryptoFailure.MALFORMED)
            key = ring.find(keyId) ?: throw CryptoException(CryptoFailure.MISSING_KEY)
            if (!fp.contentEquals(key.fingerprint)) throw CryptoException(CryptoFailure.WRONG_KEY)
            encSize = cs + TAG_BYTES
            cur = readChunk(src, encSize)
            if (cur.size < TAG_BYTES) throw CryptoException(CryptoFailure.MALFORMED)
        }

        private fun fill(): Boolean {
            if (finished) return false
            val next = if (cur.size == encSize) readChunk(src, encSize) else ByteArray(0)
            val last = next.isEmpty()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key.secret(), GCMParameterSpec(128, nonce(prefix, index)))
            cipher.updateAAD(header); cipher.updateAAD(ctx); cipher.updateAAD(byteArrayOf(if (last) 1 else 0))
            plain = try {
                cipher.doFinal(cur)
            } catch (e: AEADBadTagException) {
                throw CryptoException(CryptoFailure.AUTH_FAILED)
            } catch (e: javax.crypto.BadPaddingException) {
                throw CryptoException(CryptoFailure.AUTH_FAILED)
            }
            pos = 0
            if (last) finished = true else {
                if (next.size < TAG_BYTES) throw CryptoException(CryptoFailure.MALFORMED)
                cur = next; index++
            }
            return true
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, n: Int): Int {
            if (n == 0) return 0
            while (pos >= plain.size) { if (!fill()) return -1 }
            val take = minOf(n, plain.size - pos)
            System.arraycopy(plain, pos, b, off, take)
            pos += take
            return take
        }

        override fun close() = src.close()
    }

    private fun nonce(prefix: ByteArray, index: Int): ByteArray = ByteBuffer.allocate(12).put(prefix).putInt(index).array()

    companion object {
        const val VERSION = 1
        const val HEADER_SIZE = 24
        const val TAG_BYTES = 16
        const val DEFAULT_CHUNK = 64 * 1024
        const val MAX_CHUNK = 16 * 1024 * 1024

        private fun readChunk(input: InputStream, size: Int): ByteArray {
            val buf = ByteArray(size)
            val n = readFully(input, buf)
            return if (n == size) buf else buf.copyOf(n)
        }

        private fun readFully(input: InputStream, buf: ByteArray): Int {
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) break
                off += n
            }
            return off
        }

        fun keyIdOf(header: ByteArray): Int? {
            if (header.size < HEADER_SIZE || header[0] != 'F'.code.toByte() || header[1] != 'M'.code.toByte() || header[2] != 'S'.code.toByte()) return null
            return ByteBuffer.wrap(header, 4, 4).getInt()
        }
    }
}
