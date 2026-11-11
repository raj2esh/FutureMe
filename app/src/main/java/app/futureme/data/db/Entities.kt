package app.futureme.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Plaintext columns (documented in docs/SECURITY.md): ids, status, kind, timestamps, delivery instant and
 * timezone, attachment type/mime/size, AI provider/prompt version, daily-thought day. Everything a user
 * wrote (titles, letters, mood, goals, file names, reflections, thoughts, AI text) lives in *_enc columns.
 */
@Entity(tableName = "user_profile")
data class UserProfileEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(
    tableName = "time_capsule",
    indices = [Index(value = ["status", "delivery_at_utc"]), Index(value = ["created_at"])],
)
data class CapsuleEntity(
    @PrimaryKey val id: String,
    val kind: String,
    @ColumnInfo(name = "title_enc") val titleEnc: ByteArray,
    @ColumnInfo(name = "content_enc") val contentEnc: ByteArray,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    val status: String,
    @ColumnInfo(name = "sealed_at") val sealedAt: Long? = null,
    @ColumnInfo(name = "delivery_at_utc") val deliveryAtUtc: Long? = null,
    @ColumnInfo(name = "original_timezone") val originalTimezone: String? = null,
    @ColumnInfo(name = "original_local_datetime") val originalLocalDatetime: String? = null,
    @ColumnInfo(name = "ready_at") val readyAt: Long? = null,
    @ColumnInfo(name = "notified_at") val notifiedAt: Long? = null,
    @ColumnInfo(name = "opened_at") val openedAt: Long? = null,
    @ColumnInfo(name = "allow_editing") val allowEditing: Boolean = false,
)

@Entity(
    tableName = "attachment",
    foreignKeys = [ForeignKey(CapsuleEntity::class, ["id"], ["capsule_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("capsule_id")],
)
data class AttachmentEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "capsule_id") val capsuleId: String,
    val type: String,
    /** Random file name inside the private vault directory (never the user's file name). */
    @ColumnInfo(name = "encrypted_file_path") val encryptedFilePath: String,
    @ColumnInfo(name = "original_filename_enc") val originalFilenameEnc: ByteArray,
    val mime: String,
    @ColumnInfo(name = "file_size") val fileSize: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(
    tableName = "future_prediction",
    foreignKeys = [ForeignKey(CapsuleEntity::class, ["id"], ["capsule_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("capsule_id")],
)
data class PredictionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "capsule_id") val capsuleId: String,
    @ColumnInfo(name = "optimistic_enc") val optimisticEnc: ByteArray,
    @ColumnInfo(name = "realistic_enc") val realisticEnc: ByteArray,
    @ColumnInfo(name = "unexpected_enc") val unexpectedEnc: ByteArray,
    val provider: String,
    @ColumnInfo(name = "prompt_version") val promptVersion: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(
    tableName = "ai_letter",
    foreignKeys = [ForeignKey(CapsuleEntity::class, ["id"], ["capsule_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("capsule_id")],
)
data class AiLetterEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "capsule_id") val capsuleId: String,
    val tone: String,
    @ColumnInfo(name = "body_enc") val bodyEnc: ByteArray,
    val provider: String,
    @ColumnInfo(name = "prompt_version") val promptVersion: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(
    tableName = "reflection",
    foreignKeys = [ForeignKey(CapsuleEntity::class, ["id"], ["capsule_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("capsule_id")],
)
data class ReflectionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "capsule_id") val capsuleId: String,
    @ColumnInfo(name = "answers_enc") val answersEnc: ByteArray,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(tableName = "daily_thought", indices = [Index(value = ["day_epoch"], unique = true)])
data class DailyThoughtEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "content_enc") val contentEnc: ByteArray,
    @ColumnInfo(name = "day_epoch") val dayEpoch: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)
