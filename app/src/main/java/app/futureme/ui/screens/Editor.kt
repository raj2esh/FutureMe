package app.futureme.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import app.futureme.AppContainer
import app.futureme.core.Autosaver
import app.futureme.core.SaveState
import app.futureme.core.text.Markdown
import app.futureme.core.text.UndoStack
import app.futureme.data.repo.AttachOutcome
import app.futureme.data.repo.SaveOutcome
import app.futureme.domain.*
import app.futureme.ui.TopBarBack
import app.futureme.ui.components.*
import app.futureme.ui.containerViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

sealed interface EditorLoad {
    data object Loading : EditorLoad
    data object NotFound : EditorLoad
    data class Unreadable(val message: String) : EditorLoad
    data class ReadOnly(val status: CapsuleStatus) : EditorLoad
    data object Ready : EditorLoad
}

class EditorViewModel(private val c: AppContainer, val id: String) : ViewModel() {
    var load by mutableStateOf<EditorLoad>(EditorLoad.Loading); private set
    var status by mutableStateOf(CapsuleStatus.DRAFT); private set
    var title by mutableStateOf(""); private set
    var body by mutableStateOf(TextFieldValue("")); private set
    var mood by mutableStateOf<Mood?>(null); private set
    var age by mutableStateOf(""); private set
    var lifeStage by mutableStateOf(""); private set
    var goals by mutableStateOf(""); private set
    var worries by mutableStateOf(""); private set
    var excitement by mutableStateOf(""); private set
    var hopeChange by mutableStateOf(""); private set
    var hopeStay by mutableStateOf(""); private set
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    var notice by mutableStateOf<String?>(null)
    var recording by mutableStateOf(false); private set
    var recordSeconds by mutableStateOf(0); private set
    var recordedFile by mutableStateOf<File?>(null); private set
    var attaching by mutableStateOf(false); private set

    private val undo = UndoStack<String>()
    private var undoJob: Job? = null
    private var template: Pair<String, String> = "" to ""
    private val autosaver = Autosaver<DraftEdit>(c.appScope) { edit ->
        when (val r = c.capsules.saveEdit(id, edit)) {
            SaveOutcome.Saved -> Unit
            SaveOutcome.NotEditable -> error("This capsule is locked.")
            is SaveOutcome.Invalid -> error(r.message)
            is SaveOutcome.Unreadable -> error("Stored text can't be read; not overwriting it.")
            is SaveOutcome.CryptoError -> error("Encryption unavailable (${r.reason}).")
            SaveOutcome.NotFound -> error("This letter no longer exists.")
        }
    }
    val saveState: StateFlow<SaveState> = autosaver.state
    val attachments: StateFlow<List<Attachment>> = c.attachments.observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordJob: Job? = null

    init {
        viewModelScope.launch {
            val d = c.capsules.get(id)
            if (d == null) { load = EditorLoad.NotFound; return@launch }
            status = d.summary.status
            val readability = d.summary.readability
            if (readability is Readability.Unreadable) { load = EditorLoad.Unreadable(friendlyCrypto(readability.reason)); return@launch }
            if (!CapsuleStateMachine.canEdit(d.summary.status, d.summary.allowEditing)) { load = EditorLoad.ReadOnly(d.summary.status); return@launch }
            val k = d.content!!
            title = d.summary.title; body = TextFieldValue(k.body, TextRange(k.body.length)); mood = k.mood; age = k.age?.toString().orEmpty()
            lifeStage = k.lifeStage; goals = k.goals; worries = k.worries; excitement = k.excitement; hopeChange = k.hopeChange; hopeStay = k.hopeStay
            template = d.summary.title to k.body
            undo.reset(k.body)
            load = EditorLoad.Ready
        }
    }

    private fun changed() {
        autosaver.submit(DraftEdit(title, LetterContent(body.text, mood, age.toIntOrNull(), lifeStage, goals, worries, excitement, hopeChange, hopeStay)))
    }

    fun onTitle(v: String) { if (v.length <= LetterContent.MAX_TITLE) { title = v; changed() } }
    fun onMood(m: Mood?) { mood = m; changed() }
    fun onAge(v: String) { if (v.length <= 3 && v.all { it.isDigit() }) { age = v; changed() } }
    fun onLifeStage(v: String) { lifeStage = v.take(80); changed() }
    fun onGoals(v: String) { goals = v.take(4000); changed() }
    fun onWorries(v: String) { worries = v.take(4000); changed() }
    fun onExcitement(v: String) { excitement = v.take(4000); changed() }
    fun onHopeChange(v: String) { hopeChange = v.take(4000); changed() }
    fun onHopeStay(v: String) { hopeStay = v.take(4000); changed() }

    fun onBody(v: TextFieldValue) {
        val old = body
        var next = v
        // Pressing Enter on a bullet line continues the list (and ends it on an empty bullet).
        if (v.text.length == old.text.length + 1 && v.selection.collapsed && v.selection.start > 0 && v.text[v.selection.start - 1] == '\n' && old.selection.collapsed) {
            Markdown.continueList(old.text, old.selection.start)?.let { next = TextFieldValue(it.text, TextRange(it.selStart, it.selEnd)) }
        }
        if (next.text.length > LetterContent.MAX_BODY) return
        body = next
        if (next.text != old.text) { changed(); scheduleUndoSnapshot() }
    }

    private fun scheduleUndoSnapshot() {
        undoJob?.cancel()
        undoJob = viewModelScope.launch { delay(600); undo.push(body.text); refreshUndo() }
    }

    private fun refreshUndo() { canUndo = undo.canUndo; canRedo = undo.canRedo }

    fun applyEdit(e: Markdown.Edit) {
        body = TextFieldValue(e.text, TextRange(e.selStart, e.selEnd)); undo.push(e.text); refreshUndo(); changed()
    }
    fun bold() = applyEdit(Markdown.toggleWrap(body.text, body.selection.start, body.selection.end, "**"))
    fun italic() = applyEdit(Markdown.toggleWrap(body.text, body.selection.start, body.selection.end, "_"))
    fun bullets() = applyEdit(Markdown.toggleBullets(body.text, body.selection.start, body.selection.end))
    fun insertPrompt(p: String) {
        val t = body.text; val at = body.selection.end.coerceIn(0, t.length)
        val ins = (if (t.isEmpty() || t.endsWith("\n\n")) "" else if (t.endsWith("\n")) "\n" else "\n\n") + "**$p**\n"
        applyEdit(Markdown.Edit(t.substring(0, at) + ins + t.substring(at), at + ins.length, at + ins.length))
    }
    fun undo() { undoJob?.cancel(); undo.push(body.text); undo.undo()?.let { body = TextFieldValue(it, TextRange(it.length)); changed() }; refreshUndo() }
    fun redo() { undo.redo()?.let { body = TextFieldValue(it, TextRange(it.length)); changed() }; refreshUndo() }

    suspend fun flush() { undoJob?.cancel(); autosaver.flushNow() }

    suspend fun deleteDraft() { c.capsules.delete(id) }

    // ---- attachments ----
    fun attach(uri: Uri, type: AttachmentType?) {
        val resolver = c.context.contentResolver
        viewModelScope.launch {
            attaching = true
            try {
                var name = "attachment"; var size = -1L
                resolver.query(uri, null, null, null, null)?.use { q ->
                    if (q.moveToFirst()) {
                        q.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = q.getString(it) ?: name }
                        q.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { size = q.getLong(it) }
                    }
                }
                val mime = resolver.getType(uri) ?: "application/octet-stream"
                val t = type ?: AttachmentPolicy.typeFor(mime)
                if (size <= 0) size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 1
                when (val r = c.attachments.add(id, t, name, mime, size) { resolver.openInputStream(uri) ?: throw java.io.FileNotFoundException() }) {
                    is AttachOutcome.Added -> notice = "Added “${r.attachment.displayName}”."
                    is AttachOutcome.Rejected -> notice = r.message
                    is AttachOutcome.Failed -> notice = r.message
                }
            } catch (e: Exception) {
                notice = "Couldn't read that file. Your letter is unchanged."
            } finally { attaching = false }
        }
    }

    fun removeAttachment(a: Attachment) { viewModelScope.launch { c.attachments.remove(a) } }

    @Suppress("DEPRECATION")
    fun startRecording(): Boolean {
        stopRecording(discard = true)
        return try {
            val f = File(c.context.cacheDir, "rec-${System.currentTimeMillis()}.m4a")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(c.context) else MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC); r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4); r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(64_000); r.setAudioSamplingRate(44_100); r.setMaxDuration(10 * 60 * 1000); r.setOutputFile(f.absolutePath)
            r.prepare(); r.start()
            recorder = r; recordFile = f; recording = true; recordSeconds = 0
            recordJob = viewModelScope.launch { while (recording) { delay(1000); recordSeconds++ } }
            true
        } catch (e: Exception) {
            notice = "Couldn't start recording on this device."; recorder?.release(); recorder = null; recording = false; false
        }
    }

    fun stopRecording(discard: Boolean = false) {
        val r = recorder ?: return
        recorder = null; recording = false; recordJob?.cancel()
        val f = recordFile
        runCatching { r.stop() }.onFailure { f?.delete(); recordedFile = null; r.release(); return }
        r.release()
        if (discard) { f?.delete(); recordedFile = null } else recordedFile = f
    }

    fun discardRecording() { recordedFile?.delete(); recordedFile = null }

    fun attachRecording() {
        val f = recordedFile ?: return
        viewModelScope.launch {
            attaching = true
            val name = "Voice note ${java.time.LocalDateTime.now().withNano(0).toString().replace('T', ' ')}.m4a"
            when (val r = c.attachments.add(id, AttachmentType.AUDIO, name, "audio/mp4", f.length().coerceAtLeast(1)) { f.inputStream() }) {
                is AttachOutcome.Added -> { notice = "Voice note added."; f.delete(); recordedFile = null }
                is AttachOutcome.Rejected -> notice = r.message
                is AttachOutcome.Failed -> notice = r.message + " The recording is still here; try again."
            }
            attaching = false
        }
    }

    override fun onCleared() {
        stopRecording(discard = true)
        recordedFile?.delete()
        c.appScope.launch {
            autosaver.flushNow()
            // Leaving an untouched letter (nothing typed, no attachments) discards it instead of cluttering the list.
            val d = c.capsules.get(id) ?: return@launch
            val untouched = d.summary.status == CapsuleStatus.DRAFT && d.summary.attachmentCount == 0 && d.content != null &&
                d.summary.title == template.first && d.content.body == template.second &&
                d.content.copy(body = "").isBlank
            if (untouched && load == EditorLoad.Ready) c.capsules.delete(id)
        }
    }
}

private class MarkdownTransformation(private val dim: androidx.compose.ui.graphics.Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val spans = Markdown.spans(text.text)
        val styled = buildAnnotatedString {
            append(text.text)
            spans.forEach { s ->
                when {
                    s.marker -> addStyle(SpanStyle(color = dim), s.start, s.end)
                    s.bold -> addStyle(SpanStyle(fontWeight = FontWeight.Bold), s.start, s.end)
                    s.italic -> addStyle(SpanStyle(fontStyle = FontStyle.Italic), s.start, s.end)
                }
            }
        }
        return TransformedText(styled, OffsetMapping.Identity)
    }
}

@Composable
fun EditorScreen(id: String, onBack: () -> Unit, onSeal: (String) -> Unit) {
    val vm = containerViewModel(key = "editor-$id") { EditorViewModel(it, id) }
    val scope = rememberCoroutineScope()
    val container = LocalContainer.current
    val saveState by vm.saveState.collectAsState()
    val attachments by vm.attachments.collectAsState()
    var confirmDelete by remember { mutableStateOf(false) }
    var moreOpen by rememberSaveable { mutableStateOf(false) }
    var showRecord by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { scope.launch { vm.flush() } }
    LaunchedEffect(vm.notice) { vm.notice?.let { snackbar.showSnackbar(it); vm.notice = null } }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris -> uris.forEach { vm.attach(it, AttachmentType.PHOTO) } }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { vm.attach(it, AttachmentType.VIDEO) } }
    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.attach(it, AttachmentType.DOCUMENT) } }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { showRecord = vm.startRecording() } else vm.notice = "Microphone permission is needed to record. You can still attach other memories."
    }

    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            val canDelete = vm.status == CapsuleStatus.DRAFT && vm.load == EditorLoad.Ready
            TopBarBack(if (vm.status == CapsuleStatus.DRAFT) "Letter" else "Edit sealed letter", onBack = { scope.launch { vm.flush(); onBack() } }) {
                if (vm.load == EditorLoad.Ready) {
                    IconButton(vm::undo, enabled = vm.canUndo) { Icon(Icons.Default.KeyboardArrowLeft, "Undo") }
                    IconButton(vm::redo, enabled = vm.canRedo) { Icon(Icons.Default.KeyboardArrowRight, "Redo") }
                }
                if (canDelete) IconButton({ confirmDelete = true }) { Icon(Icons.Default.Delete, "Delete draft") }
            }
            when (val l = vm.load) {
                EditorLoad.Loading -> LoadingBox()
                EditorLoad.NotFound -> EmptyState("This letter isn't here", "It may have been deleted.")
                is EditorLoad.Unreadable -> Column(Modifier.padding(20.dp)) { ErrorCard("This letter can't be opened right now. ${l.message} Nothing was changed or deleted. If you have an encrypted backup, restoring it can bring the letter back.") }
                is EditorLoad.ReadOnly -> Column(Modifier.padding(20.dp)) { ErrorCard("This capsule is ${Fmt.statusLabel(l.status).lowercase()} and can't be edited.") }
                EditorLoad.Ready -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (vm.status != CapsuleStatus.DRAFT) GlassCard(Modifier.fillMaxWidth()) { Muted("This capsule is sealed. You chose to allow edits before delivery.") }
                    OutlinedTextField(vm.title, vm::onTitle, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true, textStyle = MaterialTheme.typography.titleLarge)
                    Muted("How are you feeling?", style = MaterialTheme.typography.labelMedium)
                    MoodChips(vm.mood, vm::onMood)

                    Muted("Need a spark? Tap a prompt to add it to your letter.", style = MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(Prompts.all) { p -> AssistChip({ vm.insertPrompt(p) }, label = { Text(p) }) } }

                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalIconButton(vm::bold) { Text("B", fontWeight = FontWeight.Bold) }
                        FilledTonalIconButton(vm::italic) { Text("I", fontStyle = FontStyle.Italic) }
                        FilledTonalIconButton(vm::bullets) { Text("•", style = MaterialTheme.typography.titleLarge) }
                        Spacer(Modifier.weight(1f))
                        Muted("${vm.body.text.length}/${LetterContent.MAX_BODY}", style = MaterialTheme.typography.labelMedium)
                    }
                    val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                    OutlinedTextField(
                        vm.body, vm::onBody, Modifier.fillMaxWidth().heightIn(min = 260.dp), label = { Text("Dear future me…") },
                        visualTransformation = remember(dim) { MarkdownTransformation(dim) }, textStyle = MaterialTheme.typography.bodyLarge,
                    )
                    SaveIndicator(saveState)

                    TextButton({ moreOpen = !moreOpen }) { Text(if (moreOpen) "Hide details" else "More about this moment (optional)") }
                    if (moreOpen) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(vm.age, vm::onAge, Modifier.weight(1f), label = { Text("Age") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            OutlinedTextField(vm.lifeStage, vm::onLifeStage, Modifier.weight(2f), label = { Text("Life stage") }, singleLine = true)
                        }
                        OutlinedTextField(vm.goals, vm::onGoals, Modifier.fillMaxWidth(), label = { Text("My goals right now (one per line)") }, minLines = 2)
                        OutlinedTextField(vm.worries, vm::onWorries, Modifier.fillMaxWidth(), label = { Text("What I'm worried about") }, minLines = 2)
                        OutlinedTextField(vm.excitement, vm::onExcitement, Modifier.fillMaxWidth(), label = { Text("What I'm excited about") }, minLines = 2)
                        OutlinedTextField(vm.hopeChange, vm::onHopeChange, Modifier.fillMaxWidth(), label = { Text("What I hope changes") }, minLines = 2)
                        OutlinedTextField(vm.hopeStay, vm::onHopeStay, Modifier.fillMaxWidth(), label = { Text("What I hope never changes") }, minLines = 2)
                    }

                    SectionTitle("Memories")
                    Muted("Photos, voice, video and documents are encrypted on this phone and stay sealed with your letter.", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip({ photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, label = { Text("Photos") })
                        AssistChip({ videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }, label = { Text("Video") })
                        AssistChip({
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { showRecord = vm.startRecording() } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        }, label = { Text("Voice note") })
                        AssistChip({ docPicker.launch(arrayOf("*/*")) }, label = { Text("Document") })
                    }
                    if (vm.attaching) LinearProgressIndicator(Modifier.fillMaxWidth())
                    AttachmentSection(attachments, canRemove = true, onRemove = vm::removeAttachment)

                    Spacer(Modifier.height(8.dp))
                    if (vm.status == CapsuleStatus.DRAFT) {
                        PrimaryButton("Choose delivery date & seal", { scope.launch { vm.flush(); onSeal(id) } }, Modifier.fillMaxWidth(), enabled = vm.body.text.isNotBlank() || vm.goals.isNotBlank() || vm.worries.isNotBlank() || vm.excitement.isNotBlank() || vm.hopeChange.isNotBlank() || vm.hopeStay.isNotBlank())
                    } else PrimaryButton("Done", { scope.launch { vm.flush(); onBack() } }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }

    if (showRecord) RecordSheet(vm, onClose = { vm.stopRecording(discard = true); vm.discardRecording(); showRecord = false })

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false }, title = { Text("Delete this draft?") },
        text = { Text("The letter and its attachments will be permanently deleted from this phone. This can't be undone.") },
        confirmButton = { TextButton({ confirmDelete = false; scope.launch { vm.deleteDraft(); onBack() } }) { Text("Delete") } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Keep") } },
    )
}

@Composable
private fun SaveIndicator(s: SaveState) {
    val (text, warn) = when (s) {
        SaveState.Idle -> "Everything is saved automatically." to false
        SaveState.Dirty -> "Saving…" to false
        SaveState.Saving -> "Saving…" to false
        is SaveState.Saved -> "Saved on this phone" to false
        is SaveState.Failed -> "Couldn't save yet (${s.message}). Your text is safe on screen and we'll keep trying." to true
    }
    Text(text, style = MaterialTheme.typography.labelMedium, color = if (warn) MaterialTheme.colorScheme.error else app.futureme.ui.theme.LocalFm.current.muted)
}

@Composable
private fun RecordSheet(vm: EditorViewModel, onClose: () -> Unit) {
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    DisposableEffect(Unit) { onDispose { player?.release() } }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (vm.recording) "Recording…" else "Voice note") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text("%d:%02d".format(vm.recordSeconds / 60, vm.recordSeconds % 60), style = MaterialTheme.typography.displaySmall)
                if (vm.recording) { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Recording") } }
                if (!vm.recording && vm.recordedFile != null) {
                    SoftButton("Play preview", {
                        player?.release()
                        player = runCatching { MediaPlayer().apply { setDataSource(vm.recordedFile!!.absolutePath); prepare(); start() } }.getOrNull()
                    })
                    if (vm.attaching) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            if (vm.recording) TextButton({ vm.stopRecording() }) { Text("Stop") }
            else if (vm.recordedFile != null) TextButton({ vm.attachRecording() }, enabled = !vm.attaching) { Text("Attach to letter") }
        },
        dismissButton = {
            if (vm.recording) TextButton(onClose) { Text("Cancel") }
            else TextButton({ vm.discardRecording(); onClose() }) { Text("Discard") }
        },
    )
    LaunchedEffect(vm.recordedFile, vm.recording) { if (!vm.recording && vm.recordedFile == null && vm.recordSeconds > 0 && !vm.attaching) onClose() }
}
