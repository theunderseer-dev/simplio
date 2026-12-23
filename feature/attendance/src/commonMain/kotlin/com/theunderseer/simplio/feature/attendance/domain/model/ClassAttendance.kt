package com.theunderseer.simplio.feature.attendance.domain.model

enum class ClassSessionStatus { UNRECORDED, HELD, CANCELLED }

data class ClassAttendanceRow(
    val student: Student,
    val studentPackage: StudentPackage?,
    val recordedVisitCount: Int,
    val canRecord: Boolean,
    val canRenew: Boolean,
) {
    val maximumVisitCount: Int get() = studentPackage?.let {
        minOf(it.packageType.maxVisitsPerAttendance, it.remainingClasses + recordedVisitCount)
    } ?: 0
}

/** An immutable snapshot used to reject stale saves without losing the user's draft. */
data class ClassAttendanceSheet(
    val session: ClassSession,
    val timeLabel: String,
    val rows: List<ClassAttendanceRow>,
    val groupIds: Set<Int>,
) {
    val canCancel: Boolean get() = rows.none { it.recordedVisitCount > 0 }
}

enum class ClassAttendanceProblem { UNAVAILABLE, STALE, INVALID_SELECTION, HAS_ATTENDANCE, CANCELLED }
class ClassAttendanceFailure(val problem: ClassAttendanceProblem) : IllegalStateException()

data class ClassAttendanceGroupSection(val group: StudentGroup?, val rows: List<ClassAttendanceRow>)

/** Orders class rows by the main screen's [studentGroups] order, keeping any unknown group rows last. */
fun ClassAttendanceSheet.groupSections(studentGroups: List<StudentGroup>): List<ClassAttendanceGroupSection> {
    if (rows.isEmpty()) return emptyList()
    val byGroup = rows.groupBy { it.student.groupId }
    val knownIds = studentGroups.mapTo(mutableSetOf()) { it.id }
    val ordered = studentGroups.mapNotNull { group ->
        byGroup[group.id]?.takeIf { it.isNotEmpty() }?.let { ClassAttendanceGroupSection(group, it) }
    }
    val ungrouped = rows.filterNot { it.student.groupId in knownIds }
    return if (ungrouped.isEmpty()) ordered else ordered + ClassAttendanceGroupSection(null, ungrouped)
}
