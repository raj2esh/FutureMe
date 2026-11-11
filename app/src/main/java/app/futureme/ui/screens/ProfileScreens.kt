@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.futureme.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.futureme.AppContainer
import app.futureme.BuildConfig
import app.futureme.core.crypto.FieldCipher
import app.futureme.core.crypto.KeyRingStatus
import app.futureme.data.maintenance.*
import app.futureme.data.prefs.Settings
import app.futureme.data.prefs.ThemeMode
import app.futureme.ui.Biometric
import app.futureme.ui.TopBarBack
import app.futureme.ui.components.*
import app.futureme.ui.containerViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class ProfileViewModel(private val c: AppContainer) : ViewModel() {
    val settings: StateFlow<Settings?> = c.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val name: StateFlow<String> = c.profile.observeName().stateIn(viewModelScope, SharingStarted.Eagerly, "")
    fun setName(n: String) = viewModelScope.launch { c.profile.setName(n) }
    fun theme(t: ThemeMode) = viewModelScope.launch { c.settings.setTheme(t) }
    fun notifications(on: Boolean) = viewModelScope.launch { c.settings.setNotifications(on); if (on) c.reconciler.reconcile() }
    fun deliveryTime(t: LocalTime) = viewModelScope.launch { c.settings.setDeliveryTime(t) }
    fun lock(on: Boolean) = viewModelScope.launch { c.settings.setAppLock(on) }
    fun secure(on: Boolean) = viewModelScope.launch { c.settings.setSecureScreen(on) }
    fun sound(on: Boolean) = viewModelScope.launch { c.settings.setSound(on) }
    fun haptics(on: Boolean) = viewModelScope.launch { c.settings.setHaptics(on) }
    fun reduce(on: Boolean) = viewModelScope.launch { c.settings.setReduceMotion(on) }
}

@Composable
fun ProfileScreen(onNav: (String) -> Unit) {
    val vm = containerViewModel { ProfileViewModel(it) }
    val s by vm.settings.collectAsState()
    val name by vm.name.collectAsState()
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current as? FragmentActivity
    var nameDialog by remember { mutableStateOf(false) }
    var themeDialog by remember { mutableStateOf(false) }
    var timeDialog by remember { mutableStateOf(false) }
    var lockMsg by remember { mutableStateOf<String?>(null) }
    var notifGranted by remember { mutableStateOf(notificationsAllowed(context)) }
    val askNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifGranted = notificationsAllowed(context) }
    val cfg = s ?: run { LoadingBox(); return }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Profile", style = MaterialTheme.typography.displaySmall, modifier = Modifier.padding(top = 20.dp))
        GlassCard(Modifier.fillMaxWidth(), onClick = { nameDialog = true }) {
            Muted("Display name", style = MaterialTheme.typography.labelMedium)
            Text(name.ifBlank { "Dreamer (tap to add your name)" }, style = MaterialTheme.typography.titleLarge)
            Muted("Stays on this phone. There are no accounts.", style = MaterialTheme.typography.labelMedium)
        }

        SectionTitle("Appearance")
        Row2("Theme", when (cfg.theme) { ThemeMode.SYSTEM -> "Follow system"; ThemeMode.DARK -> "Dark"; ThemeMode.LIGHT -> "Light" }) { themeDialog = true }
        Switch2("Reduce motion", "Skips the sealing and opening animations.", cfg.reduceMotion, vm::reduce)
        Switch2("Sounds", "A soft tone when a capsule opens.", cfg.soundEnabled, vm::sound)
        Switch2("Haptics", "Gentle vibration on key moments.", cfg.hapticsEnabled, vm::haptics)

        SectionTitle("Delivery & notifications")
        Row2("Default delivery time", cfg.defaultDeliveryTime.format(DateTimeFormatter.ofPattern("HH:mm")), "New capsules are delivered at this local time.") { timeDialog = true }
        Switch2("Delivery notifications", "Tell me when a letter is ready.", cfg.notificationsEnabled, vm::notifications)
        if (cfg.notificationsEnabled && !notifGranted) {
            ErrorCard("Notifications are blocked for Future Me, so you won't be told when a letter arrives. Your letters will still be waiting here when you open the app.") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (Build.VERSION.SDK_INT >= 33) SoftButton("Allow", { askNotif.launch(Manifest.permission.POST_NOTIFICATIONS) })
                    SoftButton("System settings", { context.startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)) })
                }
            }
        }
        Muted("Delivery uses Android's background scheduler, so a notification can arrive a little after the exact moment. The letter itself opens exactly then.", style = MaterialTheme.typography.labelMedium)

        SectionTitle("Privacy & security")
        Switch2("Biometric app lock", "Ask for fingerprint, face or screen lock when opening the app.", cfg.appLock, onChange = { want ->
            val a = activity
            if (a == null) return@Switch2
            if (!Biometric.available(a)) { lockMsg = "Set up a fingerprint, face or screen lock in Android settings first."; return@Switch2 }
            Biometric.confirm(a, if (want) "Confirm to turn on app lock" else "Confirm to turn off app lock") { ok -> if (ok) vm.lock(want) else lockMsg = "Not changed." }
        })
        lockMsg?.let { Muted(it, style = MaterialTheme.typography.labelMedium) }
        Switch2("Hide in screenshots & recents", "Blocks screenshots and hides the app preview.", cfg.secureScreen || cfg.appLock, vm::secure, enabled = !cfg.appLock)
        Row2("Encryption", "How your letters are protected") { onNav("security") }
        Row2("Backup & recovery", "Encrypted export you control") { onNav("backup") }

        SectionTitle("Features")
        Row2("Daily thoughts", "One sentence a day") { onNav("thoughts") }
        Row2("Life timeline", "Everything you've created and opened") { onNav("timeline") }
        Row2("Meet your future self", "AI features are not connected yet") { onNav("ai") }

        SectionTitle("Your data")
        Row2("Delete all data", "Permanently erase every letter and key") { onNav("deletedata") }
        Row2("About Future Me", "Version ${BuildConfig.VERSION_NAME}") { onNav("about") }
        Spacer(Modifier.height(24.dp))
    }

    if (nameDialog) {
        var t by remember { mutableStateOf(name) }
        AlertDialog(onDismissRequest = { nameDialog = false }, title = { Text("Your name") },
            text = { OutlinedTextField(t, { t = it.take(40) }, singleLine = true, label = { Text("Display name") }) },
            confirmButton = { TextButton({ vm.setName(t); nameDialog = false }) { Text("Save") } }, dismissButton = { TextButton({ nameDialog = false }) { Text("Cancel") } })
    }
    if (themeDialog) AlertDialog(onDismissRequest = { themeDialog = false }, title = { Text("Theme") }, confirmButton = {},
        text = { Column { ThemeMode.values().forEach { m -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { RadioButton(cfg.theme == m, { vm.theme(m); themeDialog = false }); Text(when (m) { ThemeMode.SYSTEM -> "Follow system"; ThemeMode.DARK -> "Dark"; ThemeMode.LIGHT -> "Light" }) } } } })
    if (timeDialog) {
        val st = rememberTimePickerState(cfg.defaultDeliveryTime.hour, cfg.defaultDeliveryTime.minute, true)
        AlertDialog(onDismissRequest = { timeDialog = false }, text = { TimePicker(st) },
            confirmButton = { TextButton({ vm.deliveryTime(LocalTime.of(st.hour, st.minute)); timeDialog = false }) { Text("OK") } }, dismissButton = { TextButton({ timeDialog = false }) { Text("Cancel") } })
    }
}

private fun notificationsAllowed(ctx: android.content.Context) =
    (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) && androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()

@Composable
private fun Row2(title: String, value: String, hint: String? = null, onClick: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleMedium); hint?.let { Muted(it, style = MaterialTheme.typography.labelMedium) } }
            Muted(value, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun Switch2(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleMedium); Muted(hint, style = MaterialTheme.typography.labelMedium) }
            Switch(checked, onChange, enabled = enabled)
        }
    }
}

// =============================================================== Backup

class BackupViewModel(private val c: AppContainer) : ViewModel() {
    var busy by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null); private set
    var isError by mutableStateOf(false); private set

    fun export(uri: Uri, secret: CharArray, mode: SecretMode) {
        busy = true; message = null
        viewModelScope.launch {
            try {
                val norm = BackupCrypto.normalize(String(secret), mode).toCharArray()
                val rep = c.context.contentResolver.openOutputStream(uri)?.use { c.backup.export(it, norm, mode) } ?: error("Couldn't open the destination.")
                c.settings.setLastBackup(c.clock.millis())
                message = "Backup saved: ${rep.capsules} capsules, ${rep.attachments} attachments, ${rep.reflections} reflections, ${rep.thoughts} thoughts." +
                    if (rep.skippedUnreadable > 0) " ${rep.skippedUnreadable} item(s) could not be read on this phone and were NOT included." else ""
                isError = rep.skippedUnreadable > 0
            } catch (e: Exception) { message = "The backup could not be created: ${e.message}"; isError = true } finally { busy = false; secret.fill(' ') }
        }
    }

    fun import(uri: Uri, secret: String, mode: SecretMode) {
        busy = true; message = null
        viewModelScope.launch {
            try {
                val norm = BackupCrypto.normalize(secret, mode).toCharArray()
                val r = c.context.contentResolver.openInputStream(uri)?.use { c.backup.import(it, norm) } ?: error("Couldn't open the file.")
                isError = r !is ImportOutcome.Done
                message = when (r) {
                    is ImportOutcome.Done -> {
                        c.reconciler.rescheduleAll(c.scheduler); c.reconciler.reconcile()
                        "Restored ${r.added} capsule(s), ${r.restoredUnreadable} previously unreadable capsule(s), ${r.attachments} attachment(s). ${r.skippedExisting} already on this phone were left untouched."
                    }
                    ImportOutcome.WrongSecret -> "That passphrase or recovery key doesn't match this backup. Nothing was changed."
                    ImportOutcome.NotABackup -> "That file isn't a Future Me backup."
                    is ImportOutcome.Damaged -> "The backup is damaged or incomplete (${r.detail}). Nothing was changed."
                }
            } catch (e: Exception) { message = "Restore failed: ${e.message}. Nothing was changed."; isError = true } finally { busy = false }
        }
    }
}

@Composable
fun BackupScreen(onBack: () -> Unit) {
    val vm = containerViewModel { BackupViewModel(it) }
    var mode by remember { mutableStateOf(SecretMode.RECOVERY_KEY) }
    val recovery = remember { RecoveryKey.generate() }
    var pass by remember { mutableStateOf("") }; var pass2 by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    var importMode by remember { mutableStateOf(SecretMode.RECOVERY_KEY) }
    var importSecret by remember { mutableStateOf("") }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val secretValid = if (mode == SecretMode.RECOVERY_KEY) true else pass.length >= BackupCrypto.MIN_PASSPHRASE && pass == pass2
    val stamp = remember { LocalDate.now().toString() }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) vm.export(uri, (if (mode == SecretMode.RECOVERY_KEY) recovery else pass).toCharArray(), mode)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> pendingImport = uri }

    Column(Modifier.fillMaxSize()) {
        TopBarBack("Backup & recovery", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("Why this matters", style = MaterialTheme.typography.titleLarge)
                Muted("Your letters are locked with keys stored in this phone's secure hardware. If you uninstall the app, reset the phone or lose those keys, the letters cannot be recovered. An encrypted backup that you control is the only safety net.")
            }
            vm.message?.let { if (vm.isError) ErrorCard(it) else GlassCard(Modifier.fillMaxWidth()) { Text(it) } }
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            SectionTitle("Create a backup")
            Muted("The file is encrypted on this phone before it is saved, and Future Me never uploads it. You can store it anywhere, including cloud drives, because it is unreadable without your secret.", style = MaterialTheme.typography.labelMedium)
            Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(mode == SecretMode.RECOVERY_KEY, { mode = SecretMode.RECOVERY_KEY }); Text("Generated recovery key (recommended)") }
            Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(mode == SecretMode.PASSPHRASE, { mode = SecretMode.PASSPHRASE }); Text("My own passphrase") }
            if (mode == SecretMode.RECOVERY_KEY) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Muted("Your recovery key (shown only here, write it down):", style = MaterialTheme.typography.labelMedium)
                    Text(recovery, style = MaterialTheme.typography.titleLarge)
                    TextButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(recovery)) }) { Text("Copy") }
                }
            } else {
                OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text("Passphrase (at least ${BackupCrypto.MIN_PASSPHRASE} characters)") }, singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                OutlinedTextField(pass2, { pass2 = it }, Modifier.fillMaxWidth(), label = { Text("Repeat passphrase") }, singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), isError = pass2.isNotEmpty() && pass != pass2)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(saved, { saved = it })
                Text("I understand: if I lose this ${if (mode == SecretMode.RECOVERY_KEY) "recovery key" else "passphrase"}, the backup can never be opened, not even by Future Me.", style = MaterialTheme.typography.bodyMedium)
            }
            PrimaryButton("Choose where to save", { exportLauncher.launch("futureme-backup-$stamp.fmbackup") }, Modifier.fillMaxWidth(), enabled = saved && secretValid && !vm.busy)

            SectionTitle("Restore from a backup")
            Muted("Restoring adds letters that aren't on this phone. Letters already here are never overwritten, except ones that can no longer be read, which are replaced from your backup.", style = MaterialTheme.typography.labelMedium)
            SoftButton("Choose a backup file", { importLauncher.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), enabled = !vm.busy)
            Spacer(Modifier.height(24.dp))
        }
    }

    pendingImport?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingImport = null; importSecret = "" }, title = { Text("Unlock backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(importMode == SecretMode.RECOVERY_KEY, { importMode = SecretMode.RECOVERY_KEY }); Text("Recovery key") }
                    Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(importMode == SecretMode.PASSPHRASE, { importMode = SecretMode.PASSPHRASE }); Text("Passphrase") }
                    OutlinedTextField(importSecret, { importSecret = it }, singleLine = true, label = { Text(if (importMode == SecretMode.RECOVERY_KEY) "XXXXX-XXXXX-…" else "Passphrase") })
                }
            },
            confirmButton = { TextButton({ vm.import(uri, importSecret, importMode); pendingImport = null; importSecret = "" }, enabled = importSecret.isNotBlank()) { Text("Restore") } },
            dismissButton = { TextButton({ pendingImport = null; importSecret = "" }) { Text("Cancel") } },
        )
    }
}

// =============================================================== Security

class SecurityViewModel(private val c: AppContainer) : ViewModel() {
    var busy by mutableStateOf(false); private set
    var report by mutableStateOf<String?>(null); private set
    var ready by mutableStateOf(c.keyRing.status() == KeyRingStatus.READY); private set
    var keyIds by mutableStateOf(c.keyRing.ids()); private set
    var currentId by mutableStateOf(runCatching { c.keyRing.current().id }.getOrNull()); private set

    fun rotate() {
        busy = true; report = null
        viewModelScope.launch {
            report = try {
                val r = c.rekey.rotateAndMigrate()
                "New key #${r.newKeyId} is active. Re-encrypted ${r.fieldsMigrated} text field(s) and ${r.filesMigrated} file(s)." +
                    (if (r.fieldsUnreadable + r.filesFailed > 0) " ${r.fieldsUnreadable + r.filesFailed} item(s) could not be read and were left untouched, so the old key was kept." else " Old key retired.")
            } catch (e: Exception) { "Rotation failed safely: ${e.message}. Your data is unchanged." }
            keyIds = c.keyRing.ids(); currentId = runCatching { c.keyRing.current().id }.getOrNull(); busy = false
        }
    }
}

@Composable
fun SecurityScreen(onBack: () -> Unit) {
    val vm = containerViewModel { SecurityViewModel(it) }
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBarBack("Encryption", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassCard(Modifier.fillMaxWidth()) {
                Text(if (vm.ready) "Protected" else "Keys unavailable", style = MaterialTheme.typography.titleLarge)
                Muted("Format v${FieldCipher.VERSION} · AES-256-GCM (authenticated) · ${vm.keyIds.size} key(s) · current key #${vm.currentId ?: "—"}")
            }
            Text("What is encrypted", style = MaterialTheme.typography.titleLarge)
            Muted("Titles, letters, moods, goals, reflections, daily thoughts, AI text, attachment file names, and every attachment file. Each value has its own random nonce and is bound to its record, so it can't be swapped or tampered with unnoticed.")
            Text("What is not encrypted", style = MaterialTheme.typography.titleLarge)
            Muted("To schedule delivery the app keeps these readable: capsule status, creation/sealing/delivery/opening times, the delivery timezone, attachment type, MIME type and size, and which capsule an item belongs to. Anyone with access to the app's private storage could see that a capsule exists and when it opens, but not what it says.")
            Text("Where the keys live", style = MaterialTheme.typography.titleLarge)
            Muted("Data keys are wrapped by a non-exportable key in Android Keystore (hardware-backed when your phone supports it). They are not tied to your fingerprint, so changing biometrics can never lock you out of your letters. Cloud and device-transfer backups are disabled on purpose; use an encrypted backup instead.")
            Text("Rotate the key", style = MaterialTheme.typography.titleLarge)
            Muted("Creates a new key and re-encrypts everything under it. Safe to interrupt and repeat; nothing unreadable is ever deleted.")
            vm.report?.let { GlassCard(Modifier.fillMaxWidth()) { Text(it) } }
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            SoftButton("Rotate encryption key", { confirm = true }, Modifier.fillMaxWidth(), enabled = vm.ready && !vm.busy)
            Spacer(Modifier.height(24.dp))
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Rotate the encryption key?") },
        text = { Text("This re-encrypts all letters and attachments. It may take a moment with many attachments. Keep the app open.") },
        confirmButton = { TextButton({ confirm = false; vm.rotate() }) { Text("Rotate") } }, dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
}

// =============================================================== Delete / About / Key lost

@Composable
fun DeleteDataScreen(onBack: () -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        TopBarBack("Delete all data", onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (done) {
                GlassCard(Modifier.fillMaxWidth()) { Text("Everything was erased.", style = MaterialTheme.typography.titleLarge); Muted("All letters, attachments, reflections, thoughts and the old encryption keys were permanently deleted from this phone.") }
                PrimaryButton("Done", onBack)
            } else {
                ErrorCard("This permanently deletes every letter, attachment, reflection and thought on this phone, cancels all scheduled deliveries and destroys the encryption keys. It can't be undone. If you want to keep anything, make an encrypted backup first.")
                error?.let { ErrorCard(it) }
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Type DELETE to confirm") }, singleLine = true)
                PrimaryButton("Delete everything", {
                    scope.launch {
                        try { container.deletion.deleteEverything(); container.settings.clear(); container.profile.ensure(); runCatching { app.futureme.data.work.NextCapsuleWidgetUpdater.update(container.context) }; done = true }
                        catch (e: Exception) { error = "Deletion didn't finish: ${e.message}. Please try again." }
                    }
                }, Modifier.fillMaxWidth(), enabled = text == "DELETE")
            }
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopBarBack("About", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CapsuleGlyph(Modifier.size(96.dp).align(Alignment.CenterHorizontally), 0.4f)
            Text("Future Me", style = MaterialTheme.typography.headlineMedium)
            Muted("A message from your past. A surprise from your future.")
            Muted("Version ${BuildConfig.VERSION_NAME}")
            GlassCard(Modifier.fillMaxWidth()) {
                Text("What this version does", style = MaterialTheme.typography.titleMedium)
                Muted("Everything stays on your phone, encrypted. The app has no internet permission and no accounts.")
            }
            GlassCard(Modifier.fillMaxWidth()) {
                Text("What it does not do (yet)", style = MaterialTheme.typography.titleMedium)
                Muted("• AI features are not connected. No provider is configured.\n• No cloud sync or cloud backup. Use the encrypted backup file.\n• No subscriptions or purchases. All features are available.\n• Notifications arrive via Android's background scheduler, so they can be slightly late. Your letter always opens at its exact moment.")
            }
        }
    }
}

@Composable
fun KeyLostScreen() {
    val container = LocalContainer.current
    val activity = androidx.activity.compose.LocalActivity.current as FragmentActivity
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Your encryption keys are unavailable", style = MaterialTheme.typography.headlineMedium)
        Muted("This can happen after a factory reset, a phone transfer, or if Android's secure key storage was cleared. Your encrypted letters are still stored but can't be read with the current keys.")
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Nothing has been deleted.", style = MaterialTheme.typography.titleMedium)
            Muted("Future Me won't overwrite or delete anything on its own. If you have an encrypted backup and its recovery key or passphrase, you can restore your letters.")
        }
        PrimaryButton("Set up new keys, then restore a backup", { confirm = true }, Modifier.fillMaxWidth())
        Muted("Without a backup, letters protected by the lost keys cannot be recovered by anyone.", style = MaterialTheme.typography.labelMedium)
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Create new keys?") },
        text = { Text("The old key file is kept aside, not deleted. Letters protected by the old keys stay unreadable until you restore a backup. New letters will use the new keys.") },
        confirmButton = { TextButton({ confirm = false; (container.keyRing).resetLostKeys(); activity.recreate() }) { Text("Create new keys") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
}
