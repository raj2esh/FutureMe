@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.futureme.ui.components

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.futureme.AppContainer
import app.futureme.core.text.Markdown
import app.futureme.core.time.Countdown
import app.futureme.domain.CapsuleStatus
import app.futureme.domain.CapsuleSummary
import app.futureme.domain.Mood
import app.futureme.domain.Readability
import app.futureme.ui.theme.CardShape
import app.futureme.ui.theme.LocalFm
import app.futureme.ui.theme.LocalReduceMotion
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

val LocalContainer = staticCompositionLocalOf<AppContainer> { error("no container") }

/** Ticks while the screen is visible and refreshes immediately on resume (countdowns are never stored). */
@Composable
fun rememberNow(everyMs: Long = 30_000): Instant {
    val container = LocalContainer.current
    var now by remember { mutableStateOf(container.clock.instant()) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { now = container.clock.instant(); delay(everyMs) }
        }
    }
    return now
}

object Fmt {
    private val dateFmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    private val dateTimeFmt = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    private val longDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
    fun date(i: Instant, zone: ZoneId = ZoneId.systemDefault()): String = dateFmt.withLocale(Locale.getDefault()).format(i.atZone(zone))
    fun longDate(i: Instant, zone: ZoneId = ZoneId.systemDefault()): String = longDate.withLocale(Locale.getDefault()).format(i.atZone(zone))
    fun dateTime(i: Instant, zone: ZoneId = ZoneId.systemDefault()): String = dateTimeFmt.withLocale(Locale.getDefault()).format(i.atZone(zone))
    fun zoneOf(id: String?): ZoneId = runCatching { ZoneId.of(id ?: "") }.getOrDefault(ZoneId.systemDefault())

    fun countdown(now: Instant, delivery: Instant): String {
        val r = Countdown.remaining(now, delivery)
        return when {
            r.isDue -> "Ready to open"
            r.days >= 2 -> "${r.days} days"
            r.days == 1L -> "1 day ${r.hours}h"
            r.hours >= 1 -> "${r.hours}h ${r.minutes}m"
            else -> "${maxOf(1, r.minutes)} min"
        }
    }

    fun statusLabel(s: CapsuleStatus) = when (s) {
        CapsuleStatus.DRAFT -> "Draft"; CapsuleStatus.SEALED -> "Sealed"
        CapsuleStatus.READY_TO_OPEN -> "Ready to open"; CapsuleStatus.OPENED -> "Opened"
    }
}

@Composable
fun GlassCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val fm = LocalFm.current
    val base = modifier.clip(CardShape).background(fm.glass).then(
        if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
    Surface(color = Color.Transparent, shape = CardShape, border = BorderStroke(1.dp, fm.glassBorder), modifier = base) {
        Column(Modifier.padding(18.dp), content = content)
    }
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val fm = LocalFm.current
    Box(
        modifier
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(if (enabled) Brush.horizontalGradient(listOf(fm.accentA, fm.accentB)) else Brush.horizontalGradient(listOf(fm.muted.copy(alpha = 0.3f), fm.muted.copy(alpha = 0.3f))))
            .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) Color(0xFF0B1026) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), textAlign = TextAlign.Center) }
}

@Composable
fun SoftButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, LocalFm.current.glassBorder)) { Text(text) }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { })
        if (action != null && onAction != null) TextButton(onAction) { Text(action) }
    }
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium) {
    Text(text, modifier, style = style, color = LocalFm.current.muted)
}

@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CapsuleGlyph(Modifier.size(64.dp), progress = 0f)
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Muted(body, Modifier.fillMaxWidth(), MaterialTheme.typography.bodyMedium)
        action?.invoke()
    }
}

@Composable
fun ErrorCard(message: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    GlassCard(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error)
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
        action?.let { Spacer(Modifier.height(8.dp)); it() }
    }
}

@Composable
fun LoadingBox(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

/** Small decorative capsule. Progress fills it like a vial; purely visual. */
@Composable
fun CapsuleGlyph(modifier: Modifier = Modifier, progress: Float, glow: Boolean = true) {
    val fm = LocalFm.current
    val reduce = LocalReduceMotion.current
    val pulse by rememberInfiniteTransition(label = "glow").animateFloat(0.55f, 1f, infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "p")
    val alpha = if (reduce || !glow) 0.8f else pulse
    Canvas(modifier.semantics { contentDescription = "Time capsule" }) {
        val w = size.width * 0.5f; val h = size.height * 0.92f
        val left = (size.width - w) / 2f; val top = (size.height - h) / 2f
        drawRoundRect(Brush.radialGradient(listOf(fm.glow.copy(alpha = 0.35f * alpha), Color.Transparent), center = center, radius = size.minDimension * 0.75f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.minDimension))
        drawRoundRect(fm.glassBorder.copy(alpha = 0.9f), Offset(left, top), Size(w, h), androidx.compose.ui.geometry.CornerRadius(w / 2), style = Stroke(3f))
        val fillH = h * progress.coerceIn(0f, 1f)
        if (fillH > 2f) drawRoundRect(Brush.verticalGradient(listOf(fm.accentB, fm.accentA), startY = top + h - fillH, endY = top + h), Offset(left + 4f, top + h - fillH), Size(w - 8f, fillH - 4f), androidx.compose.ui.geometry.CornerRadius((w - 8f) / 2))
        drawLine(fm.glassBorder, Offset(left, top + h * 0.38f), Offset(left + w, top + h * 0.38f), 2f)
    }
}

/** Circular countdown with the main text in the middle. */
@Composable
fun CountdownRing(progress: Float, title: String, subtitle: String, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 168.dp) {
    val fm = LocalFm.current
    val animated by animateFloatAsState(progress, tween(900), label = "ring")
    Box(modifier.size(size).semantics { contentDescription = "$title $subtitle, ${(progress * 100).toInt()} percent of the wait is over" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 10.dp.toPx()
            drawArc(fm.glassBorder, 0f, 360f, false, Offset(stroke / 2, stroke / 2), Size(this.size.width - stroke, this.size.height - stroke), style = Stroke(stroke))
            drawArc(Brush.sweepGradient(listOf(fm.accentB, fm.accentA, fm.accentB)), -90f, 360f * animated, false, Offset(stroke / 2, stroke / 2), Size(this.size.width - stroke, this.size.height - stroke), style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Muted(subtitle, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
fun StatusPill(status: CapsuleStatus, modifier: Modifier = Modifier) {
    val fm = LocalFm.current
    val color = when (status) {
        CapsuleStatus.DRAFT -> fm.muted; CapsuleStatus.SEALED -> fm.accentB
        CapsuleStatus.READY_TO_OPEN -> Color(0xFFFFC857); CapsuleStatus.OPENED -> fm.accentA
    }
    Text(
        Fmt.statusLabel(status), modifier.clip(CircleShape).background(color.copy(alpha = 0.18f)).padding(horizontal = 10.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelMedium, color = if (fm.isDark) color else color.copy(alpha = 1f),
    )
}

@Composable
fun CapsuleCard(c: CapsuleSummary, now: Instant, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val status = c.effectiveStatus(now)
    val delivery = c.deliveryAtUtc
    GlassCard(modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val progress = if (delivery != null && c.sealedAt != null && status != CapsuleStatus.OPENED) Countdown.progress(c.sealedAt, delivery, now) else if (status == CapsuleStatus.OPENED) 1f else 0f
            CapsuleGlyph(Modifier.size(52.dp), progress, glow = status == CapsuleStatus.READY_TO_OPEN)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val locked = c.readability is Readability.Unreadable
                Text(if (locked) "Locked letter" else c.title.ifBlank { "Untitled letter" }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Muted("Written ${Fmt.date(c.createdAt)}", style = MaterialTheme.typography.labelMedium)
                if (delivery != null) {
                    val zone = Fmt.zoneOf(c.originalTimezone)
                    Muted(
                        when (status) {
                            CapsuleStatus.OPENED -> "Opened ${Fmt.date(c.openedAt ?: delivery)}"
                            CapsuleStatus.READY_TO_OPEN -> "Delivered ${Fmt.date(delivery, zone)}"
                            else -> "Opens ${Fmt.date(delivery, zone)} · ${Fmt.countdown(now, delivery)}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(status)
                c.mood?.let { Muted(it.label, style = MaterialTheme.typography.labelMedium) }
            }
        }
    }
}

@Composable
fun MoodChips(selected: Mood?, onSelect: (Mood?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Mood.values().forEach { m ->
            FilterChip(selected == m, { onSelect(if (selected == m) null else m) }, label = { Text(m.label) })
        }
    }
}

/** Renders the markdown subset (bold, italic, bullet lists). */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyLarge) {
    val blocks = remember(text) { Markdown.parse(text) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        blocks.forEach { b ->
            val annotated: AnnotatedString = buildAnnotatedString {
                if (b.bullet) append("•  ")
                b.runs.forEach { r ->
                    withStyle(SpanStyle(fontWeight = if (r.bold) FontWeight.Bold else null, fontStyle = if (r.italic) FontStyle.Italic else null)) { append(r.text) }
                }
            }
            if (annotated.text.isBlank()) Spacer(Modifier.height(8.dp)) else Text(annotated, style = style, modifier = Modifier.padding(start = if (b.bullet) 6.dp else 0.dp))
        }
    }
}

/** Gentle haptics that respect the user's setting. */
class Haptics(private val context: Context, private val enabled: Boolean) {
    private fun vibrator(): Vibrator? = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
    fun tick() { if (enabled) runCatching { vibrator()?.vibrate(VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE)) } }
    fun thump() { if (enabled) runCatching { vibrator()?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 30, 60, 50), -1)) } }
}

@Composable
fun rememberHaptics(enabled: Boolean): Haptics { val c = LocalContext.current; return remember(enabled) { Haptics(c, enabled) } }

fun friendlyCrypto(f: app.futureme.core.crypto.CryptoFailure) = when (f) {
    app.futureme.core.crypto.CryptoFailure.MISSING_KEY -> "The key that protected this is no longer on this device."
    app.futureme.core.crypto.CryptoFailure.WRONG_KEY -> "This was protected with a different key than the one on this device."
    app.futureme.core.crypto.CryptoFailure.AUTH_FAILED -> "This data has been damaged or altered, so it can't be trusted."
    app.futureme.core.crypto.CryptoFailure.KEYS_UNAVAILABLE -> "This device's encryption keys are unavailable."
    app.futureme.core.crypto.CryptoFailure.UNSUPPORTED_VERSION -> "This was saved by a newer version of the app."
    app.futureme.core.crypto.CryptoFailure.MALFORMED -> "This data is not in a readable format."
}
