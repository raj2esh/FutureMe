package app.futureme.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StyleSpan
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.futureme.AppContainer
import app.futureme.core.text.Markdown
import app.futureme.domain.*
import app.futureme.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.ZoneId

/** Renders a letter to a PDF entirely on the phone. Sealed capsules are never exported before delivery. */
class PdfExporter(private val c: AppContainer) {
    private val pageW = 595; private val pageH = 842; private val margin = 56

    suspend fun export(capsuleId: String, includePhotos: Boolean, out: OutputStream): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val d = c.capsules.get(capsuleId) ?: error("This letter no longer exists.")
            val s = d.summary
            require(s.status == CapsuleStatus.DRAFT || s.status == CapsuleStatus.OPENED) { "Only drafts and opened letters can be exported. Sealed capsules stay sealed until delivery." }
            val content = d.content ?: error("This letter can't be read, so it can't be exported.")
            val photos = if (includePhotos) c.attachments.list(capsuleId).filter { it.type == AttachmentType.PHOTO && it.health == AttachmentHealth.OK } else emptyList()
            val doc = PdfDocument()
            try {
                val w = Writer(doc)
                val brand = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = 0xFF6A5AE0.toInt(); typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD) }
                val titleP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f; color = 0xFF1C1B2E.toInt(); typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD) }
                val meta = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = 0xFF5E5B73.toInt() }
                val bodyP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f; color = 0xFF1C1B2E.toInt(); typeface = Typeface.SERIF }
                val head = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; color = 0xFF6A5AE0.toInt(); typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }

                w.text("FUTURE ME  ·  A message from your past. A surprise from your future.", brand, 6f)
                w.text(s.title.ifBlank { "Untitled letter" }, titleP, 8f)
                val zone = runCatching { ZoneId.of(s.originalTimezone ?: "") }.getOrDefault(ZoneId.systemDefault())
                w.text("Written ${Fmt.longDate(s.createdAt)}", meta, 2f)
                s.deliveryAtUtc?.let { w.text("Delivered ${Fmt.longDate(it, zone)}", meta, 2f) }
                s.openedAt?.let { w.text("Opened ${Fmt.longDate(it)}", meta, 2f) }
                content.mood?.let { w.text("Mood when written: ${it.label}", meta, 2f) }
                w.gap(14f)
                w.spannable(markdown(content.body), bodyP, 16f)
                listOf("My goals" to content.goals, "What I worried about" to content.worries, "What I was excited about" to content.excitement, "What I hoped would change" to content.hopeChange, "What I hoped would never change" to content.hopeStay).forEach { (h, t) ->
                    if (t.isNotBlank()) { w.text(h, head, 4f); w.spannable(markdown(t), bodyP, 12f) }
                }
                for (a in photos) {
                    val bytes = ByteArrayOutputStream().also { c.attachments.readTo(a, it) }.toByteArray()
                    val bmp = decode(bytes, 1200) ?: continue
                    w.bitmap(bmp)
                    bmp.recycle()
                }
                w.finish()
                doc.writeTo(out)
                doc.pages.size
            } finally { doc.close() }
        }
    }

    private fun decode(bytes: ByteArray, target: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= target) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun markdown(text: String): CharSequence {
        val sb = SpannableStringBuilder()
        Markdown.parse(text).forEachIndexed { i, b ->
            if (i > 0) sb.append('\n')
            if (b.bullet) sb.append("•  ")
            b.runs.forEach { r ->
                val start = sb.length; sb.append(r.text)
                if (r.bold || r.italic) sb.setSpan(StyleSpan(if (r.bold && r.italic) Typeface.BOLD_ITALIC else if (r.bold) Typeface.BOLD else Typeface.ITALIC), start, sb.length, 0)
            }
        }
        return sb
    }

    private inner class Writer(val doc: PdfDocument) {
        private var page: PdfDocument.Page? = null
        private var canvas: Canvas? = null
        private var y = margin.toFloat()
        private var n = 0
        private val width = pageW - 2 * margin

        private fun ensure(h: Float) {
            if (page == null || y + h > pageH - margin) { page?.let { doc.finishPage(it) }; n++; page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, n).create()); canvas = page!!.canvas; y = margin.toFloat() }
        }

        fun gap(h: Float) { y += h }

        fun text(t: String, paint: TextPaint, after: Float) = spannable(t, paint, after)

        fun spannable(t: CharSequence, paint: TextPaint, after: Float) {
            if (t.isBlank()) return
            val layout = StaticLayout.Builder.obtain(t, 0, t.length, paint, width).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(2f, 1f).build()
            // draw line-by-line so long letters flow across pages
            for (line in 0 until layout.lineCount) {
                val top = layout.getLineTop(line).toFloat(); val bottom = layout.getLineBottom(line).toFloat()
                ensure(bottom - top)
                val cv = canvas!!
                cv.save(); cv.translate(margin.toFloat(), y - top); cv.clipRect(0f, top, width.toFloat(), bottom); layout.draw(cv); cv.restore()
                y += bottom - top
            }
            y += after
        }

        fun bitmap(b: Bitmap) {
            val scale = minOf(width.toFloat() / b.width, 360f / b.height)
            val w = b.width * scale; val h = b.height * scale
            ensure(h + 12f)
            canvas!!.drawBitmap(Bitmap.createScaledBitmap(b, w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1), true), margin.toFloat(), y, null)
            y += h + 12f
        }

        fun finish() { if (page == null) ensure(1f); page?.let { doc.finishPage(it) }; page = null }
    }
}

@Composable
fun ExportPdfButton(capsuleId: String) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var status by remember { mutableStateOf<String?>(null) }
    var askPhotos by remember { mutableStateOf(false) }
    var includePhotos by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = "Creating PDF…"
            val r = context.contentResolver.openOutputStream(uri)?.use { PdfExporter(container).export(capsuleId, includePhotos, it) } ?: Result.failure(java.io.IOException("Couldn't open the destination."))
            status = r.fold({ "PDF saved ($it page${if (it == 1) "" else "s"})." }, { "Couldn't create the PDF: ${it.message}" })
        }
    }
    Column {
        SoftButton("Export as PDF", { askPhotos = true }, androidx.compose.ui.Modifier.fillMaxWidthCompat())
        status?.let { Muted(it, style = androidx.compose.material3.MaterialTheme.typography.labelMedium) }
    }
    if (askPhotos) androidx.compose.material3.AlertDialog(
        onDismissRequest = { askPhotos = false }, title = { Text("Export as PDF") },
        text = { Text("The PDF is created on this phone and is not encrypted by Future Me. Anyone with the file can read it. Include photos?") },
        confirmButton = { androidx.compose.material3.TextButton({ includePhotos = true; askPhotos = false; launcher.launch("Future Me letter.pdf") }) { Text("With photos") } },
        dismissButton = { androidx.compose.material3.TextButton({ includePhotos = false; askPhotos = false; launcher.launch("Future Me letter.pdf") }) { Text("Text only") } },
    )
}

private fun androidx.compose.ui.Modifier.fillMaxWidthCompat() = this.then(androidx.compose.ui.Modifier.fillMaxWidth())
