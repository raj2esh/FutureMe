package app.futureme

import android.app.Application
import android.content.Context
import app.futureme.android.AndroidNotifier
import app.futureme.android.KeystoreKeyWrapper
import app.futureme.core.crypto.FieldCipher
import app.futureme.core.crypto.StreamCrypto
import app.futureme.core.crypto.WrappedKeyRing
import app.futureme.data.db.FutureMeDatabase
import app.futureme.data.files.Vault
import app.futureme.data.maintenance.BackupService
import app.futureme.data.maintenance.DataDeletionService
import app.futureme.data.maintenance.RekeyService
import app.futureme.data.prefs.SettingsStore
import app.futureme.data.repo.*
import app.futureme.data.work.WorkDeliveryScheduler
import app.futureme.domain.DeliveryReconciler
import app.futureme.domain.ai.AiService
import app.futureme.domain.ai.NoAiProvider
import app.futureme.domain.ai.RateLimiter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.time.Clock

/** Manual dependency container (no DI framework: fewer moving parts, no annotation processing). */
class AppContainer(val context: Context, val clock: Clock = Clock.systemUTC()) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val keyWrapper = KeystoreKeyWrapper()
    val keyRing by lazy { WrappedKeyRing(File(context.noBackupFilesDir, "keyring.json"), keyWrapper) }
    val fieldCipher by lazy { FieldCipher(keyRing) }
    val streamCrypto by lazy { StreamCrypto(keyRing) }
    val db by lazy { FutureMeDatabase.build(context) }
    val vault by lazy { Vault(File(context.noBackupFilesDir, "vault")) }
    val settings by lazy { SettingsStore(context) }

    val capsules by lazy { CapsuleRepository(db, fieldCipher, vault, clock) }
    val attachments by lazy { AttachmentStore(db, fieldCipher, streamCrypto, vault, clock, File(context.cacheDir, "view")) }
    val reflections by lazy { ReflectionRepository(db, fieldCipher, clock) }
    val thoughts by lazy { ThoughtRepository(db, fieldCipher, clock) }
    val aiRepo by lazy { AiRepository(db, fieldCipher, clock) }
    val profile by lazy { ProfileRepository(db, clock) }

    val workScheduler by lazy { WorkDeliveryScheduler(context) }
    val scheduler get() = workScheduler
    val notifier by lazy { AndroidNotifier(context) }
    val reconciler by lazy { DeliveryReconciler(capsules, notifier, clock, notificationsEnabled = { settings.flow.first().notificationsEnabled }) }

    val aiProvider get() = NoAiProvider
    val aiService by lazy { AiService({ aiProvider }, RateLimiter(5, 60_000) { System.currentTimeMillis() }) }

    val backup by lazy { BackupService(db, fieldCipher, attachments, vault, clock) }
    val rekey by lazy { RekeyService(db, keyRing, fieldCipher, attachments, vault) }
    val deletion by lazy { DataDeletionService(db, keyRing, vault, attachments, scheduler) }
}

class FutureMeApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Clear any decrypted viewer files left behind by an earlier crash.
        container.attachments.clearViewCache()
        container.appScope.launch {
            runCatching {
                container.profile.ensure()
                container.scheduler.ensurePeriodicReconcile()
                container.reconciler.reconcile()
                container.reconciler.rescheduleAll(container.scheduler)
            }
        }
    }
}
