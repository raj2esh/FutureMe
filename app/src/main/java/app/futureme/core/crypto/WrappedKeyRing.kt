package app.futureme.core.crypto

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64

/** Protects raw key material at rest. The Android implementation uses a non-exportable Keystore key. */
interface KeyWrapper {
    fun wrap(plain: ByteArray, aad: ByteArray): ByteArray

    /** Must throw [CryptoException] if the wrapping key is gone or the blob fails authentication. */
    fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray
}

/**
 * Key ring persisted as a small JSON file of wrapped data keys.
 *
 * Safety rules:
 *  - An existing but unreadable key file is NEVER overwritten: the ring reports LOST instead of silently
 *    creating new keys that would orphan existing letters.
 *  - Key ids are never reused (nextId only grows), so an old envelope can never match a new, different key.
 *  - Writes are atomic (temp file + atomic move).
 */
class WrappedKeyRing(
    private val file: File,
    private val wrapper: KeyWrapper,
    private val random: SecureRandom = SecureRandom(),
) : KeyRing {
    private val keys = LinkedHashMap<Int, DataKey>()
    private var currentId = -1
    private var nextId = 1
    private var lost = false
    private var knownIds: Set<Int> = emptySet()
    private val unreadable = LinkedHashMap<Int, String>() // wrapped blobs we cannot open: preserved verbatim

    init { load() }

    @Synchronized override fun status(): KeyRingStatus =
        if (lost || !keys.containsKey(currentId)) KeyRingStatus.LOST else KeyRingStatus.READY

    @Synchronized override fun current(): DataKey {
        if (status() != KeyRingStatus.READY) throw CryptoException(CryptoFailure.KEYS_UNAVAILABLE)
        return keys.getValue(currentId)
    }

    @Synchronized override fun find(id: Int): DataKey? = keys[id]
    @Synchronized override fun ids(): Set<Int> = keys.keys.toSet()

    @Synchronized override fun rotate(): DataKey {
        if (status() != KeyRingStatus.READY) throw CryptoException(CryptoFailure.KEYS_UNAVAILABLE)
        val key = newKey()
        persist()
        return key
    }

    @Synchronized override fun discard(id: Int) {
        require(id != currentId) { "cannot discard the current key" }
        if (keys.remove(id) != null) persist()
    }

    /**
     * Explicit, user-confirmed recovery when the old keys cannot be unwrapped. The old file is moved aside
     * (not deleted) and new key ids start above any id seen before, so old data is reported WRONG/MISSING key
     * rather than being mis-decrypted. Old data is NOT recovered by this; restore a backup for that.
     */
    @Synchronized fun resetLostKeys(): File? {
        check(status() == KeyRingStatus.LOST) { "key ring is not lost" }
        var aside: File? = null
        if (file.exists()) {
            aside = File(file.parentFile, file.name + ".lost-" + System.currentTimeMillis())
            Files.move(file.toPath(), aside.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        val floor = maxOf(nextId, (knownIds.maxOrNull() ?: 0) + 1)
        keys.clear(); unreadable.clear(); lost = false; currentId = -1; nextId = floor
        newKey(); persist()
        return aside
    }

    private fun newKey(): DataKey {
        val material = ByteArray(32).also { random.nextBytes(it) }
        val key = DataKey(nextId++, material)
        keys[key.id] = key
        currentId = key.id
        return key
    }

    private fun aad(id: Int) = "fm-key:$id".toByteArray()

    private fun load() {
        if (!file.exists()) {
            newKey(); persist(); return
        }
        try {
            val root = JSONObject(file.readText())
            nextId = root.getInt("nextId")
            currentId = root.getInt("current")
            val arr = root.getJSONArray("keys")
            val ids = mutableSetOf<Int>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.getInt("id")
                ids += id
                try {
                    val material = wrapper.unwrap(Base64.getDecoder().decode(o.getString("w")), aad(id))
                    keys[id] = DataKey(id, material)
                } catch (e: Exception) {
                    // key stays unavailable (envelopes naming it report MISSING_KEY) but its blob is preserved
                    unreadable[id] = o.getString("w")
                }
            }
            knownIds = ids
        } catch (e: Exception) {
            lost = true
        }
    }

    private fun persist() {
        val arr = JSONArray()
        for ((id, key) in keys) {
            arr.put(JSONObject().put("id", id).put("w", Base64.getEncoder().encodeToString(wrapper.wrap(key.material(), aad(id)))))
        }
        for ((id, w) in unreadable) arr.put(JSONObject().put("id", id).put("w", w))
        val root = JSONObject().put("v", 1).put("nextId", nextId).put("current", currentId).put("keys", arr)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(root.toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        knownIds = keys.keys + unreadable.keys
    }
}
