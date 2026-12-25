package com.theunderseer.simplio.feature.attendance.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.theunderseer.simplio.feature.attendance.domain.model.AttendanceRoster
import com.theunderseer.simplio.feature.attendance.domain.model.ClassAttendanceProblem
import com.theunderseer.simplio.feature.attendance.domain.model.PackageType
import com.theunderseer.simplio.feature.attendance.domain.model.RegisteredStudent
import com.theunderseer.simplio.feature.attendance.domain.model.groupSections
import com.theunderseer.simplio.feature.attendance.resources.Res
import com.theunderseer.simplio.feature.attendance.resources.class_attendance_title
import com.theunderseer.simplio.feature.attendance.resources.class_cancel
import com.theunderseer.simplio.feature.attendance.resources.class_cancel_confirmation
import com.theunderseer.simplio.feature.attendance.resources.class_cancel_has_attendance
import com.theunderseer.simplio.feature.attendance.resources.class_cancel_title
import com.theunderseer.simplio.feature.attendance.resources.class_close
import com.theunderseer.simplio.feature.attendance.resources.class_continue
import com.theunderseer.simplio.feature.attendance.resources.class_discard
import com.theunderseer.simplio.feature.attendance.resources.class_discard_confirmation
import com.theunderseer.simplio.feature.attendance.resources.class_discard_title
import com.theunderseer.simplio.feature.attendance.resources.class_draft_stale
import com.theunderseer.simplio.feature.attendance.resources.class_independent_saved
import com.theunderseer.simplio.feature.attendance.resources.class_invalid_selection
import com.theunderseer.simplio.feature.attendance.resources.class_keep
import com.theunderseer.simplio.feature.attendance.resources.class_no_students
import com.theunderseer.simplio.feature.attendance.resources.class_reminder_unavailable
import com.theunderseer.simplio.feature.attendance.resources.class_retry
import com.theunderseer.simplio.feature.attendance.resources.class_save
import com.theunderseer.simplio.feature.attendance.resources.class_save_failed
import com.theunderseer.simplio.feature.attendance.resources.class_saving
import com.theunderseer.simplio.feature.attendance.resources.class_track_attendance
import com.theunderseer.simplio.feature.attendance.resources.class_unavailable
import com.theunderseer.simplio.shared.presentation.components.SimplioButton
import com.theunderseer.simplio.shared.presentation.components.SimplioTextButton
import org.jetbrains.compose.resources.stringResource

@Suppress("FunctionNaming")
@Composable
internal fun IosClassAttendanceScreen(
    state: ClassAttendanceUiState,
    roster: AttendanceRoster,
    controller: IosClassAttendanceController,
) {
    if (state == ClassAttendanceUiState.Closed) return
    Surface(Modifier.fillMaxSize()) {
        if (state !is ClassAttendanceUiState.Content) {
            IosClassAttendanceStatus(state, controller::close, controller::retry)
        } else {
            IosClassAttendanceContentScreen(state, roster, controller)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun IosClassAttendanceStatus(state: ClassAttendanceUiState, onClose: () -> Unit, onRetry: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(Res.string.class_track_attendance),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        when (state) {
            is ClassAttendanceUiState.LoadError -> Text(stringResource(Res.string.class_unavailable))
            ClassAttendanceUiState.ReminderUnavailable -> Text(stringResource(Res.string.class_reminder_unavailable))
            else -> CircularProgressIndicator()
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SimplioTextButton(onClick = onClose) { Text(stringResource(Res.string.class_close)) }
            if (state is ClassAttendanceUiState.LoadError) {
                SimplioButton(onClick = { onRetry(state.sessionId) }) {
                    Text(stringResource(Res.string.class_retry))
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun IosClassAttendanceContentScreen(
    state: ClassAttendanceUiState.Content,
    roster: AttendanceRoster,
    controller: IosClassAttendanceController,
) {
    val sheet = state.sheet
    val selected = state.visitsByStudent
    var confirmingCancel by remember(sheet) { mutableStateOf(false) }
    var confirmingDiscard by remember(sheet) { mutableStateOf(false) }
    val trackLater = {
        if (!state.isSaving) {
            if (state.hasDraftChanges) confirmingDiscard = true else controller.close()
        }
    }
    val onSaveClick = {
        if (!state.isSaving) {
            if (selected.isEmpty() && sheet.canCancel) {
                confirmingCancel = true
            } else {
                controller.save(selected, cancel = false)
            }
        }
    }
    val sections = remember(sheet, roster.studentGroups) { sheet.groupSections(roster.studentGroups) }
    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .testTag("ios-class-attendance-screen"),
    ) {
        IosClassAttendanceHeader(sheet.session.date.toString(), sheet.timeLabel, state.hasIndependentChanges)
        HorizontalDivider()
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (sheet.rows.isEmpty()) item { Text(stringResource(Res.string.class_no_students)) }
            classAttendanceSections(sections, selected, state.isSaving, controller::select, controller::startRenew)
        }
        if (state.problem != null || state.saveFailed) {
            Text(
                text = classProblemMessage(state.problem),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("ios-class-attendance-error"),
            )
        }
        HorizontalDivider()
        IosClassAttendanceFooter(state.isSaving, trackLater, onSaveClick)
    }
    IosClassAttendanceDialogs(
        confirmingCancel,
        confirmingDiscard,
        controller,
        onDismissCancel = { confirmingCancel = false },
        onDismissDiscard = { confirmingDiscard = false },
    )
    IosClassRenewalDialog(state, roster, controller::renewPackage, controller::dismissRenew)
}

@Suppress("FunctionNaming")
@Composable
private fun IosClassAttendanceHeader(dateLabel: String, timeLabel: String, hasIndependentChanges: Boolean) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(
            stringResource(Res.string.class_attendance_title, dateLabel),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            timeLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hasIndependentChanges) {
            Text(
                stringResource(Res.string.class_independent_saved),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun IosClassAttendanceFooter(isSaving: Boolean, onTrackLater: () -> Unit, onSave: () -> Unit) {
    Box(
        Modifier.fillMaxWidth()
            .imePadding()
            .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SimplioTextButton(onClick = onTrackLater, enabled = !isSaving) {
                Text("Track later")
            }
            SimplioButton(onClick = onSave, enabled = !isSaving) {
                Text(stringResource(if (isSaving) Res.string.class_saving else Res.string.class_save))
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun IosClassAttendanceDialogs(
    confirmingCancel: Boolean,
    confirmingDiscard: Boolean,
    controller: IosClassAttendanceController,
    onDismissCancel: () -> Unit,
    onDismissDiscard: () -> Unit,
) {
    if (confirmingCancel) {
        AlertDialog(
            onDismissRequest = onDismissCancel,
            title = { Text(stringResource(Res.string.class_cancel_title)) },
            text = { Text(stringResource(Res.string.class_cancel_confirmation)) },
            confirmButton = {
                SimplioTextButton(
                    modifier = Modifier.testTag("confirm-class-cancel"),
                    onClick = {
                        onDismissCancel()
                        controller.save(emptyMap(), cancel = true)
                    },
                ) {
                    Text(stringResource(Res.string.class_cancel))
                }
            },
            dismissButton = {
                SimplioTextButton(onClick = onDismissCancel) { Text(stringResource(Res.string.class_keep)) }
            },
        )
    }
    if (confirmingDiscard) {
        AlertDialog(
            onDismissRequest = onDismissDiscard,
            title = { Text(stringResource(Res.string.class_discard_title)) },
            text = { Text(stringResource(Res.string.class_discard_confirmation)) },
            confirmButton = {
                SimplioTextButton(
                    onClick = {
                        onDismissDiscard()
                        controller.close()
                    },
                ) { Text(stringResource(Res.string.class_discard)) }
            },
            dismissButton = {
                SimplioTextButton(onClick = onDismissDiscard) { Text(stringResource(Res.string.class_continue)) }
            },
        )
    }
}

@Suppress("FunctionNaming")
@Composable
private fun IosClassRenewalDialog(
    state: ClassAttendanceUiState.Content,
    roster: AttendanceRoster,
    onRenew: (PackageType, Int, Boolean, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val action = state.studentAction?.takeIf { it.kind == ClassStudentActionKind.RENEW }
    val row = action?.let { active -> state.sheet.rows.firstOrNull { it.student.id == active.studentId } }
    val pack = row?.studentPackage
    if (action == null || row == null || pack == null) return
    val groups = remember(roster.studentGroups, state.sheet.groupIds) {
        roster.studentGroups.filter { it.id in state.sheet.groupIds }
    }
    val error = if (action.problem == null && !action.saveFailed) null else classProblemMessage(action.problem)
    StudentPackageRenewalDialog(
        registeredStudent = RegisteredStudent(row.student, pack),
        studentGroups = groups,
        packageTypes = roster.packageTypes,
        currentDate = state.sheet.session.date,
        fixedDate = state.sheet.session.date,
        groupSchedules = roster.groupSchedules,
        isSaving = action.isSaving,
        errorMessage = error,
        onRenew = { type, _, visits, record, note -> onRenew(type, visits, record, note) },
        onDismiss = onDismiss,
    )
}

@Composable
private fun classProblemMessage(problem: ClassAttendanceProblem?): String = stringResource(
    when (problem) {
        ClassAttendanceProblem.STALE -> Res.string.class_draft_stale
        ClassAttendanceProblem.HAS_ATTENDANCE -> Res.string.class_cancel_has_attendance
        ClassAttendanceProblem.INVALID_SELECTION -> Res.string.class_invalid_selection
        ClassAttendanceProblem.UNAVAILABLE, ClassAttendanceProblem.CANCELLED -> Res.string.class_unavailable
        null -> Res.string.class_save_failed
    },
)
