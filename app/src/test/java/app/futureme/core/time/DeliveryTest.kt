package app.futureme.core.time

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class DeliveryTest {
    private val ny = ZoneId.of("America/New_York")
    private val kolkata = ZoneId.of("Asia/Kolkata")

    @Test fun presetsAreCalendarBased() {
        val d = LocalDate.of(2026, 11, 7)
        assertEquals(LocalDate.of(2026, 12, 7), DeliveryPlanner.presetDate(Preset.DAYS_30, d))
        assertEquals(LocalDate.of(2027, 5, 7), DeliveryPlanner.presetDate(Preset.MONTHS_6, d))
        assertEquals(LocalDate.of(2027, 11, 7), DeliveryPlanner.presetDate(Preset.YEAR_1, d))
        assertEquals(LocalDate.of(2031, 11, 7), DeliveryPlanner.presetDate(Preset.YEARS_5, d))
    }

    @Test fun monthEndClamps() {
        assertEquals(LocalDate.of(2027, 2, 28), DeliveryPlanner.presetDate(Preset.MONTHS_6, LocalDate.of(2026, 8, 31)))
        assertEquals(LocalDate.of(2028, 2, 29), DeliveryPlanner.presetDate(Preset.MONTHS_6, LocalDate.of(2027, 8, 31)))
    }

    @Test fun leapDayPlusYears() {
        assertEquals(LocalDate.of(2025, 2, 28), DeliveryPlanner.presetDate(Preset.YEAR_1, LocalDate.of(2024, 2, 29)))
        assertEquals(LocalDate.of(2029, 2, 28), DeliveryPlanner.presetDate(Preset.YEARS_5, LocalDate.of(2024, 2, 29)))
    }

    @Test fun defaultTimeIsNineAm() = assertEquals(LocalTime.of(9, 0), DeliveryPlanner.DEFAULT_TIME)

    @Test fun plainResolutionKolkata() {
        val p = DeliveryPlanner.resolve(LocalDate.of(2027, 1, 1), LocalTime.of(9, 0), kolkata)
        assertEquals(Instant.parse("2027-01-01T03:30:00Z"), p.deliveryAtUtc)
        assertEquals(Adjustment.NONE, p.adjustment)
        assertEquals(p.requestedLocal, p.effectiveLocal)
    }

    @Test fun springForwardGapMovesForwardByGap() {
        // 2026-03-08 02:30 does not exist in New York; clocks jump 02:00 -> 03:00
        val p = DeliveryPlanner.resolve(LocalDate.of(2026, 3, 8), LocalTime.of(2, 30), ny)
        assertEquals(Adjustment.GAP_SHIFTED_FORWARD, p.adjustment)
        assertEquals(LocalDateTime.of(2026, 3, 8, 3, 30), p.effectiveLocal)
        assertEquals(Instant.parse("2026-03-08T07:30:00Z"), p.deliveryAtUtc)
    }

    @Test fun fallBackOverlapPicksEarlier() {
        // 2026-11-01 01:30 occurs twice in New York (EDT then EST): earlier = EDT (-04:00)
        val p = DeliveryPlanner.resolve(LocalDate.of(2026, 11, 1), LocalTime.of(1, 30), ny)
        assertEquals(Adjustment.OVERLAP_EARLIER, p.adjustment)
        assertEquals(Instant.parse("2026-11-01T05:30:00Z"), p.deliveryAtUtc)
    }

    @Test fun halfHourGapZone() {
        // Lord Howe Island has a 30-minute DST shift
        val lh = ZoneId.of("Australia/Lord_Howe")
        val p = DeliveryPlanner.resolve(LocalDate.of(2026, 10, 4), LocalTime.of(2, 15), lh)
        assertEquals(Adjustment.GAP_SHIFTED_FORWARD, p.adjustment)
        assertEquals(LocalDateTime.of(2026, 10, 4, 2, 45), p.effectiveLocal)
    }

    @Test fun instantIsFixedRegardlessOfLaterZone() {
        val p = DeliveryPlanner.resolve(LocalDate.of(2027, 6, 1), LocalTime.of(9, 0), kolkata)
        // "traveling" changes only how the instant is displayed, never the instant
        assertEquals(p.deliveryAtUtc, p.deliveryAtUtc.atZone(ny).toInstant())
        assertEquals(LocalDateTime.of(2027, 5, 31, 23, 30), p.deliveryAtUtc.atZone(ny).toLocalDateTime())
    }

    @Test fun presetUsesLocalTodayInZone() {
        // 2026-11-07T20:00Z is already Nov 8 in Kolkata (01:30)
        val now = Instant.parse("2026-11-07T20:00:00Z")
        val p = DeliveryPlanner.resolvePreset(Preset.DAYS_30, LocalTime.of(9, 0), kolkata, now)
        assertEquals(LocalDate.of(2026, 12, 8), p.effectiveLocal.toLocalDate())
    }

    @Test fun validationBoundaries() {
        val now = Instant.parse("2026-11-07T00:00:00Z")
        fun plan(i: Instant) = DeliveryPlan(i, ZoneOffset.UTC, LocalDateTime.MIN, LocalDateTime.MIN, Adjustment.NONE)
        assertEquals(PlanValidation.NotInFuture, DeliveryPlanner.validate(plan(now.minusSeconds(1)), now))
        assertEquals(PlanValidation.NotInFuture, DeliveryPlanner.validate(plan(now), now))
        assertEquals(PlanValidation.Valid, DeliveryPlanner.validate(plan(now.plusSeconds(1)), now))
        assertEquals(PlanValidation.TooFarAway, DeliveryPlanner.validate(plan(now.plus(Duration.ofDays(365L * 101))), now))
    }

    @Test fun countdownSplitsPartsAndIsDueAtBoundary() {
        val d = Instant.parse("2026-11-10T12:30:00Z")
        val r = Countdown.remaining(Instant.parse("2026-11-07T10:00:00Z"), d)
        assertEquals(3L, r.days); assertEquals(2, r.hours); assertEquals(30, r.minutes)
        assertFalse(r.isDue)
        assertTrue(Countdown.remaining(d, d).isDue)
        assertTrue(Countdown.remaining(d.plusSeconds(5), d).isDue)
        assertTrue(Countdown.isDue(d, d)); assertFalse(Countdown.isDue(d.minusMillis(1), d))
    }

    @Test fun progressClamps() {
        val s = Instant.parse("2026-01-01T00:00:00Z"); val d = Instant.parse("2026-01-11T00:00:00Z")
        assertEquals(0f, Countdown.progress(s, d, s.minusSeconds(10)), 0f)
        assertEquals(0.5f, Countdown.progress(s, d, Instant.parse("2026-01-06T00:00:00Z")), 0.001f)
        assertEquals(1f, Countdown.progress(s, d, d.plusSeconds(1)), 0f)
        assertEquals(1f, Countdown.progress(d, d, d), 0f)
    }
}
