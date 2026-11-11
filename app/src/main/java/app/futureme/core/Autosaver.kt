package app.futureme.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface SaveState {
    data object Idle : SaveState
    data object Dirty : SaveState
    data object Saving : SaveState
    data class Saved(val version: Long) : SaveState
    /** The latest text is still held in memory and will be retried; nothing is discarded. */
    data class Failed(val message: String, val attempts: Int) : SaveState
}

/**
 * Debounced autosave that never drops the latest value. If [save] fails, the value stays pending and is
 * retried with backoff; a newer submit supersedes it. [flushNow] saves immediately (call from onStop).
 */
class Autosaver<T : Any>(
    private val scope: CoroutineScope,
    private val debounceMs: Long = 800,
    private val retryDelaysMs: List<Long> = listOf(1_000, 3_000, 10_000),
    private val save: suspend (T) -> Unit,
) {
    private val _state = MutableStateFlow<SaveState>(SaveState.Idle)
    val state: StateFlow<SaveState> = _state.asStateFlow()

    private val lock = Any()
    private var latest: T? = null
    private var version = 0L
    private var debounceJob: Job? = null
    private val saveMutex = Mutex()

    val hasUnsaved: Boolean get() = synchronized(lock) { latest != null }

    fun submit(value: T) {
        synchronized(lock) { latest = value; version++ }
        _state.value = SaveState.Dirty
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(debounceMs)
            scope.launch { flushLoop() }
        }
    }

    suspend fun flushNow() {
        debounceJob?.cancel()
        flushLoop()
    }

    private suspend fun flushLoop() {
        saveMutex.withLock {
            var attempt = 0
            while (true) {
                val (value, ver) = synchronized(lock) { latest to version }
                if (value == null) return
                _state.value = SaveState.Saving
                try {
                    save(value)
                    synchronized(lock) { if (version == ver) latest = null }
                    _state.value = SaveState.Saved(ver)
                    if (synchronized(lock) { latest == null }) return
                    attempt = 0
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.value = SaveState.Failed(e.message ?: e.javaClass.simpleName, attempt + 1)
                    val wait = retryDelaysMs.getOrElse(attempt) { retryDelaysMs.lastOrNull() ?: 5_000 }
                    attempt++
                    if (attempt > retryDelaysMs.size) {
                        // keep trying in the background at the longest interval; value remains in memory
                        debounceJob = scope.launch { delay(wait); flushLoop() }
                        return
                    }
                    delay(wait)
                }
            }
        }
    }
}
