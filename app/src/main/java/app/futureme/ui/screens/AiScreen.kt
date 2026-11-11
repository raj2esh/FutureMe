package app.futureme.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.futureme.AppContainer
import app.futureme.data.prefs.Settings
import app.futureme.domain.*
import app.futureme.domain.ai.*
import app.futureme.ui.TopBarBack
import app.futureme.ui.components.*
import app.futureme.ui.containerViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

sealed interface AiUi {
    data object Idle : AiUi
    data object Working : AiUi
    data class Scenarios(val o: Scenario, val r: Scenario, val u: Scenario, val provider: String, val pv: String) : AiUi
    data class Letter(val text: String, val tone: Tone, val provider: String, val pv: String) : AiUi
    data class Message(val text: String) : AiUi
}

class AiViewModel(private val c: AppContainer, val capsuleId: String?) : ViewModel() {
    val settings: StateFlow<Settings> = c.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val letters = c.aiRepo.observeLetters().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val predictions = c.aiRepo.observePredictions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    var content by mutableStateOf<LetterContent?>(null); private set
    var ui by mutableStateOf<AiUi>(AiUi.Idle); private set
    var tone by mutableStateOf(Tone.ENCOURAGING)
    val configured get() = c.aiProvider.isConfigured()
    val providerName get() = c.aiProvider.displayName

    init { viewModelScope.launch { capsuleId?.let { content = c.capsules.get(it)?.content } } }

    fun setEnabled(on: Boolean) = viewModelScope.launch { c.settings.setAiEnabled(on) }
    fun setConsent(on: Boolean) = viewModelScope.launch { c.settings.setAiConsent(on) }

    private fun gate() = AiGate(settings.value.aiEnabled, settings.value.aiSendConsent)

    private fun <T> explain(o: AiOutcome<T>): String = when (o) {
        AiOutcome.NotConnected -> "AI features are not connected yet."
        AiOutcome.Disabled -> "AI features are turned off. You can turn them on below."
        AiOutcome.NoConsent -> "Choose what to share and confirm first."
        is AiOutcome.RateLimited -> "Please wait ${o.retryAfterSeconds} seconds and try again."
        is AiOutcome.Failed -> o.message
        AiOutcome.Crisis -> "It sounds like things may be heavy right now. Instead of a story, please consider talking to someone you trust or a local support line. You're not alone."
        is AiOutcome.Success -> ""
    }

    fun scenarios(share: AiShare) {
        val letter = content ?: return
        ui = AiUi.Working
        viewModelScope.launch {
            val req = PromptTemplates.scenarios(share.apply(letter))
            ui = when (val o = c.aiService.run(gate(), share, req) { AiResponseParser.scenarios(it) }) {
                is AiOutcome.Success -> AiUi.Scenarios(o.value.first, o.value.second, o.value.third, o.providerId, o.promptVersion)
                else -> AiUi.Message(explain(o))
            }
        }
    }

    fun letter(share: AiShare) {
        val letter = content ?: return
        ui = AiUi.Working
        viewModelScope.launch {
            val req = PromptTemplates.futureLetter(share.apply(letter), tone)
            ui = when (val o = c.aiService.run(gate(), share, req) { AiResponseParser.letter(it) }) {
                is AiOutcome.Success -> AiUi.Letter(o.value, tone, o.providerId, o.promptVersion)
                else -> AiUi.Message(explain(o))
            }
        }
    }

    fun saveScenarios(s: AiUi.Scenarios) = viewModelScope.launch { capsuleId?.let { c.aiRepo.savePrediction(it, s.o, s.r, s.u, s.provider, s.pv); ui = AiUi.Message("Saved separately from your letter.") } }
    fun saveLetter(text: String, l: AiUi.Letter) = viewModelScope.launch { capsuleId?.let { c.aiRepo.saveLetter(it, l.tone, text, l.provider, l.pv); ui = AiUi.Message("Saved separately from your letter.") } }
    fun deleteLetter(id: String) = viewModelScope.launch { c.aiRepo.deleteLetter(id) }
    fun deletePrediction(id: String) = viewModelScope.launch { c.aiRepo.deletePrediction(id) }
    fun reset() { ui = AiUi.Idle }
}

@Composable
fun AiScreen(capsuleId: String?, onBack: () -> Unit) {
    val vm = containerViewModel(key = "ai-$capsuleId") { AiViewModel(it, capsuleId) }
    val s by vm.settings.collectAsState()
    val letters by vm.letters.collectAsState()
    val preds by vm.predictions.collectAsState()
    val context = LocalContext.current
    var consentFor by remember { mutableStateOf<String?>(null) } // "scenarios" | "letter"
    val connected = vm.configured

    Column(Modifier.fillMaxSize()) {
        TopBarBack("Meet your future self", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            GlassCard(Modifier.fillMaxWidth()) {
                Text(if (connected) "Provider: ${vm.providerName}" else "AI features are not connected yet.", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Muted(if (connected) "Nothing is sent unless you turn AI on and confirm what to share each time." else "This app has no AI provider and no internet access, so nothing you write ever leaves your phone. Everything else in Future Me works fully without AI.")
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Enable AI features", style = MaterialTheme.typography.titleMedium); Muted("Off by default. Letters are never sent without your explicit confirmation.", style = MaterialTheme.typography.labelMedium) }
                    Switch(s.aiEnabled, { vm.setEnabled(it) })
                }
            }

            GlassCard(Modifier.fillMaxWidth()) {
                Text("Three possible futures", style = MaterialTheme.typography.titleLarge)
                Muted("When connected, you can explore an optimistic, a realistic and an unexpected future, each with a short story, possible achievements and challenges, helpful habits and advice for today.")
                Muted("These are imaginative scenarios for reflection and entertainment, not predictions or guarantees.", Modifier.padding(top = 6.dp), MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(8.dp))
                SoftButton(if (connected && s.aiEnabled) "Explore my futures" else if (!connected) "Not available: no AI provider connected" else "Turn on AI above to use this", { consentFor = "scenarios" }, Modifier.fillMaxWidth(), enabled = connected && s.aiEnabled && capsuleId != null)
                if (capsuleId == null && connected) Muted("Open a letter first, then choose this option from it.", style = MaterialTheme.typography.labelMedium)
            }

            GlassCard(Modifier.fillMaxWidth()) {
                Text("A letter from my future self", style = MaterialTheme.typography.titleLarge)
                Muted("A fictional AI-generated letter. It is not a real message from the future.")
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Tone.values().forEach { t -> FilterChip(vm.tone == t, { vm.tone = t }, label = { Text(t.label) }) } }
                Spacer(Modifier.height(8.dp))
                SoftButton(if (connected && s.aiEnabled) "Write the letter" else if (!connected) "Not available: no AI provider connected" else "Turn on AI above to use this", { consentFor = "letter" }, Modifier.fillMaxWidth(), enabled = connected && s.aiEnabled && capsuleId != null)
            }

            when (val u = vm.ui) {
                AiUi.Idle -> {}
                AiUi.Working -> LoadingBox()
                is AiUi.Message -> ErrorCard(u.text)
                is AiUi.Scenarios -> {
                    DisclaimerCard()
                    listOf("Optimistic future" to u.o, "Realistic future" to u.r, "Unexpected future" to u.u).forEach { (t, sc) -> ScenarioCard(t, sc) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { SoftButton("Save", { vm.saveScenarios(u) }, Modifier.weight(1f)); SoftButton("Regenerate", { consentFor = "scenarios" }, Modifier.weight(1f)) }
                }
                is AiUi.Letter -> {
                    var text by remember(u.text) { mutableStateOf(u.text) }
                    DisclaimerCard()
                    Muted("Fictional AI-generated letter", style = MaterialTheme.typography.labelMedium)
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 6, label = { Text("Edit if you like") })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SoftButton("Save separately", { vm.saveLetter(text, u) }); SoftButton("Regenerate", { consentFor = "letter" })
                        SoftButton("Copy", { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Fictional AI-generated letter", text)) })
                    }
                }
            }

            if (letters.isNotEmpty()) {
                SectionTitle("Saved AI letters")
                letters.filter { capsuleId == null || it.capsuleId == capsuleId }.forEach { l ->
                    GlassCard(Modifier.fillMaxWidth()) {
                        Muted("Fictional AI-generated letter · ${l.tone.label} · ${Fmt.date(l.createdAt)}", style = MaterialTheme.typography.labelMedium)
                        if (l.readable) Text(l.body) else Muted("Can't be read on this phone.")
                        Row {
                            TextButton({ (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Fictional AI-generated letter", l.body)) }) { Text("Copy") }
                            TextButton({ vm.deleteLetter(l.id) }) { Text("Delete") }
                        }
                    }
                }
            }
            if (preds.isNotEmpty()) {
                SectionTitle("Saved futures")
                preds.filter { capsuleId == null || it.capsuleId == capsuleId }.forEach { p ->
                    GlassCard(Modifier.fillMaxWidth()) {
                        Muted("Speculative AI scenarios · ${Fmt.date(p.createdAt)}", style = MaterialTheme.typography.labelMedium)
                        p.optimistic?.let { Text("Optimistic: " + it.story.take(160) + "…") }
                        TextButton({ vm.deletePrediction(p.id) }) { Text("Delete") }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    consentFor?.let { which ->
        var share by remember { mutableStateOf(AiShare()) }
        var confirmed by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { consentFor = null },
            title = { Text("Share with ${vm.providerName}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Muted("Choose exactly what may leave your phone for this one request. Nothing is sent until you confirm.", style = MaterialTheme.typography.labelMedium)
                    CheckRow("Letter text", share.body) { share = share.copy(body = it) }
                    CheckRow("Mood", share.mood) { share = share.copy(mood = it) }
                    CheckRow("Life stage", share.lifeStage) { share = share.copy(lifeStage = it) }
                    CheckRow("Goals", share.goals) { share = share.copy(goals = it) }
                    CheckRow("Worries", share.worries) { share = share.copy(worries = it) }
                    CheckRow("Excitement", share.excitement) { share = share.copy(excitement = it) }
                    CheckRow("Hopes", share.hopes) { share = share.copy(hopes = it) }
                    HorizontalDivider()
                    CheckRow("I understand the selected text will be sent to the provider.", confirmed) { confirmed = it; vm.setConsent(it) }
                }
            },
            confirmButton = { TextButton({ consentFor = null; if (which == "scenarios") vm.scenarios(share) else vm.letter(share) }, enabled = confirmed && share.any) { Text("Send") } },
            dismissButton = { TextButton({ consentFor = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Checkbox(checked, onChange); Text(label, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun DisclaimerCard() {
    GlassCard(Modifier.fillMaxWidth()) { Muted("Speculative AI-generated fiction for reflection and entertainment. It is not a forecast and not a real message from the future.", style = MaterialTheme.typography.labelMedium) }
}

@Composable
private fun ScenarioCard(title: String, s: Scenario) {
    GlassCard(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp)); Text(s.story)
        listOf("Possible achievements" to s.achievements, "Possible challenges" to s.challenges, "Habits that could matter" to s.habits).forEach { (h, items) ->
            if (items.isNotEmpty()) { Spacer(Modifier.height(8.dp)); Muted(h, style = MaterialTheme.typography.labelMedium); items.forEach { Text("•  $it") } }
        }
        if (s.advice.isNotBlank()) { Spacer(Modifier.height(8.dp)); Muted("Advice for today", style = MaterialTheme.typography.labelMedium); Text(s.advice) }
    }
}
