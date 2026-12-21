package com.theunderseer.simplio.feature.attendance.domain.schedule

import com.theunderseer.simplio.feature.attendance.domain.model.ClassSchedule
import com.theunderseer.simplio.feature.attendance.domain.model.ClassSession
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.offsetAt
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A witnessed collision between distinct series, not between groups sharing one series. */
data class ScheduleOverlap(
    val first: ClassSchedule,
    val second: ClassSchedule,
    val firstSession: ClassSession,
    val secondSession: ClassSession,
)

suspend fun findScheduleOverlap(candidate: ClassSchedule, existing: List<ClassSchedule>): ScheduleOverlap? {
    if (candidate.archivedAt != null) return null
    for (other in existing.filter { it.archivedAt == null }) {
        if (candidate.id == other.id) continue
        currentCoroutineContext().ensureActive()
        // Within one zone, disjoint wall-time intervals cannot collide, including across DST changes.
        if (candidate.timeZoneId == other.timeZoneId &&
            candidate.slots.none { a ->
                other.slots.any { b ->
                    a.dayOfWeek == b.dayOfWeek && a.startsAt < b.endsAt && b.startsAt < a.endsAt
                }
            }
        ) {
            continue
        }
        for (date in scheduleOverlapProbeDates(candidate, other)) {
            currentCoroutineContext().ensureActive()
            val first = candidate.sessionsBetween(date, date)
            if (first.isEmpty()) continue
            // A simultaneous class can fall on a different local date across the date line.
            val second = other.sessionsBetween(date.minus(DatePeriod(days = 2)), date.plus(DatePeriod(days = 2)))
            for (a in first) {
                val b = second.firstOrNull { a.startsAt < it.endsAt && it.startsAt < a.endsAt }
                if (b != null) return ScheduleOverlap(candidate, other, a, b)
            }
        }
    }
    return null
}

suspend fun findScheduleOverlaps(schedules: List<ClassSchedule>): List<ScheduleOverlap> {
    val result = mutableListOf<ScheduleOverlap>()
    val distinct = schedules.distinctBy { it.id }.sortedBy { it.id }
    distinct.forEachIndexed { index, schedule ->
        for (other in distinct.drop(index + 1)) {
            findScheduleOverlap(schedule, listOf(other))?.let { result += it }
        }
    }
    return result
}

/** Probe two weekly patterns at their boundaries and whenever either zone's UTC offset changes. */
internal expect fun scheduleOverlapProbeDates(first: ClassSchedule, second: ClassSchedule): Sequence<LocalDate>

private data class TransitionSignature(
    val firstBeforeOffsetSeconds: Int,
    val firstAfterOffsetSeconds: Int,
    val secondBeforeOffsetSeconds: Int,
    val secondAfterOffsetSeconds: Int,
    val firstLocalDayOfWeek: DayOfWeek,
    val firstLocalSecondOfDay: Int,
)

internal fun scheduleProbeWindows(
    firstZone: TimeZone,
    secondZone: TimeZone,
    lower: Instant,
    upper: Instant,
    nextTransition: (Instant) -> Instant?,
): Sequence<LocalDate> = sequence {
    var cursor = lower
    var lastDate: LocalDate? = null
    val seenSignatures = mutableSetOf<TransitionSignature>()
    val finalDate = upper.toLocalDateTime(firstZone).date.plus(DatePeriod(days = 1))
    while (cursor < upper) {
        val localCursor = cursor.toLocalDateTime(firstZone)
        var date = localCursor.date.minus(DatePeriod(days = 1))
        // Two weeks cover both weekly schedules and dates on either side of an offset transition.
        val end = minOf(date.plus(DatePeriod(days = 15)), finalDate)
        val isBoundary = lastDate == null || end >= finalDate
        val before = cursor - 1.seconds
        val signature = TransitionSignature(
            firstBeforeOffsetSeconds = firstZone.offsetAt(before).totalSeconds,
            firstAfterOffsetSeconds = firstZone.offsetAt(cursor).totalSeconds,
            secondBeforeOffsetSeconds = secondZone.offsetAt(before).totalSeconds,
            secondAfterOffsetSeconds = secondZone.offsetAt(cursor).totalSeconds,
            firstLocalDayOfWeek = localCursor.dayOfWeek,
            firstLocalSecondOfDay = localCursor.time.toSecondOfDay(),
        )
        if (isBoundary || seenSignatures.add(signature)) {
            while (date <= end) {
                if (lastDate?.let { date > it } != false) {
                    yield(date)
                    lastDate = date
                }
                date = date.plus(DatePeriod(days = 1))
            }
        }
        cursor = nextTransition(cursor)?.takeIf { it > cursor } ?: break
    }
}
