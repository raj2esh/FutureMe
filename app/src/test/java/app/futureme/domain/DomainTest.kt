package app.futureme.domain

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class DomainTest {
    private val delivery = Instant.parse("2027-01-01T00:00:00Z")

    @Test fun allowedTransitions() {
        assertEquals(CapsuleStatus.SEALED, CapsuleStateMachine.next(CapsuleStatus.DRAFT, CapsuleEvent.SEAL))
        assertEquals(CapsuleStatus.READY_TO_OPEN, CapsuleStateMachine.next(CapsuleStatus.SEALED, CapsuleEvent.BECOME_READY))
        assertEquals(CapsuleStatus.OPENED, CapsuleStateMachine.next(CapsuleStatus.READY_TO_OPEN, CapsuleEvent.OPEN))
    }

    @Test fun everyOtherTransitionIsRejected() {
        val allowed = setOf(
            CapsuleStatus.DRAFT to CapsuleEvent.SEAL, CapsuleStatus.SEALED to CapsuleEvent.BECOME_READY, CapsuleStatus.READY_TO_OPEN to CapsuleEvent.OPEN,
        )
        for (s in CapsuleStatus.values()) for (e in CapsuleEvent.values()) {
            if (s to e !in allowed) assertNull("$s + $e", CapsuleStateMachine.next(s, e))
        }
    }

    @Test fun sealedCapsuleCannotBeOpenedEarly() {
        assertFalse(CapsuleStateMachine.canOpen(CapsuleStatus.SEALED, delivery, delivery.minusSeconds(1)))
        assertTrue(CapsuleStateMachine.canOpen(CapsuleStatus.SEALED, delivery, delivery))
        assertTrue(CapsuleStateMachine.canOpen(CapsuleStatus.READY_TO_OPEN, delivery, delivery))
        assertFalse(CapsuleStateMachine.canOpen(CapsuleStatus.OPENED, delivery, delivery.plusSeconds(9)))
        assertFalse(CapsuleStateMachine.canOpen(CapsuleStatus.DRAFT, null, delivery))
    }

    @Test fun effectiveStatusIsReadyWhenDueEvenIfJobDidNotRun() {
        assertEquals(CapsuleStatus.READY_TO_OPEN, CapsuleStateMachine.effective(CapsuleStatus.SEALED, delivery, delivery))
        assertEquals(CapsuleStatus.SEALED, CapsuleStateMachine.effective(CapsuleStatus.SEALED, delivery, delivery.minusMillis(1)))
        assertEquals(CapsuleStatus.OPENED, CapsuleStateMachine.effective(CapsuleStatus.OPENED, delivery, delivery.plusSeconds(1)))
    }

    @Test fun editingRules() {
        assertTrue(CapsuleStateMachine.canEdit(CapsuleStatus.DRAFT, false))
        assertFalse(CapsuleStateMachine.canEdit(CapsuleStatus.SEALED, false))
        assertTrue(CapsuleStateMachine.canEdit(CapsuleStatus.SEALED, true))
        assertFalse(CapsuleStateMachine.canEdit(CapsuleStatus.READY_TO_OPEN, true))
        assertFalse(CapsuleStateMachine.canEdit(CapsuleStatus.OPENED, true))
    }

    @Test fun letterContentJsonRoundTrip() {
        val c = LetterContent("**hi**\n- a", Mood.HOPEFUL, 27, "grad student", "g", "w", "e", "hc", "hs")
        assertEquals(c, LetterContent.fromJson(c.toJson()))
        val minimal = LetterContent()
        assertEquals(minimal, LetterContent.fromJson(minimal.toJson()))
        assertTrue(minimal.isBlank); assertFalse(c.isBlank)
    }

    @Test fun reflectionJsonRoundTripAndSkippableQuestions() {
        val a = ReflectionAnswers(whatChanged = "a lot", currentMood = Mood.CALM, goalMarks = mapOf("learn piano" to GoalMark.IN_PROGRESS))
        assertEquals(a, ReflectionAnswers.fromJson(a.toJson()))
        assertTrue(ReflectionAnswers().isBlank)
        assertFalse(a.isBlank)
    }

    @Test fun goalMarksHaveNoFailureValue() {
        assertTrue(GoalMark.values().none { it.name.contains("FAIL", true) || it.label.contains("fail", true) })
    }
}
