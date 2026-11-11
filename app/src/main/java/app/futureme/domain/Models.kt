package app.futureme.domain

import java.time.Instant

enum class AttachmentType { PHOTO, AUDIO, VIDEO, DOCUMENT }

enum class AttachmentHealth { OK, MISSING_FILE, UNREADABLE_NAME }

data class Attachment(
    val id: String,
    val capsuleId: String,
    val type: AttachmentType,
    val displayName: String,
    val mime: String,
    val size: Long,
    val createdAt: Instant,
    val health: AttachmentHealth = AttachmentHealth.OK,
)

/** Size/format validation for attachments; returns a user-facing message or null when acceptable. */
object AttachmentPolicy {
    const val MAX_PER_CAPSULE = 25
    private const val MB = 1024L * 1024L
    fun maxBytes(type: AttachmentType): Long = when (type) {
        AttachmentType.PHOTO -> 25 * MB
        AttachmentType.AUDIO -> 40 * MB
        AttachmentType.VIDEO -> 150 * MB
        AttachmentType.DOCUMENT -> 25 * MB
    }

    private val blockedDocMimes = setOf(
        "application/vnd.android.package-archive", "application/x-msdownload", "application/x-sh",
        "application/x-executable", "application/java-archive", "text/x-sh",
    )

    fun validate(type: AttachmentType, mime: String, size: Long, existingCount: Int): String? {
        val m = mime.lowercase()
        if (existingCount >= MAX_PER_CAPSULE) return "A capsule can hold up to $MAX_PER_CAPSULE attachments."
        if (size <= 0) return "That file is empty."
        if (size > maxBytes(type)) return "That file is larger than ${maxBytes(type) / MB} MB."
        return when (type) {
            AttachmentType.PHOTO -> if (m.startsWith("image/")) null else "Please choose an image."
            AttachmentType.VIDEO -> if (m.startsWith("video/")) null else "Please choose a video."
            AttachmentType.AUDIO -> if (m.startsWith("audio/")) null else "Please choose an audio file."
            AttachmentType.DOCUMENT -> if (m in blockedDocMimes) "That file type can't be attached." else null
        }
    }

    fun typeFor(mime: String): AttachmentType = when {
        mime.startsWith("image/") -> AttachmentType.PHOTO
        mime.startsWith("video/") -> AttachmentType.VIDEO
        mime.startsWith("audio/") -> AttachmentType.AUDIO
        else -> AttachmentType.DOCUMENT
    }
}

enum class Tone(val label: String) {
    ENCOURAGING("Encouraging"), FUNNY("Funny"), EMOTIONAL("Emotional"), REALISTIC("Realistic"), PHILOSOPHICAL("Philosophical")
}

data class Scenario(
    val story: String,
    val achievements: List<String>,
    val challenges: List<String>,
    val habits: List<String>,
    val advice: String,
)

data class FuturePrediction(
    val id: String,
    val capsuleId: String,
    val optimistic: Scenario?,
    val realistic: Scenario?,
    val unexpected: Scenario?,
    val provider: String,
    val promptVersion: String,
    val createdAt: Instant,
    val readable: Boolean = true,
)

data class AiLetter(
    val id: String,
    val capsuleId: String,
    val tone: Tone,
    val body: String,
    val provider: String,
    val promptVersion: String,
    val createdAt: Instant,
    val readable: Boolean = true,
)

/** Events on the life timeline, derived from stored timestamps (nothing extra is stored). */
enum class TimelineKind { CREATED, SEALED, DELIVERED, OPENED, REFLECTED }

data class TimelineEvent(val at: Instant, val kind: TimelineKind, val capsuleId: String, val title: String)
