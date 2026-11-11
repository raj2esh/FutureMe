package app.futureme.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.futureme.core.crypto.CryptoException
import app.futureme.core.crypto.CryptoFailure
import app.futureme.core.crypto.StreamCrypto
import app.futureme.core.time.DeliveryPlanner
import app.futureme.data.maintenance.*
import app.futureme.data.repo.*
import app.futureme.domain.*
import app.futureme.testutil.InMemoryKeyRing
import app.futureme.testutil.TestEnv
import app.futureme.testutil.firstOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Random

@RunWith(RobolectricTestRunner::class)
class AttachmentAndMaintenanceTest {
    private lateinit var env: TestEnv
    @Before fun setUp() { env = TestEnv(ApplicationProvider.getApplicationContext()) }
    @After fun tearDown() = env.close()

    private val photo = ByteArray(5000).also { Random(7).nextBytes(it) }

    private suspend fun draftWith(text: String = "letter body"): String {
        val id = env.capsules.createDraft(title = "T")
        env.capsules.saveEdit(id, DraftEdit("T", LetterContent(text)))
        return id
    }

    private suspend fun attach(id: String, bytes: ByteArray = photo, name: String = "me.jpg", type: AttachmentType = AttachmentType.PHOTO, mime: String = "image/jpeg") =
        env.attachments.add(id, type, name, mime, bytes.size.toLong()) { ByteArrayInputStream(bytes) }

    // ---------- attachments ----------
    @Test fun attachmentEncryptedAtRestAndRoundTrips() = runBlocking {
        val id = draftWith()
        val a = (attach(id) as AttachOutcome.Added).attachment
        val file = env.vault.dir.listFiles()!!.single { it.name.endsWith(".fme") }
        assertFalse(file.readBytes().toList().windowed(16).any { w -> photo.toList().windowed(16).first() == w })
        assertFalse(file.name.contains("me.jpg")) // random file name, no user data
        val out = ByteArrayOutputStream(); env.attachments.readTo(a, out)
        assertArrayEquals(photo, out.toByteArray())
        assertEquals("me.jpg", env.attachments.list(id).single().displayName)
        assertEquals(AttachmentHealth.OK, env.attachments.list(id).single().health)
    }

    @Test fun corruptedAttachmentFailsSafelyAndLetterSurvives() = runBlocking {
        val id = draftWith("precious letter")
        val a = (attach(id) as AttachOutcome.Added).attachment
        val f = env.vault.dir.listFiles()!!.single { it.name.endsWith(".fme") }
        val bytes = f.readBytes(); bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte(); f.writeBytes(bytes)
        try { env.attachments.readTo(a, ByteArrayOutputStream()); fail() } catch (e: CryptoException) { assertEquals(CryptoFailure.AUTH_FAILED, e.failure) }
        assertEquals("precious letter", env.capsules.get(id)!!.content!!.body)
        assertEquals(1, env.attachments.list(id).size)
    }

    @Test fun missingFileIsFlaggedNotFatal() = runBlocking {
        val id = draftWith()
        attach(id)
        env.vault.deleteAll()
        assertEquals(AttachmentHealth.MISSING_FILE, env.attachments.list(id).single().health)
        assertEquals("letter body", env.capsules.get(id)!!.content!!.body)
    }

    @Test fun failedAttachmentLeavesNoTraceAndLetterIntact() = runBlocking {
        val id = draftWith()
        val r = env.attachments.add(id, AttachmentType.PHOTO, "x.jpg", "image/jpeg", 100) {
            object : InputStream() { var n = 0; override fun read(): Int = if (n++ < 10) 1 else throw IOException("disk error") }
        }
        assertTrue(r is AttachOutcome.Failed)
        assertEquals(0, env.vault.dir.listFiles()!!.size)
        assertTrue(env.attachments.list(id).isEmpty())
        assertEquals("letter body", env.capsules.get(id)!!.content!!.body)
    }

    @Test fun policyRejectsBadTypesAndSizes() = runBlocking {
        val id = draftWith()
        assertTrue(env.attachments.add(id, AttachmentType.PHOTO, "x", "application/pdf", 10) { ByteArrayInputStream(ByteArray(10)) } is AttachOutcome.Rejected)
        assertTrue(env.attachments.add(id, AttachmentType.DOCUMENT, "x.apk", "application/vnd.android.package-archive", 10) { ByteArrayInputStream(ByteArray(10)) } is AttachOutcome.Rejected)
        assertTrue(env.attachments.add(id, AttachmentType.PHOTO, "big", "image/png", 26L * 1024 * 1024) { ByteArrayInputStream(ByteArray(10)) } is AttachOutcome.Rejected)
        assertTrue(env.attachments.add(id, AttachmentType.PHOTO, "empty", "image/png", 0) { ByteArrayInputStream(ByteArray(0)) } is AttachOutcome.Rejected)
        assertEquals(0, env.vault.dir.listFiles()!!.size)
    }

    @Test fun sealedCapsuleRejectsNewAttachments() = runBlocking {
        val id = draftWith()
        val plan = DeliveryPlanner.resolve(LocalDate.of(2026, 12, 30), LocalTime.of(9, 0), ZoneId.of("UTC"))
        env.capsules.seal(id, plan, false)
        assertTrue(attach(id) is AttachOutcome.Rejected)
    }

    @Test fun decryptToCacheAndClear() = runBlocking {
        val id = draftWith(); val a = (attach(id) as AttachOutcome.Added).attachment
        val f = env.attachments.decryptToCache(a)
        assertArrayEquals(photo, f.readBytes()); assertTrue(f.name.endsWith(".jpg"))
        env.attachments.clearViewCache(); assertFalse(f.exists())
    }

    @Test fun removeDeletesFile() = runBlocking {
        val id = draftWith(); val a = (attach(id) as AttachOutcome.Added).attachment
        env.attachments.remove(a)
        assertEquals(0, env.vault.dir.listFiles()!!.size); assertTrue(env.attachments.list(id).isEmpty())
    }

    @Test fun vaultSweepRemovesOrphansAndPartials() {
        java.io.File(env.vault.dir, "orphan-aaaaaaaa.fme").writeText("x"); java.io.File(env.vault.dir, "x.fme.part").writeText("x")
        assertEquals(2, env.vault.sweep(emptySet()))
    }

    @Test fun vaultRejectsPathTraversal() {
        try { env.vault.file("../evil.fme"); fail() } catch (e: IllegalArgumentException) {}
    }

    // ---------- key rotation ----------
    @Test fun rotationReencryptsEverythingAndDiscardsOldKey() = runBlocking {
        val id = draftWith("rotate me"); attach(id); env.reflections.save(id, ReflectionAnswers(whatChanged = "c")); env.thoughts.saveToday("thought")
        val oldId = env.ring.current().id
        val rep = env.rekey.rotateAndMigrate()
        assertTrue(rep.newKeyId > oldId); assertEquals(0, rep.fieldsUnreadable); assertEquals(0, rep.filesFailed)
        assertEquals(1, rep.filesMigrated); assertTrue(rep.fieldsMigrated >= 5)
        assertEquals(setOf(oldId), rep.discardedKeys); assertEquals(setOf(rep.newKeyId), env.ring.ids())
        assertEquals("rotate me", env.capsules.get(id)!!.content!!.body)
        val out = ByteArrayOutputStream(); env.attachments.readTo(env.attachments.list(id).single(), out); assertArrayEquals(photo, out.toByteArray())
        assertEquals("c", firstOf(env.reflections.observeAll()).single().answers.whatChanged)
        assertEquals("thought", firstOf(env.thoughts.observeAll()).single().text)
        assertEquals(rep.newKeyId, app.futureme.core.crypto.FieldCipher.keyIdOf(env.db.capsules().get(id)!!.contentEnc))
    }

    @Test fun rotationIsIdempotent() = runBlocking {
        draftWith(); env.rekey.rotateAndMigrate()
        val again = env.rekey.migrate()
        assertEquals(0, again.fieldsMigrated); assertEquals(0, again.filesMigrated)
    }

    @Test fun rotationKeepsOldKeyWhileSomethingUnreadableStillNeedsIt() = runBlocking {
        val good = draftWith("good"); val bad = draftWith("bad")
        val oldId = env.ring.current().id
        env.db.capsules().get(bad)!!.let { r -> env.db.capsules().replaceEncrypted(bad, r.titleEnc, r.contentEnc.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }) }
        val rep = env.rekey.rotateAndMigrate()
        assertTrue(rep.fieldsUnreadable >= 1); assertTrue(rep.discardedKeys.isEmpty()); assertTrue(oldId in env.ring.ids())
        assertEquals("good", env.capsules.get(good)!!.content!!.body)
        assertTrue(env.capsules.get(bad)!!.summary.readability is Readability.Unreadable)
    }

    // ---------- backup / recovery ----------
    private suspend fun populate(): String {
        val id = draftWith("backup body SECRET")
        attach(id)
        env.reflections.save(id, ReflectionAnswers(whatAchieved = "a"))
        env.thoughts.saveToday("today")
        return id
    }

    private fun export(pass: String): ByteArray = runBlocking { ByteArrayOutputStream().also { env.backup.export(it, pass.toCharArray(), SecretMode.PASSPHRASE) }.toByteArray() }

    private fun freshTarget(): TestEnv = TestEnv(ApplicationProvider.getApplicationContext(), InMemoryKeyRing(seed = 50), env.clock)

    @Test fun backupRoundTripIntoFreshInstall() = runBlocking {
        val id = populate()
        val bytes = export("correct horse battery")
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("SECRET"))
        val t = freshTarget()
        try {
            val r = t.backup.import(ByteArrayInputStream(bytes), "correct horse battery".toCharArray()) as ImportOutcome.Done
            assertEquals(1, r.added); assertEquals(1, r.attachments); assertEquals(1, r.reflections); assertEquals(1, r.thoughts)
            assertEquals("backup body SECRET", t.capsules.get(id)!!.content!!.body)
            val out = ByteArrayOutputStream(); t.attachments.readTo(t.attachments.list(id).single(), out); assertArrayEquals(photo, out.toByteArray())
            // re-encrypted under the target's own key
            assertEquals(t.ring.current().id, app.futureme.core.crypto.FieldCipher.keyIdOf(t.db.capsules().get(id)!!.contentEnc))
        } finally { t.close() }
    }

    @Test fun wrongPassphraseIsReportedAndNothingImported() = runBlocking {
        populate(); val bytes = export("correct horse battery")
        val t = freshTarget()
        try {
            assertEquals(ImportOutcome.WrongSecret, t.backup.import(ByteArrayInputStream(bytes), "wrong passphrase!".toCharArray()))
            assertEquals(0, t.db.capsules().count())
        } finally { t.close() }
    }

    @Test fun tamperedBackupIsRejectedAtomically() = runBlocking {
        populate(); val bytes = export("correct horse battery")
        bytes[bytes.size - 40] = (bytes[bytes.size - 40].toInt() xor 1).toByte()
        val t = freshTarget()
        try {
            val r = t.backup.import(ByteArrayInputStream(bytes), "correct horse battery".toCharArray())
            assertTrue(r is ImportOutcome.Damaged)
            assertEquals(0, t.db.capsules().count()); assertEquals(0, t.vault.dir.listFiles()!!.size)
        } finally { t.close() }
    }

    @Test fun nonBackupFileIsRecognised() = runBlocking {
        assertEquals(ImportOutcome.NotABackup, env.backup.import(ByteArrayInputStream("hello world, not a backup at all".toByteArray()), "x".toCharArray()))
    }

    @Test fun importNeverOverwritesReadableAndRestoresUnreadable() = runBlocking {
        val id = populate(); val bytes = export("correct horse battery")
        // existing & readable -> skipped
        env.capsules.saveEdit(id, DraftEdit("T", LetterContent("edited after backup")))
        val r1 = env.backup.import(ByteArrayInputStream(bytes), "correct horse battery".toCharArray()) as ImportOutcome.Done
        assertEquals(1, r1.skippedExisting); assertEquals(0, r1.added)
        assertEquals("edited after backup", env.capsules.get(id)!!.content!!.body)
        // existing but unreadable -> restored from the user's own backup
        env.ring.forget(env.ring.ids().first()); env.ring.rotate()
        val r2 = env.backup.import(ByteArrayInputStream(bytes), "correct horse battery".toCharArray()) as ImportOutcome.Done
        assertEquals(1, r2.restoredUnreadable)
        assertEquals("backup body SECRET", env.capsules.get(id)!!.content!!.body)
    }

    @Test fun backupRoundTripWithRecoveryKeyMode() = runBlocking {
        val id = populate()
        val key = RecoveryKey.generate()
        val bytes = ByteArrayOutputStream().also { env.backup.export(it, BackupCrypto.normalize(key, SecretMode.RECOVERY_KEY).toCharArray(), SecretMode.RECOVERY_KEY) }.toByteArray()
        val t = freshTarget()
        try {
            // user types it lower-case with spaces; normalisation must make it match
            val typed = key.lowercase().replace("-", " ")
            val r = t.backup.import(ByteArrayInputStream(bytes), BackupCrypto.normalize(typed, SecretMode.RECOVERY_KEY).toCharArray()) as ImportOutcome.Done
            assertEquals(1, r.added)
            assertEquals("backup body SECRET", t.capsules.get(id)!!.content!!.body)
        } finally { t.close() }
    }

    @Test fun headerModeIsReadOnceForBothModes() {
        for (m in SecretMode.values()) {
            val out = ByteArrayOutputStream(); BackupCrypto.writeHeader(out, m, 600_000, ByteArray(16) { 3 })
            val h = BackupCrypto.readHeader(ByteArrayInputStream(out.toByteArray()))
            assertEquals(m, h.mode); assertEquals(600_000, h.iterations); assertEquals(3, h.salt[0].toInt())
        }
    }

    @Test fun recoveryKeyFormat() {
        val k = RecoveryKey.generate()
        assertTrue(Regex("([A-Z2-9]{5}-){4}[A-Z2-9]{5}").matches(k))
        assertTrue(RecoveryKey.isValid(k.lowercase().replace("-", " ")))
        assertFalse(RecoveryKey.isValid("short"))
        assertNotEquals(k, RecoveryKey.generate())
        assertEquals(RecoveryKey.normalize(k), BackupCrypto.normalize(k.lowercase(), SecretMode.RECOVERY_KEY))
    }

    @Test fun exportReportsUnreadableItemsInsteadOfHidingThem() = runBlocking {
        populate(); val bad = draftWith("bad")
        env.db.capsules().get(bad)!!.let { r -> env.db.capsules().replaceEncrypted(bad, r.titleEnc, r.contentEnc.copyOf().also { it[it.size - 1] = 0 }) }
        val out = ByteArrayOutputStream()
        val rep = env.backup.export(out, "correct horse battery".toCharArray(), SecretMode.PASSPHRASE)
        assertEquals(1, rep.capsules); assertEquals(1, rep.skippedUnreadable)
    }

    // ---------- deletion ----------
    @Test fun deleteEverythingRemovesDataAndDestroysOldKeys() = runBlocking {
        val id = populate(); val oldKeys = env.ring.ids()
        val oldBlob = env.db.capsules().get(id)!!.contentEnc
        env.deletion.deleteEverything()
        assertEquals(0, env.db.capsules().count()); assertTrue(env.db.attachments().all().isEmpty())
        assertTrue(env.db.reflections().all().isEmpty()); assertTrue(env.db.thoughts().all().isEmpty())
        assertEquals(0, env.vault.dir.listFiles()!!.size)
        assertTrue(env.scheduler.cancelledAll)
        assertTrue(env.ring.ids().none { it in oldKeys })
        assertTrue(env.cipher.decrypt(oldBlob, "capsule:$id:content") is app.futureme.core.crypto.DecryptResult.Failure)
    }
}
