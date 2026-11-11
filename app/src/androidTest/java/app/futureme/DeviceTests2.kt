package app.futureme

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaPlayer
import android.os.ParcelFileDescriptor
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.futureme.data.maintenance.ImportOutcome
import app.futureme.data.maintenance.SecretMode
import app.futureme.data.work.NextCapsuleWidget
import app.futureme.domain.*
import app.futureme.ui.screens.EditorViewModel
import app.futureme.ui.screens.PdfExporter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class DeviceTests2 {
    // vivo freezes processes with no foreground activity; keep one resumed for the whole test.
    @get:org.junit.Rule val foreground = androidx.test.ext.junit.rules.ActivityScenarioRule(MainActivity::class.java)
    private val ctx = ApplicationProvider.getApplicationContext<FutureMeApp>()
    private val c get() = ctx.container

    init {
        Thread {
            Thread.sleep(25_000)
            for ((t, st) in Thread.getAllStackTraces()) {
                if (t.name.startsWith("Signal") || t.name.contains("FinalizerDaemon") || t.name.contains("ReferenceQueue") || t.name.contains("HeapTask")) continue
                android.util.Log.e("FMDUMP", "THREAD ${t.name} state=${t.state}\n" + st.take(18).joinToString("\n") { "    at $it" })
            }
        }.apply { isDaemon = true }.start()
    }

    private fun photoFile(name: String = "p.jpg"): File {
        val dir = File(ctx.cacheDir, "view").also { it.mkdirs() }
        val bmp = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 60, 90)) }
        return File(dir, name).also { f -> FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
    }

    private suspend fun waitFor(ms: Long = 15_000, cond: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return; delay(200) }
        fail("timed out")
    }

    private fun editorVm(id: String): EditorViewModel {
        var vm: EditorViewModel? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { vm = EditorViewModel(c, id) }
        return vm!!
    }

    @Test fun photoFromContentUriIsEncryptedAndDecodable() = runBlocking {
        val id = c.capsules.createDraft(title = "pick", content = LetterContent("with photo"))
        val f = photoFile()
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val vm = editorVm(id)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { vm.attach(uri, AttachmentType.PHOTO) }
        waitFor { c.attachments.list(id).size == 1 }
        val a = c.attachments.list(id).single()
        assertEquals(AttachmentType.PHOTO, a.type); assertEquals(AttachmentHealth.OK, a.health)
        val vaultFile = File(ctx.noBackupFilesDir, "vault").listFiles()!!.first { it.name.endsWith(".fme") }
        assertFalse("ciphertext must not be a JPEG", vaultFile.readBytes().take(2) == listOf(0xFF.toByte(), 0xD8.toByte()))
        val out = ByteArrayOutputStream(); c.attachments.readTo(a, out)
        val bmp = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
        assertEquals(800, bmp.width)
        c.capsules.delete(id)
    }

    @Test fun microphoneRecordingIsEncryptedAndPlayable() = runBlocking {
        val id = c.capsules.createDraft(title = "voice", content = LetterContent("with voice"))
        val vm = editorVm(id)
        var started = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync { started = vm.startRecording() }
        assertTrue("recorder started", started)
        delay(2500)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { vm.stopRecording() }
        val rec = vm.recordedFile
        assertNotNull(rec); assertTrue(rec!!.length() > 1000)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { vm.attachRecording() }
        waitFor { c.attachments.list(id).size == 1 }
        val a = c.attachments.list(id).single()
        assertEquals(AttachmentType.AUDIO, a.type)
        val f = c.attachments.decryptToCache(a)
        val mp = MediaPlayer().apply { setDataSource(f.absolutePath); prepare() }
        assertTrue("duration ${mp.duration}", mp.duration in 1500..4500); mp.release()
        c.attachments.clearViewCache(); c.capsules.delete(id)
    }

    @Test fun pdfExportRendersBackWithPhoto() = runBlocking {
        val id = c.capsules.createDraft(title = "PDF letter", content = LetterContent("**Dear me**\n- one\n- two\n" + "Long paragraph. ".repeat(400), Mood.CALM, goals = "goal a"))
        c.capsules.saveEdit(id, DraftEdit("PDF letter", LetterContent("**Dear me**\n- one\n- two\n" + "Long paragraph. ".repeat(400), Mood.CALM, goals = "goal a")))
        val f = photoFile("pdf.jpg")
        c.attachments.add(id, AttachmentType.PHOTO, "pdf.jpg", "image/jpeg", f.length()) { f.inputStream() }
        val pdf = File(ctx.cacheDir, "t.pdf")
        val pages = FileOutputStream(pdf).use { PdfExporter(c).export(id, true, it) }.getOrThrow()
        assertTrue("pages=$pages", pages >= 2)
        assertEquals("%PDF", pdf.readBytes().copyOf(4).toString(Charsets.US_ASCII))
        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                assertEquals(pages, r.pageCount)
                val page = r.openPage(0)
                val bmp = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY); page.close()
                var dark = 0; for (x in 0 until bmp.width step 4) for (y in 0 until bmp.height step 4) if (Color.red(bmp.getPixel(x, y)) < 128) dark++
                assertTrue("page has ink: $dark", dark > 100)
            }
        }
        pdf.delete(); c.capsules.delete(id)
    }

    @Test fun sealedCapsuleCannotBeExported() = runBlocking {
        val id = c.capsules.createDraft(title = "sealed", content = LetterContent("secret"))
        val at = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusDays(2)
        c.capsules.seal(id, app.futureme.core.time.DeliveryPlanner.resolve(at.toLocalDate(), at.toLocalTime(), java.time.ZoneOffset.UTC), false)
        val r = PdfExporter(c).export(id, false, ByteArrayOutputStream())
        assertTrue(r.isFailure)
        c.capsules.delete(id)
    }

    @Test fun backupDeleteRestoreOnRealKeystore() = runBlocking {
        val id = c.capsules.createDraft(title = "round trip", content = LetterContent("restore me please"))
        c.capsules.saveEdit(id, DraftEdit("round trip", LetterContent("restore me please", Mood.HOPEFUL, goals = "keep going")))
        val f = photoFile("bk.jpg"); c.attachments.add(id, AttachmentType.PHOTO, "bk.jpg", "image/jpeg", f.length()) { f.inputStream() }
        c.reflections.save(id, ReflectionAnswers(whatChanged = "plenty"))
        val bak = File(ctx.cacheDir, "t.fmbackup")
        val t0 = System.currentTimeMillis()
        val rep = FileOutputStream(bak).use { c.backup.export(it, "correct horse staple".toCharArray(), SecretMode.PASSPHRASE) }
        val took = System.currentTimeMillis() - t0
        assertEquals(1, rep.capsules); assertEquals(0, rep.skippedUnreadable)
        assertFalse(String(bak.readBytes(), Charsets.ISO_8859_1).contains("restore me"))
        // wrong secret first
        assertEquals(ImportOutcome.WrongSecret, bak.inputStream().use { c.backup.import(it, "nope nope nope!".toCharArray()) })
        val oldKeys = c.keyRing.ids()
        c.deletion.deleteEverything()
        assertEquals(0, c.db.capsules().count()); assertTrue(c.keyRing.ids().none { it in oldKeys })
        val r = bak.inputStream().use { c.backup.import(it, "correct horse staple".toCharArray()) } as ImportOutcome.Done
        assertEquals(1, r.added); assertEquals(1, r.attachments); assertEquals(1, r.reflections)
        val d = c.capsules.get(id)!!
        assertEquals("restore me please", d.content!!.body); assertEquals(Mood.HOPEFUL, d.content!!.mood)
        val out = ByteArrayOutputStream(); c.attachments.readTo(c.attachments.list(id).single(), out)
        assertEquals(800, BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size()).width)
        assertEquals("plenty", c.reflections.observeFor(id).first().single().answers.whatChanged)
        println("BACKUP export+kdf took ${took}ms")
        c.capsules.delete(id); bak.delete(); Unit
    }

    @Test fun widgetProviderRegisteredAndLayoutInflates() {
        val mgr = AppWidgetManager.getInstance(ctx)
        assertTrue(mgr.installedProviders.any { it.provider == ComponentName(ctx, NextCapsuleWidget::class.java) })
        val v = RemoteViews(ctx.packageName, R.layout.widget_next)
        v.setTextViewText(R.id.widget_line, "Opens in 3 days")
        val root = v.apply(ctx, FrameLayout(ctx))
        assertNotNull(root.findViewById(R.id.widget_line))
        runBlocking { app.futureme.data.work.NextCapsuleWidgetUpdater.update(ctx) } // must not throw with or without a placed widget
    }

    @Test fun biometricCapabilityReport() {
        val ok = androidx.biometric.BiometricManager.from(ctx).canAuthenticate(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG or androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        println("BIOMETRIC canAuthenticate=$ok (0 = success)")
    }
}

@RunWith(AndroidJUnit4::class)
class ImportFileDiagnostic {
    @get:org.junit.Rule val foreground = androidx.test.ext.junit.rules.ActivityScenarioRule(MainActivity::class.java)
    @Test fun importUserBackupFromCache() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<FutureMeApp>()
        val f = File(ctx.cacheDir, "in.fmbackup")
        if (!f.exists()) return@runBlocking
        val key = InstrumentationRegistry.getArguments().getString("key") ?: return@runBlocking
        val norm = app.futureme.data.maintenance.BackupCrypto.normalize(key, SecretMode.RECOVERY_KEY)
        android.util.Log.e("FMDIAG", "normalized=$norm len=${norm.length}")
        try {
            f.inputStream().use { inp ->
                val h = app.futureme.data.maintenance.BackupCrypto.readHeader(inp)
                android.util.Log.e("FMDIAG", "header mode=${h.mode} iters=${h.iterations}")
                val k = app.futureme.data.maintenance.BackupCrypto.derive(norm.toCharArray(), h.salt, h.iterations)
                val plain = app.futureme.core.crypto.StreamCrypto(app.futureme.data.maintenance.SingleKeyRing(k)).decryptingStream(inp, "backup").readBytes()
                android.util.Log.e("FMDIAG", "plain=${plain.size}")
                val z = java.util.zip.ZipInputStream(plain.inputStream())
                while (true) { val e = z.nextEntry ?: break; android.util.Log.e("FMDIAG", "entry ${e.name}") }
            }
        } catch (e: Throwable) { android.util.Log.e("FMDIAG", "trace failed: $e") }
        val r = f.inputStream().use { ctx.container.backup.import(it, norm.toCharArray()) }
        android.util.Log.e("FMDIAG", "result=$r")
        assertTrue("result=$r", r is ImportOutcome.Done)
    }
}
