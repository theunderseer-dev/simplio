package com.theunderseer.simplio.feature.attendance.data.local.sync

import com.theunderseer.simplio.feature.attendance.data.sync.AttendanceCloudDocument
import com.theunderseer.simplio.feature.attendance.data.sync.ConflictLocalSnapshot
import com.theunderseer.simplio.feature.attendance.domain.schedule.DefaultClassSchedule

/** A decision and all affected student versions are selected together, never cancelled plus attended. */
internal fun sessionConflictGroups(
    device: List<AttendanceCloudDocument>,
    server: List<AttendanceCloudDocument>,
    local: ConflictLocalSnapshot,
): Map<String, String> {
    val known = local.records.associateBy { it.entityType to it.cloudId }
    val pending = local.pending.filter { it.entityType == SyncEntityType.CLASS_SESSION }.map { it.cloudId }.toSet()
    val changed = server.filter {
        it.type == SyncEntityType.CLASS_SESSION &&
            known[it.key]?.serverUpdateTime != it.updateTime
    }.map { it.cloudId }.toSet()
    val decisions = (device + server).filter {
        it.type == SyncEntityType.CLASS_SESSION &&
            !it.isDeleted &&
            it.cloudId in pending + changed
    }.distinctBy { it.cloudId }
    val decisionIds = decisions.mapTo(HashSet(decisions.size)) { it.cloudId }
    val decisionsByDayAndSchedule = decisions.groupBy { it.integer("dateEpochDay") to it.string("scheduleId") }
    val parents = mutableMapOf<String, String>()
    fun root(value: String): String {
        val parent = parents[value] ?: return value
        return root(parent).also { parents[value] = it }
    }
    fun join(a: String, b: String) {
        val x = root(a)
        val y = root(b)
        if (x != y) parents[maxOf(x, y)] = minOf(x, y)
    }
    listOf(device, server).forEach { documents ->
        joinSessionLinksForSnapshot(documents, decisionIds, decisionsByDayAndSchedule, ::join)
    }
    // Group deletion and series retirement choose a complete group/student graph in both directions.
    val rows = device + server
    val deletedGroups = rows.filter {
        it.type == SyncEntityType.STUDENT_GROUP && it.isDeleted
    }.mapTo(HashSet()) { it.cloudId }
    val retiredSchedules = rows.filter {
        it.type == SyncEntityType.CLASS_SCHEDULE && !it.isDeleted && "archivedAtEpochMillis" in it.fields
    }.mapTo(HashSet()) { it.cloudId }
    val groups = rows.filter { it.type == SyncEntityType.STUDENT_GROUP && !it.isDeleted }
    val retiredGroupIds = HashSet<String>()
    groups.forEach { group ->
        val schedules = group.scheduleIds() ?: listOf(DefaultClassSchedule.ID)
        schedules.filter { it in retiredSchedules }.forEach {
            retiredGroupIds += group.cloudId
            join("schedule:$it", "group:${group.cloudId}")
        }
    }
    rows.filter { it.type == SyncEntityType.STUDENT && !it.isDeleted }.forEach { student ->
        val groupId = student.string("groupId")
        if (groupId in deletedGroups || groupId in retiredGroupIds) {
            join("group:$groupId", "student:${student.cloudId}")
        }
    }
    rows.filter { it.type == SyncEntityType.CLASS_SESSION && !it.isDeleted }.forEach { decision ->
        val scheduleId = decision.string("scheduleId")
        if (scheduleId in retiredSchedules) join("schedule:$scheduleId", "class:${decision.cloudId}")
    }
    return parents.keys.toList().associateWith(::root)
}

private fun joinSessionLinksForSnapshot(
    documents: List<AttendanceCloudDocument>,
    decisionIds: Set<String>,
    decisionsByDayAndSchedule: Map<Pair<Long, String>, List<AttendanceCloudDocument>>,
    join: (String, String) -> Unit,
) {
    val packages = documents.filter { it.type == SyncEntityType.STUDENT_PACKAGE && !it.isDeleted }
        .associateBy { it.cloudId }
    val students = documents.filter { it.type == SyncEntityType.STUDENT && !it.isDeleted }
        .associateBy { it.cloudId }
    val groups = documents.filter { it.type == SyncEntityType.STUDENT_GROUP && !it.isDeleted }
        .associateBy { it.cloudId }
    joinPackageExtensions(packages, decisionIds, join)
    joinAttendanceLinks(documents, packages, students, groups, decisionIds, decisionsByDayAndSchedule, join)
}

private fun joinPackageExtensions(
    packages: Map<String, AttendanceCloudDocument>,
    decisionIds: Set<String>,
    join: (String, String) -> Unit,
) {
    packages.values.forEach { pack ->
        val studentId = pack.string("studentId")
        pack.validityExtensions().keys.forEach { sessionId ->
            if (sessionId in decisionIds) join("class:$sessionId", "student:$studentId")
        }
    }
}

private fun joinAttendanceLinks(
    documents: List<AttendanceCloudDocument>,
    packages: Map<String, AttendanceCloudDocument>,
    students: Map<String, AttendanceCloudDocument>,
    groups: Map<String, AttendanceCloudDocument>,
    decisionIds: Set<String>,
    decisionsByDayAndSchedule: Map<Pair<Long, String>, List<AttendanceCloudDocument>>,
    join: (String, String) -> Unit,
) {
    documents.filter { it.type == SyncEntityType.ATTENDANCE && !it.isDeleted }.forEach { attendance ->
        val student = packages[attendance.string("packageId")]?.string("studentId") ?: return@forEach
        val explicitSessionId = if (attendance.fields["sessionId"] != null) attendance.string("sessionId") else null
        if (explicitSessionId != null) {
            if (explicitSessionId in decisionIds) join("class:$explicitSessionId", "student:$student")
            return@forEach
        }
        val group = students[student]?.string("groupId")?.let(groups::get)
        val ids = group?.scheduleIds() ?: listOf(DefaultClassSchedule.ID)
        val epochDay = attendance.integer("attendedOnEpochDay")
        ids.forEach { scheduleId ->
            decisionsByDayAndSchedule[epochDay to scheduleId]?.forEach { decision ->
                join("class:${decision.cloudId}", "student:$student")
            }
        }
    }
}
