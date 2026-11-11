package app.futureme

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import app.futureme.core.crypto.KeyRingStatus
import app.futureme.data.prefs.Settings
import app.futureme.data.prefs.ThemeMode
import app.futureme.ui.AppRoot
import app.futureme.ui.components.LocalContainer
import app.futureme.ui.theme.FutureMeTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private var pendingCapsule by mutableStateOf<String?>(null)
    private var locked by mutableStateOf(false)
    private var lockEnabled = false
    private var backgroundedAt = 0L
    private var settingsSnapshot: Settings = Settings()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as FutureMeApp).container
        pendingCapsule = intent?.getStringExtra(EXTRA_CAPSULE_ID)
        // Lock at cold start before anything is drawn.
        locked = savedInstanceState?.getBoolean("locked") ?: true
        lifecycleScope.launch {
            container.settings.flow.collectLatest { s ->
                settingsSnapshot = s
                lockEnabled = s.appLock
                if (!s.appLock) locked = false
                if (s.secureScreen || s.appLock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        setContent {
            val loaded by container.settings.flow.collectAsState(initial = null)
            val settings = loaded
            // Nothing is drawn until settings (incl. app lock) are known, so there is no unlocked flash.
            if (settings == null) { FutureMeTheme(ThemeMode.SYSTEM, false) { app.futureme.ui.theme.FutureMeBackground { } }; return@setContent }
            FutureMeTheme(settings.theme, settings.reduceMotion) {
                CompositionLocalProvider(LocalContainer provides container) {
                    AppRoot(
                        settings = settings,
                        keysLost = container.keyRing.status() == KeyRingStatus.LOST,
                        locked = locked && settings.appLock,
                        onUnlockRequest = ::authenticate,
                        pendingCapsule = pendingCapsule,
                        onPendingConsumed = { pendingCapsule = null },
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("locked", locked)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_CAPSULE_ID)?.let { pendingCapsule = it }
    }

    override fun onStop() {
        super.onStop()
        backgroundedAt = System.currentTimeMillis()
    }

    override fun onStart() {
        super.onStart()
        if (lockEnabled && backgroundedAt != 0L && System.currentTimeMillis() - backgroundedAt > LOCK_AFTER_MS) locked = true
        val c = (application as FutureMeApp).container
        lifecycleScope.launch { runCatching { c.reconciler.reconcile(); app.futureme.data.work.NextCapsuleWidgetUpdater.update(this@MainActivity) } }
    }

    private fun authenticate() {
        val bm = BiometricManager.from(this)
        val authenticators = if (Build.VERSION.SDK_INT >= 30) BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL else BiometricManager.Authenticators.BIOMETRIC_WEAK
        if (bm.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            // Nothing to authenticate with any more (e.g. biometrics removed): never lock the user out of their letters.
            locked = false; return
        }
        val info = BiometricPrompt.PromptInfo.Builder().setTitle("Unlock Future Me").setSubtitle("Your letters are private")
            .setAllowedAuthenticators(authenticators).apply { if (Build.VERSION.SDK_INT < 30) setNegativeButtonText("Cancel") }.build()
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { locked = false }
        }).authenticate(info)
    }

    companion object {
        const val EXTRA_CAPSULE_ID = "capsule_id"
        private const val LOCK_AFTER_MS = 30_000L
    }
}
