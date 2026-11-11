package app.futureme.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalTime

enum class ThemeMode { SYSTEM, DARK, LIGHT }

data class Settings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val notificationsEnabled: Boolean = true,
    val defaultDeliveryTime: LocalTime = LocalTime.of(9, 0),
    val appLock: Boolean = false,
    val secureScreen: Boolean = false,
    val soundEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val reduceMotion: Boolean = false,
    /** AI is OFF by default and does nothing until a provider is connected in a future version. */
    val aiEnabled: Boolean = false,
    val aiSendConsent: Boolean = false,
    val onboarded: Boolean = false,
    val lastBackupAt: Long = 0,
)

private val Context.store by preferencesDataStore("futureme_settings")

class SettingsStore(private val context: Context) {
    private object K {
        val theme = stringPreferencesKey("theme"); val notif = booleanPreferencesKey("notif")
        val timeMin = intPreferencesKey("delivery_minute_of_day"); val lock = booleanPreferencesKey("applock")
        val secure = booleanPreferencesKey("secure"); val sound = booleanPreferencesKey("sound"); val haptics = booleanPreferencesKey("haptics")
        val reduce = booleanPreferencesKey("reduce_motion"); val ai = booleanPreferencesKey("ai_enabled"); val aiConsent = booleanPreferencesKey("ai_consent")
        val onboarded = booleanPreferencesKey("onboarded"); val backup = longPreferencesKey("last_backup")
    }

    val flow: Flow<Settings> = context.store.data.map { p ->
        Settings(
            theme = runCatching { ThemeMode.valueOf(p[K.theme] ?: "") }.getOrDefault(ThemeMode.SYSTEM),
            notificationsEnabled = p[K.notif] ?: true,
            defaultDeliveryTime = (p[K.timeMin] ?: 540).coerceIn(0, 1439).let { LocalTime.of(it / 60, it % 60) },
            appLock = p[K.lock] ?: false, secureScreen = p[K.secure] ?: false,
            soundEnabled = p[K.sound] ?: true, hapticsEnabled = p[K.haptics] ?: true, reduceMotion = p[K.reduce] ?: false,
            aiEnabled = p[K.ai] ?: false, aiSendConsent = p[K.aiConsent] ?: false,
            onboarded = p[K.onboarded] ?: false, lastBackupAt = p[K.backup] ?: 0,
        )
    }

    suspend fun update(block: (MutablePreferences, Keys) -> Unit) { context.store.edit { block(it, Keys) } }
    object Keys {
        val theme = K.theme; val notif = K.notif; val timeMin = K.timeMin; val lock = K.lock; val secure = K.secure
        val sound = K.sound; val haptics = K.haptics; val reduce = K.reduce; val ai = K.ai; val aiConsent = K.aiConsent
        val onboarded = K.onboarded; val backup = K.backup
    }

    suspend fun setTheme(t: ThemeMode) = update { p, k -> p[k.theme] = t.name }
    suspend fun setNotifications(on: Boolean) = update { p, k -> p[k.notif] = on }
    suspend fun setDeliveryTime(t: LocalTime) = update { p, k -> p[k.timeMin] = t.hour * 60 + t.minute }
    suspend fun setAppLock(on: Boolean) = update { p, k -> p[k.lock] = on }
    suspend fun setSecureScreen(on: Boolean) = update { p, k -> p[k.secure] = on }
    suspend fun setSound(on: Boolean) = update { p, k -> p[k.sound] = on }
    suspend fun setHaptics(on: Boolean) = update { p, k -> p[k.haptics] = on }
    suspend fun setReduceMotion(on: Boolean) = update { p, k -> p[k.reduce] = on }
    suspend fun setAiEnabled(on: Boolean) = update { p, k -> p[k.ai] = on; if (!on) p[k.aiConsent] = false }
    suspend fun setAiConsent(on: Boolean) = update { p, k -> p[k.aiConsent] = on }
    suspend fun setOnboarded() = update { p, k -> p[k.onboarded] = true }
    suspend fun setLastBackup(t: Long) = update { p, k -> p[k.backup] = t }
    suspend fun clear() { context.store.edit { it.clear() } }
}
