package app.futureme.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutosaverTest {
    @Test fun debouncesToLatestValue() = runTest {
        val saved = mutableListOf<String>()
        val a = Autosaver<String>(backgroundScope, 500) { saved += it }
        a.submit("a"); advanceTimeBy(200); a.submit("ab"); advanceTimeBy(200); a.submit("abc")
        advanceTimeBy(499); runCurrent(); assertTrue(saved.isEmpty())
        advanceTimeBy(2); runCurrent()
        assertEquals(listOf("abc"), saved)
        assertTrue(a.state.value is SaveState.Saved)
        assertFalse(a.hasUnsaved)
    }

    @Test fun failureKeepsValueAndRetries() = runTest {
        var calls = 0
        val saved = mutableListOf<String>()
        val a = Autosaver<String>(backgroundScope, 100, listOf(1000, 2000)) { if (++calls < 3) error("disk full") else saved += it }
        a.submit("precious text")
        advanceTimeBy(101); runCurrent()
        assertTrue(a.state.value is SaveState.Failed); assertTrue(a.hasUnsaved)
        advanceTimeBy(1001); runCurrent()
        assertTrue(a.state.value is SaveState.Failed)
        advanceTimeBy(2001); runCurrent()
        assertEquals(listOf("precious text"), saved)
        assertTrue(a.state.value is SaveState.Saved)
    }

    @Test fun newerValueDuringFailureWins() = runTest {
        var fail = true
        val saved = mutableListOf<String>()
        val a = Autosaver<String>(backgroundScope, 100, listOf(5000)) { if (fail) error("x") else saved += it }
        a.submit("v1"); advanceTimeBy(101); runCurrent()
        a.submit("v2"); fail = false
        advanceTimeBy(6_000); runCurrent()
        assertEquals("v2", saved.last())
        assertFalse(a.hasUnsaved)
    }

    @Test fun keepsRetryingAfterRetryListExhausted() = runTest {
        var calls = 0
        val saved = mutableListOf<String>()
        val a = Autosaver<String>(backgroundScope, 10, listOf(100)) { if (++calls < 5) error("x") else saved += it }
        a.submit("v"); advanceTimeBy(10_000); runCurrent()
        assertEquals(listOf("v"), saved)
    }

    @Test fun flushNowSavesImmediately() = runTest {
        val saved = mutableListOf<String>()
        val a = Autosaver<String>(backgroundScope, 10_000) { saved += it }
        a.submit("x"); a.flushNow()
        assertEquals(listOf("x"), saved)
    }

    @Test fun flushWithNothingPendingIsNoop() = runTest {
        var n = 0
        val a = Autosaver<String>(backgroundScope) { n++ }
        a.flushNow(); assertEquals(0, n)
    }
}
