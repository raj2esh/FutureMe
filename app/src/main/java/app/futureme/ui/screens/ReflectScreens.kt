package app.futureme.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import app.futureme.data.repo.Timeline
import app.futureme.domain.*
import app.futureme.ui.TopBarBack
import app.futureme.ui.components.*
import app.futureme.ui.containerViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

// =============================================================== Reflect form

class ReflectViewModel(private val c: AppContainer, val capsuleId: String) : ViewModel() {
    var loaded by mutableStateOf(false); private set
    var title by mutableStateOf(""); private set
    var original by mutableStateOf<LetterContent?>(null); private set
    var expected by mutableStateOf(""); var changed by mutableStateOf(""); var achieved by mutableStateOf("")
    var surprised by mutableStateOf(""); var toPast by mutableStateOf("")
    var mood by mutableStateOf<Mood?>(null); var stage by mutableStateOf("")
    var goalsNow by mutableStateOf(""); var worriesNow by mutableStateOf("")
    val marks = mutableStateMapOf<String, GoalMark>()
    private var existing: Reflection? = null
    private var interpretation = ""
    var saving by mutableStateOf(false); private set

    init {
        viewModelScope.launch {
            val d = c.capsules.get(capsuleId)
            title = d?.summary?.title.orEmpty(); original = d?.content
            existing = c.reflections.observeFor(capsuleId).first().firstOrNull()?.takeIf { it.readable }
            existing?.answers?.let { a ->
                expected = a.turnedOutAsExpected; changed = a.whatChanged; achieved = a.whatAchieved; surprised = a.whatSurprised; toPast = a.messageToPastSelf
                mood = a.currentMood; stage = a.currentLifeStage; goalsNow = a.goalsNow; worriesNow = a.worriesNow; marks.putAll(a.goalMarks); interpretation = a.interpretation
            }
            loaded = true
        }
    }

    fun save(onDone: () -> Unit) {
        saving = true
        viewModelScope.launch {
            c.reflections.save(capsuleId, ReflectionAnswers(expected.trim(), changed.trim(), achieved.trim(), surprised.trim(), toPast.trim(), mood, stage.trim(), goalsNow.trim(), worriesNow.trim(), interpretation, marks.toMap()), existing?.id)
            saving = false; onDone()
        }
    }
}

fun goalLines(goals: String): List<String> = goals.lines().map { it.trim().removePrefix("-").removePrefix("•").trim() }.filter { it.isNotEmpty() }

@Composable
fun ReflectScreen(capsuleId: String, onBack: () -> Unit) {
    val vm = containerViewModel(key = "reflect-$capsuleId") { ReflectViewModel(it, capsuleId) }
    Column(Modifier.fillMaxSize()) {
        TopBarBack("Reflection", onBack)
        if (!vm.loaded) { LoadingBox(); return@Column }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(vm.title.ifBlank { "Your letter" }, style = MaterialTheme.typography.headlineSmall)
            Muted("There are no right answers. Skip anything you'd rather not answer.")
            Question("Did your life turn out as expected?", vm.expected) { vm.expected = it }
            Question("What changed?", vm.changed) { vm.changed = it }
            Question("What did you achieve?", vm.achieved) { vm.achieved = it }
            Question("What surprised you?", vm.surprised) { vm.surprised = it }
            Question("What would you tell your past self?", vm.toPast) { vm.toPast = it }
            SectionTitle("Where you are now")
            Muted("How are you feeling today?", style = MaterialTheme.typography.labelMedium)
            MoodChips(vm.mood) { vm.mood = it }
            OutlinedTextField(vm.stage, { vm.stage = it.take(80) }, Modifier.fillMaxWidth(), label = { Text("Life stage now") }, singleLine = true)
            val goals = vm.original?.let { goalLines(it.goals) }.orEmpty()
            if (goals.isNotEmpty()) {
                SectionTitle("Your goals from back then")
                Muted("Mark them however feels true. Changing your mind is part of growing.", style = MaterialTheme.typography.labelMedium)
                goals.forEach { g ->
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text(g, style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GoalMark.values().forEach { m -> FilterChip(vm.marks[g] == m, { if (vm.marks[g] == m) vm.marks.remove(g) else vm.marks[g] = m }, label = { Text(m.label) }) }
                        }
                    }
                }
            }
            OutlinedTextField(vm.goalsNow, { vm.goalsNow = it.take(4000) }, Modifier.fillMaxWidth(), label = { Text("My goals now") }, minLines = 2)
            OutlinedTextField(vm.worriesNow, { vm.worriesNow = it.take(4000) }, Modifier.fillMaxWidth(), label = { Text("How my worries turned out") }, minLines = 2)
            PrimaryButton("Save reflection", { vm.save(onBack) }, Modifier.fillMaxWidth(), enabled = !vm.saving)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Question(q: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, { onChange(it.take(4000)) }, Modifier.fillMaxWidth(), label = { Text(q) }, minLines = 2, supportingText = { Text("Optional") })
}

// =============================================================== Compare

class CompareViewModel(private val c: AppContainer, val capsuleId: String) : ViewModel() {
    var detail by mutableStateOf<CapsuleDetail?>(null); private set
    var reflection by mutableStateOf<Reflection?>(null); private set
    var interpretation by mutableStateOf("")
    var loaded by mutableStateOf(false); private set
    var saved by mutableStateOf(false); private set

    init {
        viewModelScope.launch {
            detail = c.capsules.get(capsuleId)
            reflection = c.reflections.observeFor(capsuleId).first().firstOrNull()?.takeIf { it.readable }
            interpretation = reflection?.answers?.interpretation.orEmpty()
            loaded = true
        }
    }

    fun saveInterpretation() {
        viewModelScope.launch {
            val a = (reflection?.answers ?: ReflectionAnswers()).copy(interpretation = interpretation.trim())
            val id = c.reflections.save(capsuleId, a, reflection?.id)
            reflection = Reflection(id, capsuleId, reflection?.createdAt ?: c.clock.instant(), a); saved = true
        }
    }
}

@Composable
fun CompareScreen(capsuleId: String, onBack: () -> Unit, onReflect: (String) -> Unit) {
    val vm = containerViewModel(key = "compare-$capsuleId") { CompareViewModel(it, capsuleId) }
    Column(Modifier.fillMaxSize()) {
        TopBarBack("Past vs present", onBack)
        if (!vm.loaded) { LoadingBox(); return@Column }
        val d = vm.detail
        val content = d?.content
        if (d == null || content == null) { Column(Modifier.padding(20.dp)) { ErrorCard("This letter can't be read, so it can't be compared.") }; return@Column }
        val r = vm.reflection?.answers
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(d.summary.title.ifBlank { "Your letter" }, style = MaterialTheme.typography.headlineSmall)
            Muted("A side-by-side look at who you were and who you are. There is no score and no verdict. Only you decide what it means.")

            // timeline
            val s = d.summary
            GlassCard(Modifier.fillMaxWidth()) {
                TimelineDot("Written", Fmt.date(s.createdAt))
                s.sealedAt?.let { TimelineDot("Sealed", Fmt.date(it)) }
                s.deliveryAtUtc?.let { TimelineDot("Delivered", Fmt.date(it, Fmt.zoneOf(s.originalTimezone))) }
                s.openedAt?.let { TimelineDot("Opened", Fmt.date(it)) }
                vm.reflection?.let { TimelineDot("Reflected", Fmt.date(it.createdAt)) }
            }
            if (vm.reflection == null) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("You haven't reflected on this letter yet.", style = MaterialTheme.typography.titleMedium)
                    Muted("Add a short reflection to see your then-and-now side by side.")
                    Spacer(Modifier.height(8.dp)); PrimaryButton("Reflect now", { onReflect(capsuleId) })
                }
            }

            CompareRow("Mood", content.mood?.label, r?.currentMood?.label)
            CompareRow("Life stage", content.lifeStage.ifBlank { null }, r?.currentLifeStage?.ifBlank { null })

            val goals = goalLines(content.goals)
            if (goals.isNotEmpty()) {
                SectionTitle("Goals")
                goals.forEach { g ->
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text(g, style = MaterialTheme.typography.titleMedium)
                        Muted(r?.goalMarks?.get(g)?.label ?: "You haven't marked this one", style = MaterialTheme.typography.labelMedium)
                    }
                }
                CompareRow("Goals now", null, r?.goalsNow?.ifBlank { null }, thenLabel = "")
            }
            CompareRow("Worries", content.worries.ifBlank { null }, r?.worriesNow?.ifBlank { null }, thenLabel = "Then", nowLabel = "How it turned out")
            CompareRow("Expectations", listOf(content.hopeChange, content.hopeStay).filter { it.isNotBlank() }.joinToString("\n").ifBlank { null }, listOf(r?.turnedOutAsExpected.orEmpty(), r?.whatChanged.orEmpty()).filter { it.isNotBlank() }.joinToString("\n").ifBlank { null }, thenLabel = "What I hoped", nowLabel = "What happened")
            r?.whatAchieved?.takeIf { it.isNotBlank() }?.let { CompareRow("Achievements", content.excitement.ifBlank { null }, it, thenLabel = "What excited me", nowLabel = "What I achieved") }

            SectionTitle("In your own words")
            OutlinedTextField(vm.interpretation, { vm.interpretation = it.take(4000) }, Modifier.fillMaxWidth(), label = { Text("What does this comparison mean to you?") }, minLines = 3)
            SoftButton(if (vm.saved) "Saved" else "Save", vm::saveInterpretation, enabled = vm.interpretation.isNotBlank())

            GlassCard(Modifier.fillMaxWidth()) {
                Text("AI reflection summary", style = MaterialTheme.typography.titleMedium)
                Muted("AI features are not connected yet. Nothing from your letters is sent anywhere, and this comparison works fully without AI.")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun TimelineDot(label: String, date: String) {
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(app.futureme.ui.theme.LocalFm.current.accentA, androidx.compose.foundation.shape.CircleShape))
        Spacer(Modifier.width(12.dp))
        Text(label, Modifier.width(88.dp), style = MaterialTheme.typography.titleMedium)
        Muted(date)
    }
}

@Composable
private fun CompareRow(title: String, then: String?, now: String?, thenLabel: String = "Then", nowLabel: String = "Now") {
    if (then == null && now == null) return
    GlassCard(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (thenLabel.isNotEmpty()) Column(Modifier.weight(1f)) { Muted(thenLabel, style = MaterialTheme.typography.labelMedium); Text(then ?: "—") }
            Column(Modifier.weight(1f)) { Muted(nowLabel, style = MaterialTheme.typography.labelMedium); Text(now ?: "—") }
        }
    }
}

// =============================================================== Reflections tab

class ReflectionsViewModel(c: AppContainer) : ViewModel() {
    val capsules = c.capsules.observeSummaries().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val reflections = c.reflections.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

@Composable
fun ReflectionsScreen(onCapsule: (String) -> Unit, onReflect: (String) -> Unit, onCompare: (String) -> Unit, onTimeline: () -> Unit) {
    val vm = containerViewModel { ReflectionsViewModel(it) }
    val caps by vm.capsules.collectAsState(); val refl by vm.reflections.collectAsState()
    val now = rememberNow()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp)) {
        Text("Reflections", style = MaterialTheme.typography.displaySmall, modifier = Modifier.padding(top = 20.dp))
        TabRow(tab, containerColor = androidx.compose.ui.graphics.Color.Transparent) {
            listOf("Reflections", "Goals", "Timeline").forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t, maxLines = 1) }) }
        }
        val cs = caps; val rs = refl
        if (cs == null || rs == null) { LoadingBox(); return@Column }
        val opened = cs.filter { it.status == CapsuleStatus.OPENED }
        val byId = cs.associateBy { it.id }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 16.dp)) {
            when (tab) {
                0 -> {
                    val waiting = opened.filter { o -> rs.none { it.capsuleId == o.id } }
                    if (opened.isEmpty() && rs.isEmpty()) item { EmptyState("Nothing to reflect on yet", "When a letter from your past is delivered and opened, you can reflect on how things turned out here.") }
                    if (waiting.isNotEmpty()) {
                        item { SectionTitle("Waiting for your thoughts") }
                        items(waiting, key = { "w" + it.id }) { c ->
                            GlassCard(Modifier.fillMaxWidth(), onClick = { onReflect(c.id) }) { Text(c.title.ifBlank { "Untitled letter" }, style = MaterialTheme.typography.titleMedium); Muted("Opened ${Fmt.date(c.openedAt ?: c.createdAt)}. Tap to reflect (optional).") }
                        }
                    }
                    if (rs.isNotEmpty()) {
                        item { SectionTitle("Reflection history") }
                        items(rs, key = { it.id }) { r ->
                            val c = byId[r.capsuleId]
                            GlassCard(Modifier.fillMaxWidth(), onClick = { onCompare(r.capsuleId) }) {
                                Text(c?.title?.ifBlank { null } ?: "Untitled letter", style = MaterialTheme.typography.titleMedium)
                                Muted(Fmt.date(r.createdAt), style = MaterialTheme.typography.labelMedium)
                                val snippet = listOf(r.answers.whatChanged, r.answers.whatAchieved, r.answers.messageToPastSelf).firstOrNull { it.isNotBlank() }
                                if (!r.readable) Text("This reflection can't be read on this phone.", color = MaterialTheme.colorScheme.error)
                                else if (snippet != null) Text(snippet, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Muted("Tap for past vs present", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
                1 -> {
                    val marks = rs.flatMap { it.answers.goalMarks.values }
                    item {
                        SectionTitle("Goal tracking")
                        GlassCard(Modifier.fillMaxWidth()) {
                            if (marks.isEmpty()) Muted("When you reflect on a letter you can mark the goals you set back then. They're shown here as a gentle picture of your journey, never a score.")
                            else GoalMark.values().forEach { m -> Row(Modifier.padding(vertical = 2.dp)) { Text(m.label, Modifier.weight(1f)); Text("${marks.count { it == m }}") } }
                        }
                    }
                    item { SectionTitle("Mood then and now") }
                    val pairs = rs.mapNotNull { r -> byId[r.capsuleId]?.let { c -> Triple(c, r, c.mood) } }.filter { it.third != null || it.second.answers.currentMood != null }
                    if (pairs.isEmpty()) item { Muted("Mood comparisons appear after you reflect on a letter.") }
                    else items(pairs, key = { it.second.id }) { (c, r, then) ->
                        GlassCard(Modifier.fillMaxWidth(), onClick = { onCompare(c.id) }) {
                            Text(c.title.ifBlank { "Untitled letter" }, style = MaterialTheme.typography.titleMedium)
                            Row { Muted("Then: ${then?.label ?: "—"}", Modifier.weight(1f)); Muted("Now: ${r.answers.currentMood?.label ?: "—"}", Modifier.weight(1f)) }
                        }
                    }
                }
                else -> {
                    val ev = Timeline.build(cs, rs, now)
                    if (ev.isEmpty()) item { EmptyState("Your timeline is empty", "Created, sealed, delivered and opened capsules will appear here.") }
                    else items(ev, key = { it.kind.name + it.capsuleId + it.at }) { TimelineRow(it, onCapsule) }
                }
            }
        }
    }
}

@Composable
fun TimelineScreen(onBack: () -> Unit, onCapsule: (String) -> Unit) {
    val vm = containerViewModel { ReflectionsViewModel(it) }
    val caps by vm.capsules.collectAsState(); val refl by vm.reflections.collectAsState()
    val now = rememberNow()
    Column(Modifier.fillMaxSize()) {
        TopBarBack("Life timeline", onBack)
        val cs = caps; val rs = refl
        if (cs == null || rs == null) { LoadingBox(); return@Column }
        val ev = Timeline.build(cs, rs, now)
        if (ev.isEmpty()) EmptyState("Your timeline is empty", "Created, sealed, delivered and opened capsules will appear here.")
        else LazyColumn(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
            items(ev, key = { it.kind.name + it.capsuleId + it.at }) { TimelineRow(it, onCapsule) }
        }
    }
}

// =============================================================== Thoughts

class ThoughtsViewModel(private val c: AppContainer) : ViewModel() {
    val thoughts = c.thoughts.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    fun save(t: String) = viewModelScope.launch { c.thoughts.saveToday(t) }
    fun delete(id: String) = viewModelScope.launch { c.thoughts.delete(id) }
    fun today() = c.thoughts.today()
}

@Composable
fun ThoughtsScreen(onBack: () -> Unit) {
    val vm = containerViewModel { ThoughtsViewModel(it) }
    val list by vm.thoughts.collectAsState()
    val t = list
    var text by rememberSaveable { mutableStateOf("") }
    val state = rememberLazyListState()
    LaunchedEffect(t?.size) { if (t != null && t.isNotEmpty()) state.scrollToItem(t.size - 1) }
    Column(Modifier.fillMaxSize().imePadding()) {
        TopBarBack("Daily thoughts", onBack)
        if (t == null) { LoadingBox(); return@Column }
        val today = vm.today()
        LaunchedEffect(t.firstOrNull { it.dayEpoch == today }?.text) { t.firstOrNull { it.dayEpoch == today }?.let { if (text.isEmpty()) text = it.text } }
        if (t.isEmpty()) Box(Modifier.weight(1f)) { EmptyState("No thoughts yet", "Write one sentence a day. Over time they become a quiet diary of who you were.") }
        else LazyColumn(Modifier.weight(1f).padding(horizontal = 20.dp), state = state, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
            items(t, key = { it.id }) { th ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Muted(Fmt.longDate(th.createdAt), style = MaterialTheme.typography.labelMedium)
                    Text(th.text)
                    TextButton({ vm.delete(th.id) }) { Text("Delete") }
                }
            }
        }
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Muted(Prompts.dailyFor(today))
            OutlinedTextField(text, { if (it.length <= 280) text = it }, Modifier.fillMaxWidth(), label = { Text("Today's sentence") }, supportingText = { Text("${text.length}/280") })
            PrimaryButton("Save for today", { vm.save(text) }, Modifier.fillMaxWidth(), enabled = text.isNotBlank())
        }
    }
}
