package app.futureme.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.futureme.AppContainer
import app.futureme.core.time.Countdown
import app.futureme.data.repo.Timeline
import app.futureme.domain.*
import app.futureme.ui.CapsuleActions
import app.futureme.ui.components.*
import app.futureme.ui.containerViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate

data class HomeState(
    val name: String, val capsules: List<CapsuleSummary>, val reflections: List<Reflection>,
    val todayThought: String?, val epochDay: Long,
)

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    val state: StateFlow<HomeState?> = combine(
        c.capsules.observeSummaries(), c.reflections.observeAll(), c.profile.observeName(), c.thoughts.observeAll(),
    ) { caps, refl, name, thoughts ->
        val day = c.thoughts.today()
        HomeState(name, caps, refl, thoughts.firstOrNull { it.dayEpoch == day }?.text, day)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun write(onId: (String) -> Unit) = viewModelScope.launch { onId(CapsuleActions.startDraft(c)) }
    fun saveThought(text: String) = viewModelScope.launch { c.thoughts.saveToday(text) }
}

@Composable
fun HomeScreen(onWrite: (String) -> Unit, onCapsule: (String) -> Unit, onOpen: (String) -> Unit, onTimeline: () -> Unit, onThoughts: () -> Unit, onAi: () -> Unit) {
    val vm = containerViewModel { HomeViewModel(it) }
    val s by vm.state.collectAsState()
    val now = rememberNow()
    val st = s
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Muted(if (st?.name.isNullOrBlank()) "Hello, dreamer." else "Hello, ${st!!.name}.", style = MaterialTheme.typography.titleMedium)
                Text("Your future is being written today.", style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(8.dp))
                PrimaryButton("Write to Future Me", { vm.write(onWrite) }, Modifier.fillMaxWidth())
            }
        }
        if (st == null) { item { LoadingBox() }; return@LazyColumn }

        val ready = st.capsules.filter { it.effectiveStatus(now) == CapsuleStatus.READY_TO_OPEN }
        val sealed = st.capsules.filter { it.effectiveStatus(now) == CapsuleStatus.SEALED }.sortedBy { it.deliveryAtUtc }
        val drafts = st.capsules.filter { it.status == CapsuleStatus.DRAFT && !it.isBlankDraft }

        items(ready, key = { "r" + it.id }) { c ->
            GlassCard(Modifier.fillMaxWidth(), onClick = { onOpen(c.id) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    CapsuleGlyph(Modifier.size(56.dp), 1f)
                    Column {
                        Text("Your future self is waiting", style = MaterialTheme.typography.titleLarge)
                        Muted("A letter from ${Fmt.date(c.createdAt)} is ready to open.")
                    }
                }
            }
        }

        val next = sealed.firstOrNull()
        if (next != null && next.deliveryAtUtc != null) {
            item {
                GlassCard(Modifier.fillMaxWidth(), onClick = { onCapsule(next.id) }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        val r = Countdown.remaining(now, next.deliveryAtUtc)
                        CountdownRing(Countdown.progress(next.sealedAt ?: next.createdAt, next.deliveryAtUtc, now), if (r.days >= 1) "${r.days}" else "${r.hours}h ${r.minutes}m", if (r.days >= 1) (if (r.days == 1L) "day to go" else "days to go") else "to go", size = 112.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Muted("Next delivery", style = MaterialTheme.typography.labelMedium)
                            Text(next.title.ifBlank { "Untitled letter" }, style = MaterialTheme.typography.titleLarge, maxLines = 2)
                            Muted(Fmt.dateTime(next.deliveryAtUtc, Fmt.zoneOf(next.originalTimezone)))
                        }
                    }
                }
            }
        }

        if (sealed.isNotEmpty()) {
            item { SectionTitle("Active capsules") }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(sealed, key = { it.id }) { c ->
                        GlassCard(Modifier.width(220.dp), onClick = { onCapsule(c.id) }) {
                            CapsuleGlyph(Modifier.size(44.dp), Countdown.progress(c.sealedAt ?: c.createdAt, c.deliveryAtUtc ?: now, now))
                            Spacer(Modifier.height(8.dp))
                            Text(c.title.ifBlank { "Untitled letter" }, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            Muted(c.deliveryAtUtc?.let { Fmt.countdown(now, it) } ?: "", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        if (drafts.isNotEmpty() || st.capsules.isNotEmpty()) {
            val recent = st.capsules.filter { !it.isBlankDraft }.take(3)
            if (recent.isNotEmpty()) {
                item { SectionTitle("Recently written") }
                items(recent, key = { "c" + it.id }) { c -> CapsuleCard(c, now, onClick = { onCapsule(c.id) }) }
            }
        } else {
            item { EmptyState("Nothing written yet", "Your first letter is waiting to be written. It only takes a few minutes, and future you will be glad.") }
        }

        item {
            SectionTitle("Daily reflection")
            DailyThoughtCard(st.epochDay, st.todayThought, onSave = vm::saveThought, onSeeAll = onThoughts)
        }

        item {
            GlassCard(Modifier.fillMaxWidth(), onClick = onAi) {
                Text("Meet your future self", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Muted("AI features are not connected yet.")
                Muted("When a provider is connected you will be able to explore three possible futures and read a fictional letter from your future self. This is optional and always off until you choose.", style = MaterialTheme.typography.labelMedium)
            }
        }

        val events = Timeline.build(st.capsules, st.reflections, now).take(3)
        if (events.isNotEmpty()) {
            item { SectionTitle("Memory timeline", action = "See all", onAction = onTimeline) }
            items(events, key = { it.kind.name + it.capsuleId + it.at }) { TimelineRow(it, onCapsule) }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
fun DailyThoughtCard(epochDay: Long, saved: String?, onSave: (String) -> Unit, onSeeAll: () -> Unit) {
    var text by rememberSaveable(saved) { mutableStateOf(saved.orEmpty()) }
    GlassCard(Modifier.fillMaxWidth()) {
        Muted(Prompts.dailyFor(epochDay), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            text, { if (it.length <= 280) text = it }, Modifier.fillMaxWidth(), label = { Text("One sentence for your future self") },
            supportingText = { Text("${text.length}/280") }, minLines = 1, maxLines = 3,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            SoftButton(if (saved == null) "Save today's thought" else "Update", { onSave(text) }, enabled = text.isNotBlank() && text.trim() != saved)
            TextButton(onSeeAll) { Text("All thoughts") }
        }
    }
}

@Composable
fun TimelineRow(e: TimelineEvent, onClick: (String) -> Unit) {
    val label = when (e.kind) {
        TimelineKind.CREATED -> "Started writing"; TimelineKind.SEALED -> "Sealed"; TimelineKind.DELIVERED -> "Delivered"
        TimelineKind.OPENED -> "Opened"; TimelineKind.REFLECTED -> "Reflected on"
    }
    GlassCard(Modifier.fillMaxWidth(), onClick = { onClick(e.capsuleId) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("$label “${e.title}”", style = MaterialTheme.typography.titleMedium, maxLines = 2)
                Muted(Fmt.dateTime(e.at), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

// ---------------------------------------------------------------- Write tab

class WriteViewModel(private val c: AppContainer) : ViewModel() {
    val drafts: StateFlow<List<CapsuleSummary>?> = c.capsules.observeSummaries().map { l -> l.filter { it.status == CapsuleStatus.DRAFT && !it.isBlankDraft } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    fun start(kind: CapsuleKind, onId: (String) -> Unit) = viewModelScope.launch { onId(CapsuleActions.startDraft(c, kind)) }
}

@Composable
fun WriteScreen(onEdit: (String) -> Unit, onThoughts: () -> Unit) {
    val vm = containerViewModel { WriteViewModel(it) }
    val drafts by vm.drafts.collectAsState()
    val now = rememberNow()
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text("Write", style = MaterialTheme.typography.displaySmall)
            Muted("Say what you would want to hear from yourself, years from now.")
        }
        item {
            PrimaryButton("Start a new letter", { vm.start(CapsuleKind.GENERAL, onEdit) }, Modifier.fillMaxWidth())
        }
        item { SectionTitle("Start from a template") }
        items(Templates.all.drop(1), key = { it.kind.name }) { t ->
            GlassCard(Modifier.fillMaxWidth(), onClick = { vm.start(t.kind, onEdit) }) {
                Text(t.label, style = MaterialTheme.typography.titleMedium)
                Muted(t.blurb)
            }
        }
        item {
            SectionTitle("Need a spark?")
            GlassCard(Modifier.fillMaxWidth()) {
                Prompts.all.forEach { Muted("•  $it", Modifier.padding(vertical = 2.dp)) }
                Spacer(Modifier.height(6.dp))
                Muted("These appear as tappable prompts inside the editor.", style = MaterialTheme.typography.labelMedium)
            }
        }
        item { SoftButton("Write today's one-sentence thought", onThoughts, Modifier.fillMaxWidth()) }
        item { SectionTitle("Your drafts") }
        when (val d = drafts) {
            null -> item { LoadingBox() }
            else -> if (d.isEmpty()) item { Muted("No drafts. Anything you start is saved automatically and will appear here.") } else items(d, key = { it.id }) { CapsuleCard(it, now, { onEdit(it.id) }) }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}
