@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.futureme.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.futureme.AppContainer
import app.futureme.core.time.*
import app.futureme.data.prefs.Settings
import app.futureme.data.repo.OpenOutcome
import app.futureme.data.repo.SealOutcome
import app.futureme.data.work.NextCapsuleWidgetUpdater
import app.futureme.domain.*
import app.futureme.ui.TopBarBack
import app.futureme.ui.components.*
import app.futureme.ui.containerViewModel
import app.futureme.ui.theme.LocalFm
import app.futureme.ui.theme.LocalReduceMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter

// =============================================================== Seal

sealed interface SealUi {
    data object Editing : SealUi
    data object Sealing : SealUi
    data class Done(val deliveryAt: Instant, val schedulingNote: String?) : SealUi
    data class Error(val message: String) : SealUi
}

enum class Choice(val label: String, val preset: Preset?) {
    D30("30 days", Preset.DAYS_30), M6("6 months", Preset.MONTHS_6), Y1("1 year", Preset.YEAR_1), Y5("5 years", Preset.YEARS_5), CUSTOM("Custom date", null)
}

class SealViewModel(private val c: AppContainer, val id: String) : ViewModel() {
    var summary by mutableStateOf<CapsuleSummary?>(null); private set
    var choice by mutableStateOf(Choice.Y1); private set
    var customDate by mutableStateOf<LocalDate?>(null); private set
    var time by mutableStateOf(DeliveryPlanner.DEFAULT_TIME); private set
    var allowEditing by mutableStateOf(false)
    var confirmed by mutableStateOf(false)
    var ui by mutableStateOf<SealUi>(SealUi.Editing); private set
    var zone by mutableStateOf(ZoneId.systemDefault()); private set

    init {
        viewModelScope.launch {
            summary = c.capsules.get(id)?.summary
            time = c.settings.flow.first().defaultDeliveryTime
        }
    }

    fun refreshZone() { zone = ZoneId.systemDefault() }
    fun pick(ch: Choice) { choice = ch; if (ch == Choice.CUSTOM && customDate == null) customDate = LocalDate.now(zone).plusDays(1) }
    fun setDate(d: LocalDate) { customDate = d; choice = Choice.CUSTOM }
    fun changeTime(t: LocalTime) { time = t }

    fun planFor(now: Instant): DeliveryPlan {
        val date = choice.preset?.let { DeliveryPlanner.presetDate(it, now.atZone(zone).toLocalDate()) } ?: (customDate ?: now.atZone(zone).toLocalDate().plusDays(1))
        return DeliveryPlanner.resolve(date, time, zone)
    }

    fun seal() {
        val now = c.clock.instant()
        val plan = planFor(now)
        ui = SealUi.Sealing
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val r = c.capsules.seal(id, plan, allowEditing)
            // Let the ceremony play for a moment even when the database is instant.
            val wait = 1800 - (System.currentTimeMillis() - started)
            if (r is SealOutcome.Sealed && wait > 0) delay(wait)
            ui = when (r) {
                is SealOutcome.Sealed -> {
                    var note: String? = null
                    try { c.scheduler.schedule(id, plan.deliveryAtUtc, c.clock.instant()); c.scheduler.ensurePeriodicReconcile() }
                    catch (e: Exception) { note = "Your letter is sealed. The reminder couldn't be scheduled right now; it will be retried automatically." }
                    runCatching { NextCapsuleWidgetUpdater.update(c.context) }
                    SealUi.Done(r.deliveryAtUtc, note)
                }
                is SealOutcome.BadDate -> SealUi.Error("That delivery time has already passed. Please choose a later one. Your letter is still a draft.")
                SealOutcome.EmptyLetter -> SealUi.Error("There's nothing to seal yet. Write something first.")
                SealOutcome.NotADraft -> SealUi.Error("This letter is already sealed.")
                SealOutcome.NotFound -> SealUi.Error("This letter no longer exists.")
                is SealOutcome.Unreadable -> SealUi.Error("This letter can't be read, so it wasn't sealed. ${friendlyCrypto(r.reason)}")
                is SealOutcome.CryptoError -> SealUi.Error("Encryption isn't available right now, so nothing was sealed. Your draft is safe.")
            }
        }
    }

    fun backToEditing() { ui = SealUi.Editing }
}

@Composable
fun SealScreen(id: String, onBack: () -> Unit, onDone: (String) -> Unit) {
    val vm = containerViewModel(key = "seal-$id") { SealViewModel(it, id) }
    val now = rememberNow(10_000)
    LaunchedEffect(now) { vm.refreshZone() }
    var datePicker by remember { mutableStateOf(false) }
    var timePicker by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val ui = vm.ui

    Column(Modifier.fillMaxSize()) {
        TopBarBack("Seal your letter", onBack = { if (ui !is SealUi.Sealing) onBack() })
        when (ui) {
            is SealUi.Sealing -> SealingCeremony(done = false)
            is SealUi.Done -> {
                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    SealingCeremony(done = true, modifier = Modifier.size(220.dp))
                    Text("Sealed.", style = MaterialTheme.typography.displaySmall)
                    Spacer(Modifier.height(8.dp))
                    Muted("Your future self will be able to open this on ${Fmt.longDate(ui.deliveryAt)}.", Modifier.fillMaxWidth())
                    ui.schedulingNote?.let { Spacer(Modifier.height(8.dp)); Muted(it) }
                    Spacer(Modifier.height(24.dp))
                    PrimaryButton("View capsule", { onDone(id) })
                }
            }
            else -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                vm.summary?.let { Text(it.title.ifBlank { "Untitled letter" }, style = MaterialTheme.typography.headlineSmall) }
                Muted("When should your future self receive this?")
                val plan = vm.planFor(now)
                Choice.values().forEach { ch ->
                    val date = ch.preset?.let { DeliveryPlanner.presetDate(it, now.atZone(vm.zone).toLocalDate()) } ?: vm.customDate
                    GlassCard(Modifier.fillMaxWidth().semantics { contentDescription = "${ch.label}${date?.let { ", $it" } ?: ""}${if (vm.choice == ch) ", selected" else ""}" }, onClick = { vm.pick(ch); if (ch == Choice.CUSTOM) datePicker = true }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(vm.choice == ch, null)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(ch.label, style = MaterialTheme.typography.titleMedium)
                                Muted(date?.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.FULL)) ?: "Pick any future day", style = MaterialTheme.typography.labelMedium)
                            }
                            if (ch == Choice.CUSTOM && vm.choice == ch) TextButton({ datePicker = true }) { Text("Change") }
                        }
                    }
                }
                GlassCard(Modifier.fillMaxWidth(), onClick = { timePicker = true }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text("Delivery time", style = MaterialTheme.typography.titleMedium); Muted("Default is 09:00. Tap to change.", style = MaterialTheme.typography.labelMedium) }
                        Text(vm.time.format(DateTimeFormatter.ofPattern("HH:mm")), style = MaterialTheme.typography.headlineSmall)
                    }
                }

                SectionTitle("Before you seal")
                val validation = DeliveryPlanner.validate(plan, now)
                GlassCard(Modifier.fillMaxWidth()) {
                    SummaryRow("Local date", plan.effectiveLocal.toLocalDate().format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.FULL)))
                    SummaryRow("Local time", plan.effectiveLocal.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm")))
                    SummaryRow("Timezone", "${plan.zone.id} (UTC${plan.zone.rules.getOffset(plan.deliveryAtUtc)})")
                    SummaryRow("Exact moment (UTC)", DateTimeFormatter.ISO_INSTANT.format(plan.deliveryAtUtc))
                    when (plan.adjustment) {
                        Adjustment.GAP_SHIFTED_FORWARD -> Muted("That clock time doesn't exist on this day (clocks jump forward), so it was moved to ${plan.effectiveLocal.toLocalTime()}.", Modifier.padding(top = 8.dp), MaterialTheme.typography.labelMedium)
                        Adjustment.OVERLAP_EARLIER -> Muted("That clock time happens twice on this day (clocks go back). The earlier one is used.", Modifier.padding(top = 8.dp), MaterialTheme.typography.labelMedium)
                        Adjustment.NONE -> {}
                    }
                    Muted("This moment is fixed. If you travel to another timezone, it will not move.", Modifier.padding(top = 8.dp), MaterialTheme.typography.labelMedium)
                }
                if (validation != PlanValidation.Valid) ErrorCard(if (validation == PlanValidation.NotInFuture) "Choose a moment in the future." else "That's too far away. Please pick a date within 100 years.")

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Allow edits before delivery", style = MaterialTheme.typography.titleMedium); Muted("Off keeps the letter locked so it can't be changed by accident.", style = MaterialTheme.typography.labelMedium) }
                    Switch(vm.allowEditing, { vm.allowEditing = it })
                }
                Row(Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { vm.confirmed = !vm.confirmed }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(vm.confirmed, null)
                    Spacer(Modifier.width(8.dp))
                    Text("I understand that this letter will remain sealed until its delivery date.", style = MaterialTheme.typography.bodyMedium)
                }
                (ui as? SealUi.Error)?.let { ErrorCard(it.message) }
                PrimaryButton("Seal this letter", vm::seal, Modifier.fillMaxWidth(), enabled = vm.confirmed && validation == PlanValidation.Valid)
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (datePicker) {
        val tomorrow = LocalDate.now(vm.zone).plusDays(0)
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (vm.customDate ?: tomorrow.plusDays(1)).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = !Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate().isBefore(LocalDate.now(vm.zone))
            },
        )
        DatePickerDialog(
            onDismissRequest = { datePicker = false },
            confirmButton = { TextButton({ state.selectedDateMillis?.let { vm.setDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }; datePicker = false }) { Text("OK") } },
            dismissButton = { TextButton({ datePicker = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
    if (timePicker) {
        val st = rememberTimePickerState(vm.time.hour, vm.time.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { timePicker = false },
            confirmButton = { TextButton({ vm.changeTime(LocalTime.of(st.hour, st.minute)); timePicker = false }) { Text("OK") } },
            dismissButton = { TextButton({ timePicker = false }) { Text("Cancel") } },
            text = { TimePicker(st) },
        )
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Muted(label, Modifier.weight(0.9f), MaterialTheme.typography.labelMedium)
        Text(value, Modifier.weight(1.4f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
    }
}

/** Lid closes, a ring of light settles, the capsule glows. Static when motion is reduced. */
@Composable
fun SealingCeremony(done: Boolean, modifier: Modifier = Modifier.fillMaxSize()) {
    val reduce = LocalReduceMotion.current
    val fm = LocalFm.current
    val progress = remember { Animatable(if (reduce || done) 1f else 0f) }
    LaunchedEffect(done) { if (!reduce) progress.animateTo(1f, tween(1500, easing = FastOutSlowInEasing)) }
    Box(modifier.semantics { contentDescription = if (done) "Your capsule is sealed" else "Sealing your capsule" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(200.dp)) {
            val p = progress.value
            val w = size.width * 0.5f; val h = size.height * 0.9f
            val left = (size.width - w) / 2f; val top = (size.height - h) / 2f
            drawCircle(Brush.radialGradient(listOf(fm.glow.copy(alpha = 0.5f * p), Color.Transparent)), radius = size.minDimension * (0.45f + 0.35f * p))
            drawRoundRect(fm.accentA.copy(alpha = 0.9f), Offset(left, top + h * 0.35f), Size(w, h * 0.65f), CornerRadius(w / 2), style = Stroke(5f))
            // lid descends from above into place
            val lidOffset = (1f - p) * -h * 0.35f
            translate(top = lidOffset) { drawRoundRect(Brush.verticalGradient(listOf(fm.accentB, fm.accentA)), Offset(left, top), Size(w, h * 0.42f), CornerRadius(w / 2)) }
            drawLine(fm.accentB.copy(alpha = p), Offset(left, top + h * 0.38f), Offset(left + w, top + h * 0.38f), 4f)
        }
    }
}

// =============================================================== Detail

class DetailViewModel(private val c: AppContainer, val id: String) : ViewModel() {
    val detail: StateFlow<CapsuleDetail?> = c.capsules.observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val attachments = c.attachments.observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList<Attachment>())
    val reflections = c.reflections.observeFor(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList<Reflection>())
    var missing by mutableStateOf(false); private set
    init { viewModelScope.launch { if (c.capsules.get(id) == null) missing = true } }
    suspend fun delete() { c.scheduler.cancel(id); c.capsules.delete(id); runCatching { NextCapsuleWidgetUpdater.update(c.context) } }
}

@Composable
fun CapsuleDetailScreen(id: String, onBack: () -> Unit, onOpen: () -> Unit, onEdit: () -> Unit, onReflect: () -> Unit, onCompare: () -> Unit, onAi: () -> Unit, onBackup: () -> Unit) {
    val vm = containerViewModel(key = "detail-$id") { DetailViewModel(it, id) }
    val d by vm.detail.collectAsState()
    val atts by vm.attachments.collectAsState()
    val refl by vm.reflections.collectAsState()
    val now = rememberNow(10_000)
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    val container = LocalContainer.current

    Column(Modifier.fillMaxSize()) {
        TopBarBack("Capsule", onBack)
        val detail = d
        if (detail == null) { if (vm.missing) EmptyState("This capsule isn't here", "It may have been deleted.") else LoadingBox(); return@Column }
        val s = detail.summary
        val status = s.effectiveStatus(now)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (s.readability is Readability.Unreadable) "Locked letter" else s.title.ifBlank { "Untitled letter" }, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                StatusPill(status)
            }
            Muted("Written ${Fmt.longDate(s.createdAt)}")

            (s.readability as? Readability.Unreadable)?.let { u ->
                ErrorCard("This letter can't be read on this phone. ${friendlyCrypto(u.reason)} It has not been changed or deleted. If you have an encrypted backup, restoring it can bring the letter back.") {
                    SoftButton("Restore from a backup", onBackup)
                }
            }

            when {
                status == CapsuleStatus.SEALED && s.deliveryAtUtc != null -> {
                    val r = Countdown.remaining(now, s.deliveryAtUtc)
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CountdownRing(Countdown.progress(s.sealedAt ?: s.createdAt, s.deliveryAtUtc, now), if (r.days >= 1) "${r.days}" else "${r.hours}h ${r.minutes}m", if (r.days >= 1) (if (r.days == 1L) "day remaining" else "days remaining") else "remaining")
                    }
                    Text("Your future self is waiting.", style = MaterialTheme.typography.titleLarge, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                    DeliveryFacts(s)
                    if (r.days >= 1) Muted("${r.days} days, ${r.hours} hours and ${r.minutes} minutes to go.", Modifier.fillMaxWidth(), MaterialTheme.typography.bodyMedium)
                    Muted(if (s.allowEditing) "You allowed edits before delivery." else "Locked: this letter can't be edited until it is delivered.")
                    if (s.allowEditing) SoftButton("Edit letter", onEdit, Modifier.fillMaxWidth())
                }
                status == CapsuleStatus.READY_TO_OPEN -> {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CapsuleGlyph(Modifier.size(160.dp), 1f) }
                    Text("A message from your past is ready.", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    DeliveryFacts(s)
                    PrimaryButton("Open your capsule", onOpen, Modifier.fillMaxWidth(), enabled = s.readability is Readability.Readable)
                }
                status == CapsuleStatus.OPENED -> {
                    DeliveryFacts(s)
                    detail.content?.let { LetterReader(it) }
                    if (atts.isNotEmpty()) { SectionTitle("Memories"); AttachmentSection(atts, canRemove = false) }
                    SectionTitle("Your reflection")
                    if (refl.isEmpty()) {
                        Muted("How did things turn out? Reflecting is optional, and every question can be skipped.")
                        PrimaryButton("Reflect on this letter", onReflect, Modifier.fillMaxWidth())
                    } else {
                        val a = refl.first().answers
                        GlassCard(Modifier.fillMaxWidth()) {
                            listOf("Did your life turn out as expected?" to a.turnedOutAsExpected, "What changed?" to a.whatChanged, "What did you achieve?" to a.whatAchieved, "What surprised you?" to a.whatSurprised, "What would you tell your past self?" to a.messageToPastSelf)
                                .filter { it.second.isNotBlank() }.forEach { (q, ans) -> Muted(q, style = MaterialTheme.typography.labelMedium); Text(ans); Spacer(Modifier.height(8.dp)) }
                            if (a.isBlank) Muted("You saved this reflection without answers.")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { SoftButton("Edit reflection", onReflect, Modifier.weight(1f)); SoftButton("Past vs present", onCompare, Modifier.weight(1f)) }
                    }
                    ExportPdfButton(id)
                    SoftButton("Meet your future self (AI)", onAi, Modifier.fillMaxWidth())
                }
                status == CapsuleStatus.DRAFT -> {
                    Muted("This letter is still a draft.")
                    PrimaryButton("Continue writing", onEdit, Modifier.fillMaxWidth())
                    ExportPdfButton(id)
                }
            }
            if (status != CapsuleStatus.DRAFT || s.readability is Readability.Unreadable) {
                TextButton({ confirmDelete = true }) { Text("Delete this capsule…", color = MaterialTheme.colorScheme.error) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false }, title = { Text("Delete this capsule?") },
        text = { Text("The letter, its attachments and reflections will be permanently deleted from this phone. This can't be undone. Consider exporting an encrypted backup first.") },
        confirmButton = { TextButton({ confirmDelete = false; scope.launch { vm.delete(); onBack() } }) { Text("Delete forever") } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Keep") } },
    )
}

@Composable
fun DeliveryFacts(s: CapsuleSummary) {
    val delivery = s.deliveryAtUtc ?: return
    val zone = Fmt.zoneOf(s.originalTimezone)
    GlassCard(Modifier.fillMaxWidth()) {
        s.sealedAt?.let { SummaryRow("Sealed", Fmt.dateTime(it)) }
        SummaryRow("Delivery", Fmt.dateTime(delivery, zone))
        SummaryRow("Delivery timezone", zone.id)
        s.mood?.let { SummaryRow("Mood when written", it.label) }
        s.openedAt?.let { SummaryRow("Opened", Fmt.dateTime(it)) }
    }
}

@Composable
fun LetterReader(c: LetterContent) {
    GlassCard(Modifier.fillMaxWidth()) {
        if (c.body.isNotBlank()) MarkdownText(c.body, style = MaterialTheme.typography.bodyLarge.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Serif))
    }
    listOf("My goals then" to c.goals, "What I worried about" to c.worries, "What I was excited about" to c.excitement, "What I hoped would change" to c.hopeChange, "What I hoped would never change" to c.hopeStay, "Life stage" to c.lifeStage).filter { it.second.isNotBlank() }.forEach { (label, text) ->
        GlassCard(Modifier.fillMaxWidth()) { Muted(label, style = MaterialTheme.typography.labelMedium); Spacer(Modifier.height(4.dp)); Text(text) }
    }
    c.age?.let { Muted("Age when written: $it") }
}

// =============================================================== Open

sealed interface OpenUi {
    data object Waiting : OpenUi
    data object Opening : OpenUi
    data class Revealed(val detail: CapsuleDetail) : OpenUi
    data class NotYet(val at: Instant) : OpenUi
    data class Problem(val message: String) : OpenUi
}

class OpenViewModel(private val c: AppContainer, val id: String) : ViewModel() {
    var ui by mutableStateOf<OpenUi>(OpenUi.Waiting); private set
    var summary by mutableStateOf<CapsuleSummary?>(null); private set
    val attachments = c.attachments.observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList<Attachment>())
    var settings by mutableStateOf(Settings()); private set

    init {
        viewModelScope.launch {
            settings = c.settings.flow.first()
            val d = c.capsules.get(id)
            summary = d?.summary
            if (d == null) ui = OpenUi.Problem("This capsule isn't here.")
            else if (d.summary.status == CapsuleStatus.OPENED && d.content != null) ui = OpenUi.Revealed(d)
        }
    }

    /** The database open happens first and does not depend on the animation: a broken animation can't block the letter. */
    fun open(animate: Boolean) {
        viewModelScope.launch {
            if (animate) ui = OpenUi.Opening
            val started = System.currentTimeMillis()
            when (val r = c.capsules.open(id)) {
                is OpenOutcome.Opened -> {
                    if (animate) { val wait = 2600 - (System.currentTimeMillis() - started); if (wait > 0) delay(wait) }
                    ui = OpenUi.Revealed(r.detail)
                    runCatching { NextCapsuleWidgetUpdater.update(c.context) }
                }
                is OpenOutcome.NotYet -> ui = OpenUi.NotYet(r.deliveryAtUtc)
                is OpenOutcome.Unreadable -> ui = OpenUi.Problem("This letter can't be read on this phone. ${friendlyCrypto(r.reason)} It has not been changed.")
                OpenOutcome.NotFound -> ui = OpenUi.Problem("This capsule isn't here.")
            }
        }
    }

    /** Called if the animation itself throws: reveal anyway. */
    fun skipToReveal() { if (ui is OpenUi.Opening) open(animate = false) }
}

@Composable
fun OpenScreen(id: String, onClose: () -> Unit, onReflect: () -> Unit) {
    val vm = containerViewModel(key = "open-$id") { OpenViewModel(it, id) }
    val atts by vm.attachments.collectAsState()
    val context = LocalContext.current
    val haptics = rememberHaptics(vm.settings.hapticsEnabled)
    val screenReader = remember { context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true }
    val animate = !vm.settings.reduceMotion && !screenReader
    val now = rememberNow(5_000)
    val ui = vm.ui

    Column(Modifier.fillMaxSize()) {
        TopBarBack("Your capsule", onClose)
        when (ui) {
            OpenUi.Waiting, OpenUi.Opening -> {
                val s = vm.summary
                Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    OpeningCapsule(opening = ui == OpenUi.Opening, animate = animate, soundOn = vm.settings.soundEnabled, haptics = haptics, onFailure = vm::skipToReveal)
                    Spacer(Modifier.height(16.dp))
                    if (s != null) {
                        Text("A message from your past", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(6.dp))
                        Muted("Written ${Fmt.longDate(s.createdAt)}", Modifier.fillMaxWidth())
                        s.deliveryAtUtc?.let { Muted("Delivered ${Fmt.longDate(it, Fmt.zoneOf(s.originalTimezone))}", Modifier.fillMaxWidth()) }
                    }
                    Spacer(Modifier.height(24.dp))
                    if (ui == OpenUi.Waiting) PrimaryButton("Open", { vm.open(animate) }, enabled = s?.effectiveStatus(now) == CapsuleStatus.READY_TO_OPEN)
                    if (ui == OpenUi.Waiting && s != null && s.effectiveStatus(now) != CapsuleStatus.READY_TO_OPEN) Muted("Not yet. It opens ${s.deliveryAtUtc?.let { Fmt.dateTime(it, Fmt.zoneOf(s.originalTimezone)) }}.", Modifier.padding(top = 8.dp))
                    if (ui == OpenUi.Opening) TextButton({ vm.skipToReveal() }) { Text("Skip animation") }
                }
            }
            is OpenUi.NotYet -> Column(Modifier.padding(24.dp)) { EmptyState("Not yet", "This capsule opens on ${Fmt.dateTime(ui.at)}.") }
            is OpenUi.Problem -> Column(Modifier.padding(20.dp)) { ErrorCard(ui.message) }
            is OpenUi.Revealed -> {
                val d = ui.detail
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    AnimatedVisibility(true) {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text(d.summary.title.ifBlank { "Untitled letter" }, style = MaterialTheme.typography.headlineMedium)
                            DeliveryFacts(d.summary)
                            d.content?.let { LetterReader(it) }
                            if (atts.isNotEmpty()) { SectionTitle("Memories"); AttachmentSection(atts, canRemove = false) }
                            SectionTitle("How did it go?")
                            Muted("Reflect on how things turned out. Every question is optional.")
                            PrimaryButton("Reflect on this letter", onReflect, Modifier.fillMaxWidth())
                            SoftButton("Close", onClose, Modifier.fillMaxWidth())
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun OpeningCapsule(opening: Boolean, animate: Boolean, soundOn: Boolean, haptics: Haptics, onFailure: () -> Unit) {
    val fm = LocalFm.current
    val p = remember { Animatable(0f) }
    LaunchedEffect(opening) {
        if (opening && animate) {
            try {
                haptics.tick()
                if (soundOn) runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 35).startTone(ToneGenerator.TONE_PROP_ACK, 250) }
                p.animateTo(1f, tween(2200, easing = FastOutSlowInEasing))
                haptics.thump()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { onFailure() }
        }
    }
    val idle by rememberInfiniteTransition(label = "idle").animateFloat(0f, 1f, infiniteRepeatable(tween(2400), RepeatMode.Reverse), label = "i")
    Canvas(Modifier.size(220.dp).semantics { contentDescription = if (opening) "The capsule is opening" else "A sealed capsule, ready to open" }) {
        val t = p.value
        val w = size.width * 0.5f; val h = size.height * 0.88f
        val left = (size.width - w) / 2f; val top = (size.height - h) / 2f
        drawCircle(Brush.radialGradient(listOf(fm.glow.copy(alpha = (0.25f + 0.2f * idle + 0.5f * t).coerceAtMost(0.9f)), Color.Transparent)), radius = size.minDimension * (0.45f + 0.5f * t))
        // base
        drawRoundRect(fm.glassBorder.copy(alpha = 0.9f), Offset(left, top + h * 0.4f), Size(w, h * 0.6f), CornerRadius(w / 2), style = Stroke(5f))
        drawRoundRect(Brush.verticalGradient(listOf(fm.accentB.copy(alpha = 0.25f * (1 - t) + 0.05f), fm.accentA.copy(alpha = 0.35f))), Offset(left, top + h * 0.4f), Size(w, h * 0.6f), CornerRadius(w / 2))
        // lid lifts and tilts
        translate(top = -t * h * 0.28f, left = t * w * 0.35f) {
            rotate(degrees = t * 28f, pivot = Offset(left + w, top + h * 0.2f)) {
                drawRoundRect(Brush.verticalGradient(listOf(fm.accentB, fm.accentA)), Offset(left, top), Size(w, h * 0.42f), CornerRadius(w / 2))
            }
        }
        // light rising out
        if (t > 0.2f) drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f * t), Color.Transparent), startY = top, endY = top + h * 0.5f), Offset(left + w * 0.15f, top - h * 0.1f), Size(w * 0.7f, h * 0.55f))
    }
}
