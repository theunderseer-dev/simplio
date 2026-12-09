package com.theunderseer.simplio.feature.attendance.data.local.sync

import com.theunderseer.simplio.feature.attendance.data.sync.AttendanceCloudDocument

internal class ConflictLookup(documents: Iterable<AttendanceCloudDocument>) {
    val groupsById: Map<String, AttendanceCloudDocument>
    val schedulesById: Map<String, AttendanceCloudDocument>

    init {
        val groups = HashMap<String, AttendanceCloudDocument>()
        val schedules = HashMap<String, AttendanceCloudDocument>()
        for (doc in documents) {
            when (doc.type) {
                SyncEntityType.STUDENT_GROUP -> groups.getOrPut(doc.cloudId) { doc }
                SyncEntityType.CLASS_SCHEDULE -> schedules.getOrPut(doc.cloudId) { doc }
                else -> Unit
            }
        }
        groupsById = groups
        schedulesById = schedules
    }
}
