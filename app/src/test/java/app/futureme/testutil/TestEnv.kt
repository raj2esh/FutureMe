package app.futureme.testutil

import kotlinx.coroutines.flow.first

import android.content.Context
import androidx.room.Room
import app.futureme.core.crypto.FieldCipher
import app.futureme.core.crypto.StreamCrypto
import app.futureme.data.db.FutureMeDatabase
import app.futureme.data.files.Vault
import app.futureme.data.maintenance.BackupService
import app.futureme.data.maintenance.DataDeletionService
import app.futureme.data.maintenance.RekeyService
import app.futureme.data.repo.*
import app.futureme.domain.DeliveryScheduler
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class MutableClock(var now: Instant = Instant.parse("2026-11-07T04:00:00Z")) : Clock() {
    override fun getZone() = ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId?) = this
    override fun instant(): Instant = now
    fun advance(d: Duration) { now = now.plus(d) }
}

class RecordingScheduler : DeliveryScheduler {
    val scheduled = mutableMapOf<String, Instant>()
    var cancelledAll = false
    override fun schedule(capsuleId: String, deliveryAtUtc: Instant, now: Instant) { scheduled[capsuleId] = deliveryAtUtc }
    override fun cancel(capsuleId: String) { scheduled.remove(capsuleId) }
    override fun ensurePeriodicReconcile() {}
    override fun cancelAll() { cancelledAll = true; scheduled.clear() }
}

/** A complete in-memory app stack (Robolectric Room + software keys + temp vault). */
class TestEnv(context: Context, val ring: InMemoryKeyRing = InMemoryKeyRing(), val clock: MutableClock = MutableClock(), chunk: Int = 1024) {
    val db: FutureMeDatabase = Room.inMemoryDatabaseBuilder(context, FutureMeDatabase::class.java).allowMainThreadQueries().build()
    val root: File = Files.createTempDirectory("fm-test").toFile()
    val vault = Vault(File(root, "vault"))
    val cipher = FieldCipher(ring)
    val streams = StreamCrypto(ring, chunkSize = chunk)
    var ids = 0
    val capsules = CapsuleRepository(db, cipher, vault, clock) { "capsule-id-${++ids}-xxxxxxxx" }
    val attachments = AttachmentStore(db, cipher, streams, vault, clock, File(root, "view")) { "att-${++ids}-aaaaaaaaaaaa" }
    val reflections = ReflectionRepository(db, cipher, clock)
    val thoughts = ThoughtRepository(db, cipher, clock) { ZoneOffset.UTC }
    val ai = AiRepository(db, cipher, clock)
    val scheduler = RecordingScheduler()
    val backup = BackupService(db, cipher, attachments, vault, clock, iterations = 100_000)
    val rekey = RekeyService(db, ring, cipher, attachments, vault)
    val deletion = DataDeletionService(db, ring, vault, attachments, scheduler)
    fun close() { db.close(); root.deleteRecursively() }
}

suspend fun <T> firstOf(f: kotlinx.coroutines.flow.Flow<T>): T = f.first()
