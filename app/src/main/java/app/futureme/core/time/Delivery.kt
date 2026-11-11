package app.futureme.core.time

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

enum class Preset { DAYS_30, MONTHS_6, YEAR_1, YEARS_5 }

enum class Adjustment {
    NONE,
    /** Chosen wall-clock time does not exist (spring-forward gap); moved forward by the gap length. */
    GAP_SHIFTED_FORWARD,
    /** Chosen wall-clock time happens twice (fall-back); the earlier occurrence was used. */
    OVERLAP_EARLIER,
}

/** A resolved delivery moment. [deliveryAtUtc] is the authoritative, fixed instant. */
data class DeliveryPlan(
    val deliveryAtUtc: Instant,
    val zone: ZoneId,
    val requestedLocal: LocalDateTime,
    val effectiveLocal: LocalDateTime,
    val adjustment: Adjustment,
)

sealed interface PlanValidation {
    data object Valid : PlanValidation
    data object NotInFuture : PlanValidation
    data object TooFarAway : PlanValidation
}

object DeliveryPlanner {
    val DEFAULT_TIME: LocalTime = LocalTime.of(9, 0)
    private const val MAX_YEARS_AHEAD = 100L

    /** Calendar date for a preset, counted from [today]. Month-end and leap days clamp (Aug 31 + 6m = Feb 28/29). */
    fun presetDate(preset: Preset, today: LocalDate): LocalDate = when (preset) {
        Preset.DAYS_30 -> today.plusDays(30)
        Preset.MONTHS_6 -> today.plusMonths(6)
        Preset.YEAR_1 -> today.plusYears(1)
        Preset.YEARS_5 -> today.plusYears(5)
    }

    /**
     * Resolves a local date and time in [zone] to a fixed instant.
     *  - Gap (e.g. 02:30 on spring-forward day): moved forward by the gap length (-> 03:30).
     *  - Overlap (e.g. 01:30 on fall-back day): the earlier of the two occurrences.
     */
    fun resolve(date: LocalDate, time: LocalTime, zone: ZoneId): DeliveryPlan {
        val requested = LocalDateTime.of(date, time)
        val zdt = ZonedDateTime.ofLocal(requested, zone, null)
        val effective = zdt.toLocalDateTime()
        val adjustment = when {
            effective != requested -> Adjustment.GAP_SHIFTED_FORWARD
            zone.rules.getValidOffsets(requested).size == 2 -> Adjustment.OVERLAP_EARLIER
            else -> Adjustment.NONE
        }
        return DeliveryPlan(zdt.toInstant(), zone, requested, effective, adjustment)
    }

    fun resolvePreset(preset: Preset, time: LocalTime, zone: ZoneId, now: Instant): DeliveryPlan =
        resolve(presetDate(preset, now.atZone(zone).toLocalDate()), time, zone)

    /** The instant must be strictly after [now]: delivery exactly at "now" is rejected. */
    fun validate(plan: DeliveryPlan, now: Instant): PlanValidation = when {
        !plan.deliveryAtUtc.isAfter(now) -> PlanValidation.NotInFuture
        plan.deliveryAtUtc.isAfter(now.atZone(ZoneId.of("UTC")).plusYears(MAX_YEARS_AHEAD).toInstant()) -> PlanValidation.TooFarAway
        else -> PlanValidation.Valid
    }
}

data class Remaining(val days: Long, val hours: Int, val minutes: Int, val totalSeconds: Long) {
    val isDue: Boolean get() = totalSeconds <= 0
}

object Countdown {
    /** Always computed from the authoritative instant; never stored. Due when now >= delivery. */
    fun remaining(now: Instant, deliveryAtUtc: Instant): Remaining {
        val d = Duration.between(now, deliveryAtUtc)
        if (d.isZero || d.isNegative) return Remaining(0, 0, 0, 0)
        val total = d.seconds
        return Remaining(total / 86_400, ((total % 86_400) / 3_600).toInt(), ((total % 3_600) / 60).toInt(), total)
    }

    /** 0f at sealing, 1f at delivery. */
    fun progress(sealedAt: Instant, deliveryAtUtc: Instant, now: Instant): Float {
        val total = Duration.between(sealedAt, deliveryAtUtc).toMillis()
        if (total <= 0) return 1f
        val done = Duration.between(sealedAt, now).toMillis()
        return (done.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
    }

    fun isDue(now: Instant, deliveryAtUtc: Instant): Boolean = !now.isBefore(deliveryAtUtc)
}
