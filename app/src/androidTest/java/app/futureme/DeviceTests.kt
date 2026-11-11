package app.futureme

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.futureme.android.KeystoreKeyWrapper
import app.futureme.core.crypto.*
import app.futureme.core.time.DeliveryPlanner
import app.futureme.domain.*
import app.futureme.data.repo.SealOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneOffset
import java.time.ZonedDateTime

@RunWith(AndroidJUnit4::class)
class KeystoreInstrumentedTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private fun dir() = File(ctx.cacheDir, "kt-${System.nanoTime()}").also { it.mkdirs() }

    @Test fun realKeystoreRoundTripPersistAndLoss() {
        val alias = "futureme_test_${System.nanoTime()}"
        val w = KeystoreKeyWrapper(alias)
        val f = File(dir(), "keyring.json")
        val ring = WrappedKeyRing(f, w)
        assertEquals(KeyRingStatus.READY, ring.status())
        val cipher = FieldCipher(ring)
        val blob = cipher.encryptString("hello keystore", "ctx")
        assertEquals("hello keystore", cipher.decryptString(blob, "ctx").getOrThrow())
        // process restart
        val ring2 = WrappedKeyRing(f, KeystoreKeyWrapper(alias))
        assertEquals("hello keystore", FieldCipher(ring2).decryptString(blob, "ctx").getOrThrow())
        // streaming
        val data = ByteArray(300_000) { it.toByte() }
        val enc = ByteArrayOutputStream().also { StreamCrypto(ring2).encrypt(ByteArrayInputStream(data), it, "f") }.toByteArray()
        assertArrayEquals(data, ByteArrayOutputStream().also { StreamCrypto(ring2).decrypt(ByteArrayInputStream(enc), it, "f") }.toByteArray())
        // rotation
        val k2 = ring2.rotate()
        assertEquals("hello keystore", FieldCipher(ring2).decryptString(blob, "ctx").getOrThrow())
        assertEquals(k2.id, ring2.current().id)
        // key invalidation: delete the Keystore master key
        java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        val lost = WrappedKeyRing(f, KeystoreKeyWrapper(alias))
        assertEquals(KeyRingStatus.LOST, lost.status())
        assertTrue(FieldCipher(lost).decrypt(blob, "ctx") is DecryptResult.Failure)
        assertTrue(f.readText().contains("keys")) // file kept, not overwritten
    }
}

@RunWith(AndroidJUnit4::class)
class DeliveryInstrumentedTest {
    @Test fun sealedCapsuleBecomesReadyAndNotifiedExactlyOnceViaWorkManager() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<FutureMeApp>()
        val c = app.container
        val id = c.capsules.createDraft(title = "instrumented", content = LetterContent("device delivery test"))
        val at = ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(6)
        val plan = DeliveryPlanner.resolve(at.toLocalDate(), at.toLocalTime().withNano(0), ZoneOffset.UTC)
        assertTrue(c.capsules.seal(id, plan, false) is SealOutcome.Sealed)
        c.scheduler.schedule(id, plan.deliveryAtUtc, c.clock.instant())
        var status = ""; var notified: Long? = null
        val deadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < deadline) {
            val row = c.db.capsules().get(id)!!; status = row.status; notified = row.notifiedAt
            if (status == "READY_TO_OPEN" && (notified != null || !c.notifier.canNotify())) break
            delay(2000)
        }
        assertEquals("READY_TO_OPEN", status)
        if (c.notifier.canNotify()) {
            assertNotNull(notified)
            val nm = app.getSystemService(NotificationManager::class.java)
            val until = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < until && nm.activeNotifications.none { it.tag == "capsule" && it.id == id.hashCode() }) delay(250)
            assertEquals(1, nm.activeNotifications.count { it.tag == "capsule" && it.id == id.hashCode() })
            val r = c.reconciler.reconcile(); assertEquals(0, r.notified) // no duplicate
        }
        assertTrue(c.capsules.open(id) is app.futureme.data.repo.OpenOutcome.Opened)
        c.capsules.delete(id)
        app.getSystemService(NotificationManager::class.java).cancelAll()
    }

    @Test fun reconcileOnAppStartCatchesUpOverdueCapsule() = runBlocking {
        val c = ApplicationProvider.getApplicationContext<FutureMeApp>().container
        val id = c.capsules.createDraft(title = "overdue", content = LetterContent("x"))
        val at = ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(2)
        c.capsules.seal(id, DeliveryPlanner.resolve(at.toLocalDate(), at.toLocalTime().withNano(0), ZoneOffset.UTC), false)
        delay(4000) // no worker scheduled: only the foreground reconcile can deliver
        c.reconciler.reconcile()
        assertEquals("READY_TO_OPEN", c.db.capsules().get(id)!!.status)
        c.capsules.delete(id)
        InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(NotificationManager::class.java).cancelAll()
    }
}

@RunWith(AndroidJUnit4::class)
class UiSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun allFiveTabsRenderAndEditorAutosaves() {
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Write to Future Me").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Hello, dreamer.").assertExists()
        rule.onNodeWithText("Your future is being written today.").assertExists()
        rule.onNodeWithText("Write", useUnmergedTree = true).performClick()
        rule.onNodeWithText("Start a new letter").assertExists()
        rule.onAllNodesWithText("Capsules")[0].performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Capsules").fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText("Reflections")[0].performClick()
        rule.onNodeWithText("Goals").assertExists()
        rule.onAllNodesWithText("Profile")[0].performClick()
        rule.onNodeWithText("Delete all data").assertExists()
        rule.onNodeWithText("AI features are not connected yet", substring = true).assertExists()
        // Editor
        rule.onAllNodesWithText("Home")[0].performClick()
        rule.onNodeWithText("Write to Future Me").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Title").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Title").performTextInput("UI test letter")
        rule.onNodeWithText("Dear future me…").performTextInput("Hello from the UI test")
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Saved on this phone").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Choose delivery date & seal").performScrollTo().performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Before you seal").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Seal this letter").assertIsNotEnabled()
        rule.onNodeWithText("I understand that this letter will remain sealed until its delivery date.").performScrollTo().performClick()
        rule.onNodeWithText("Seal this letter").performScrollTo().assertIsEnabled()
        // clean up the draft so the phone is left as found
        rule.runOnUiThread { }
        val c = (rule.activity.application as FutureMeApp).container
        runBlocking { c.db.capsules().all().forEach { c.capsules.delete(it.id) } }
    }
}

@RunWith(AndroidJUnit4::class)
class NotifierDiagnosticTest {
    @Test fun postedNotificationIsVisibleToTheSystem() {
        val app = ApplicationProvider.getApplicationContext<FutureMeApp>()
        val n = app.container.notifier
        assertTrue("canNotify", n.canNotify())
        n.notifyReady("diag-capsule-id")
        Thread.sleep(1500)
        val nm = app.getSystemService(NotificationManager::class.java)
        val ours = nm.activeNotifications.map { "${it.tag}/${it.id}/${it.packageName}" }
        assertTrue("active=$ours", nm.activeNotifications.any { it.tag == "capsule" && it.id == "diag-capsule-id".hashCode() })
        nm.cancelAll()
    }
}
