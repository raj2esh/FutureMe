package app.futureme.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class CapsuleCount(@androidx.room.ColumnInfo(name = "capsule_id") val capsuleId: String, val n: Int)
data class DeliveryRow(val id: String, @androidx.room.ColumnInfo(name = "delivery_at_utc") val deliveryAtUtc: Long)

@Dao
interface ProfileDao {
    @Query("SELECT * FROM user_profile LIMIT 1") fun observe(): Flow<UserProfileEntity?>
    @Query("SELECT * FROM user_profile LIMIT 1") suspend fun get(): UserProfileEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(p: UserProfileEntity)
}

@Dao
interface CapsuleDao {
    @Insert suspend fun insert(c: CapsuleEntity)
    @Update suspend fun update(c: CapsuleEntity): Int
    @Query("SELECT * FROM time_capsule WHERE id = :id") suspend fun get(id: String): CapsuleEntity?
    @Query("SELECT * FROM time_capsule WHERE id = :id") fun observe(id: String): Flow<CapsuleEntity?>
    @Query("SELECT * FROM time_capsule ORDER BY created_at DESC") fun observeAll(): Flow<List<CapsuleEntity>>
    @Query("SELECT * FROM time_capsule") suspend fun all(): List<CapsuleEntity>
    @Query("SELECT COUNT(*) FROM time_capsule") suspend fun count(): Int
    @Query("DELETE FROM time_capsule WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM time_capsule") suspend fun deleteAll()

    @Query("SELECT * FROM time_capsule WHERE status = 'SEALED' ORDER BY delivery_at_utc ASC LIMIT 1")
    fun observeNextSealed(): Flow<CapsuleEntity?>

    @Query("SELECT id, delivery_at_utc FROM time_capsule WHERE status = 'SEALED'")
    suspend fun sealedDeliveries(): List<DeliveryRow>

    @Query("SELECT id FROM time_capsule WHERE status = 'SEALED' AND delivery_at_utc <= :now")
    suspend fun dueSealedIds(now: Long): List<String>

    @Query("UPDATE time_capsule SET status = 'READY_TO_OPEN', ready_at = :now WHERE id = :id AND status = 'SEALED'")
    suspend fun markReady(id: String, now: Long): Int

    @Query("SELECT id FROM time_capsule WHERE status = 'READY_TO_OPEN' AND notified_at IS NULL")
    suspend fun unnotifiedReadyIds(): List<String>

    /** Atomic claim: only one caller gets rows == 1 for a given capsule, so notifications are never duplicated. */
    @Query("UPDATE time_capsule SET notified_at = :now WHERE id = :id AND notified_at IS NULL AND status = 'READY_TO_OPEN'")
    suspend fun claimNotification(id: String, now: Long): Int

    @Query("UPDATE time_capsule SET notified_at = NULL WHERE id = :id")
    suspend fun releaseNotification(id: String)

    @Query("UPDATE time_capsule SET status = 'OPENED', opened_at = :now WHERE id = :id AND status = 'READY_TO_OPEN'")
    suspend fun markOpened(id: String, now: Long): Int

    @Query("UPDATE time_capsule SET title_enc = :title, content_enc = :content WHERE id = :id")
    suspend fun replaceEncrypted(id: String, title: ByteArray, content: ByteArray)
}

@Dao
interface AttachmentDao {
    @Insert suspend fun insert(a: AttachmentEntity)
    @Query("SELECT * FROM attachment WHERE capsule_id = :capsuleId ORDER BY created_at ASC") fun observe(capsuleId: String): Flow<List<AttachmentEntity>>
    @Query("SELECT * FROM attachment WHERE capsule_id = :capsuleId ORDER BY created_at ASC") suspend fun forCapsule(capsuleId: String): List<AttachmentEntity>
    @Query("SELECT * FROM attachment WHERE id = :id") suspend fun get(id: String): AttachmentEntity?
    @Query("SELECT * FROM attachment") suspend fun all(): List<AttachmentEntity>
    @Query("SELECT capsule_id, COUNT(*) AS n FROM attachment GROUP BY capsule_id") fun observeCounts(): Flow<List<CapsuleCount>>
    @Query("DELETE FROM attachment WHERE id = :id") suspend fun delete(id: String)
    @Query("UPDATE attachment SET original_filename_enc = :enc WHERE id = :id") suspend fun replaceName(id: String, enc: ByteArray)
}

@Dao
interface ReflectionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(r: ReflectionEntity)
    @Query("SELECT * FROM reflection ORDER BY created_at DESC") fun observeAll(): Flow<List<ReflectionEntity>>
    @Query("SELECT * FROM reflection ORDER BY created_at DESC") suspend fun all(): List<ReflectionEntity>
    @Query("SELECT * FROM reflection WHERE capsule_id = :capsuleId ORDER BY created_at DESC") fun observeFor(capsuleId: String): Flow<List<ReflectionEntity>>
    @Query("DELETE FROM reflection WHERE id = :id") suspend fun delete(id: String)
    @Query("UPDATE reflection SET answers_enc = :enc WHERE id = :id") suspend fun replaceEncrypted(id: String, enc: ByteArray)
}

@Dao
interface ThoughtDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(t: DailyThoughtEntity)
    @Query("SELECT * FROM daily_thought ORDER BY day_epoch ASC") fun observeAll(): Flow<List<DailyThoughtEntity>>
    @Query("SELECT * FROM daily_thought ORDER BY day_epoch ASC") suspend fun all(): List<DailyThoughtEntity>
    @Query("SELECT * FROM daily_thought WHERE day_epoch = :day") suspend fun forDay(day: Long): DailyThoughtEntity?
    @Query("DELETE FROM daily_thought WHERE id = :id") suspend fun delete(id: String)
    @Query("UPDATE daily_thought SET content_enc = :enc WHERE id = :id") suspend fun replaceEncrypted(id: String, enc: ByteArray)
}

@Dao
interface AiDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertLetter(l: AiLetterEntity)
    @Query("SELECT * FROM ai_letter ORDER BY created_at DESC") fun observeLetters(): Flow<List<AiLetterEntity>>
    @Query("SELECT * FROM ai_letter") suspend fun allLetters(): List<AiLetterEntity>
    @Query("DELETE FROM ai_letter WHERE id = :id") suspend fun deleteLetter(id: String)
    @Query("UPDATE ai_letter SET body_enc = :enc WHERE id = :id") suspend fun replaceLetter(id: String, enc: ByteArray)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertPrediction(p: PredictionEntity)
    @Query("SELECT * FROM future_prediction ORDER BY created_at DESC") fun observePredictions(): Flow<List<PredictionEntity>>
    @Query("SELECT * FROM future_prediction") suspend fun allPredictions(): List<PredictionEntity>
    @Query("DELETE FROM future_prediction WHERE id = :id") suspend fun deletePrediction(id: String)
    @Query("UPDATE future_prediction SET optimistic_enc = :o, realistic_enc = :r, unexpected_enc = :u WHERE id = :id")
    suspend fun replacePrediction(id: String, o: ByteArray, r: ByteArray, u: ByteArray)
}

@androidx.room.Database(
    entities = [
        UserProfileEntity::class, CapsuleEntity::class, AttachmentEntity::class, PredictionEntity::class,
        AiLetterEntity::class, ReflectionEntity::class, DailyThoughtEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class FutureMeDatabase : androidx.room.RoomDatabase() {
    abstract fun profile(): ProfileDao
    abstract fun capsules(): CapsuleDao
    abstract fun attachments(): AttachmentDao
    abstract fun reflections(): ReflectionDao
    abstract fun thoughts(): ThoughtDao
    abstract fun ai(): AiDao

    companion object {
        const val NAME = "futureme.db"

        /** Add Migration objects here when the schema changes. Destructive migration is deliberately NOT enabled. */
        val MIGRATIONS: Array<androidx.room.migration.Migration> = emptyArray()

        fun build(context: android.content.Context): FutureMeDatabase =
            androidx.room.Room.databaseBuilder(context, FutureMeDatabase::class.java, NAME)
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
