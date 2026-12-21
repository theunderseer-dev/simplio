package com.theunderseer.simplio.feature.attendance.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.theunderseer.simplio.feature.attendance.domain.model.AttendanceRoster
import kotlin.time.Instant

@Suppress("FunctionNaming")
@Composable
internal fun IosRosterActionDialog(
    studentId: Int?,
    roster: AttendanceRoster,
    now: Instant,
    onEdit: suspend (AttendanceRosterEdit) -> String?,
    onDismiss: () -> Unit,
) {
    if (studentId == null) return
    val selected = remember(roster, now, studentId) {
        roster.toRows(now).firstOrNull { it.registeredStudent.student.id == studentId }
    }
    if (selected == null) {
        LaunchedEffect(studentId) { onDismiss() }
    } else {
        AttendanceRosterActionDialog(selected, roster, now, onEdit, onDismiss)
    }
}
