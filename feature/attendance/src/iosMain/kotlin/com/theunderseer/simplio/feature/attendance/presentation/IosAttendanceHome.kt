package com.theunderseer.simplio.feature.attendance.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.theunderseer.simplio.feature.attendance.data.local.database.AttendanceDatabase
import com.theunderseer.simplio.feature.attendance.data.local.repository.RoomAttendanceRoster
import com.theunderseer.simplio.feature.attendance.data.sync.AttendanceSyncCoordinator
import com.theunderseer.simplio.feature.attendance.data.sync.AttendanceSyncStatus
import com.theunderseer.simplio.feature.attendance.domain.usecase.ClassStudentActionsUseCase
import com.theunderseer.simplio.feature.attendance.domain.usecase.UpdateStudentNoteUseCase
import com.theunderseer.simplio.feature.attendance.presentation.sync.AttendanceSyncNotice
import com.theunderseer.simplio.feature.attendance.resources.Res
import com.theunderseer.simplio.feature.attendance.resources.ios_note_save_failed
import com.theunderseer.simplio.feature.attendance.resources.ios_student_unavailable
import com.theunderseer.simplio.feature.attendance.resources.roster_error
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.koin.core.Koin
import kotlin.time.Clock

@Suppress("FunctionNaming") // Compose UI functions use PascalCase.
@Composable
fun IosAttendanceHome(
    database: AttendanceDatabase?,
    sync: AttendanceSyncCoordinator?,
    dependencies: Koin?,
    loadFailed: Boolean,
    onRetry: () -> Unit,
    onSignOut: () -> Unit,
    reminderSessionId: String? = null,
    onReminderHandled: () -> Unit = {},
    additionalOptions: (@Composable (dismiss: () -> Unit) -> Unit)? = null,
) {
    val now by remember { attendanceClockTicks(Clock.System) }.collectAsState(initial = Clock.System.now())
    var state by remember(database, loadFailed) {
        mutableStateOf<AttendanceRosterState>(
            if (loadFailed) AttendanceRosterState.Error(Res.string.roster_error) else AttendanceRosterState.Loading,
        )
    }
    var session by remember(database) { mutableStateOf<IosRosterSession?>(null) }
    var rosterShown by remember(database, loadFailed) { mutableStateOf(false) }

    LaunchedEffect(database, sync, dependencies, loadFailed) {
        observeRosterState(
            database = database,
            sync = sync,
            dependencies = dependencies,
            loadFailed = loadFailed,
            onSession = { session = it },
            onState = { state = it },
        )
    }

    val current = session
    val syncStatus = current?.sync?.status?.collectAsState()?.value
    val screenState = resolveRosterScreenState(state, rosterShown, syncStatus)
    val showRoster = screenState is AttendanceRosterState.Content
    LaunchedEffect(database, loadFailed, showRoster) {
        if (showRoster) rosterShown = true
    }
    val classAttendanceState = current?.classAttendance?.state?.collectAsState()?.value
        ?: ClassAttendanceUiState.Closed
    LaunchedEffect(current, reminderSessionId) {
        if (current != null &&
            reminderSessionId != null &&
            current.classAttendance.openFromReminder(reminderSessionId)
        ) {
            onReminderHandled()
        }
    }
    AttendanceRosterScreen(
        state = screenState,
        now = now,
        onRefresh = { if (current == null) onRetry() else current.sync.retry() },
        onSignOut = onSignOut,
        onEdit = { edit ->
            if (current == null) "Attendance isn't ready. Try again." else current.apply(edit)
        },
        creation = current?.creation,
        onDeleteStudent = current?.deleteStudent,
        syncNotice = { if (current != null) AttendanceSyncNotice(current.sync) },
        isRefreshing = showRoster && syncStatus == AttendanceSyncStatus.Syncing,
        onUpdateStudentNote = current?.updateNote,
        additionalOptions = additionalOptions,
    )
    val roster = (screenState as? AttendanceRosterState.Content)?.roster
    if (current != null && roster != null && classAttendanceState != ClassAttendanceUiState.Closed) {
        IosClassAttendanceScreen(classAttendanceState, roster, current.classAttendance)
    }
}

private fun resolveRosterScreenState(
    state: AttendanceRosterState,
    rosterShown: Boolean,
    syncStatus: AttendanceSyncStatus?,
): AttendanceRosterState {
    val empty = (state as? AttendanceRosterState.Content)?.roster?.attendance?.entries?.isEmpty() == true
    return if (!rosterShown && empty && syncStatus == AttendanceSyncStatus.Syncing) {
        AttendanceRosterState.Loading
    } else {
        state
    }
}

private suspend fun observeRosterState(
    database: AttendanceDatabase?,
    sync: AttendanceSyncCoordinator?,
    dependencies: Koin?,
    loadFailed: Boolean,
    onSession: (IosRosterSession?) -> Unit,
    onState: (AttendanceRosterState) -> Unit,
) {
    if (loadFailed) {
        onSession(null)
        onState(AttendanceRosterState.Error(Res.string.roster_error))
        return
    }
    if (database == null || sync == null || dependencies == null) {
        onSession(null)
        onState(AttendanceRosterState.Loading)
        return
    }
    onState(AttendanceRosterState.Loading)
    try {
        runRosterSession(
            database = database,
            sync = sync,
            dependencies = dependencies,
            onOpen = onSession,
            onState = onState,
        )
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        onSession(null)
        onState(AttendanceRosterState.Error(Res.string.roster_error))
    }
}

private class IosRosterSession(
    val sync: AttendanceSyncCoordinator,
    val apply: suspend (AttendanceRosterEdit) -> String?,
    val creation: IosAttendanceCreation,
    val deleteStudent: suspend (Int) -> String?,
    val updateNote: suspend (Int, String) -> String?,
    val classAttendance: IosClassAttendanceController,
)

private suspend fun runRosterSession(
    database: AttendanceDatabase,
    sync: AttendanceSyncCoordinator,
    dependencies: Koin,
    onOpen: (IosRosterSession) -> Unit,
    onState: (AttendanceRosterState) -> Unit,
) {
    coroutineScope {
        val roster = RoomAttendanceRoster(database)
        val edits = AttendanceRosterEdits(
            dependencies.get(),
            dependencies.get(),
            dependencies.get(),
            dependencies.get(),
            dependencies.get(),
        )
        val creation = iosAttendanceCreation(dependencies.get(), dependencies.get(), dependencies.get())
        val updateNote = dependencies.get<UpdateStudentNoteUseCase>()
        val actions = dependencies.get<ClassStudentActionsUseCase>()
        val classAttendance = IosClassAttendanceController(dependencies.get(), actions::renew, this)
        launch(start = CoroutineStart.UNDISPATCHED) { sync.run() }
        onOpen(
            IosRosterSession(
                sync = sync,
                apply = { edit -> async { edits.apply(edit) }.await() },
                creation = creation,
                deleteStudent = { studentId -> async { edits.delete(studentId) }.await() },
                updateNote = { studentId, note -> async { saveNote(updateNote, studentId, note) }.await() },
                classAttendance = classAttendance,
            ),
        )
        roster.observe().collect { onState(AttendanceRosterState.Content(it)) }
    }
}

private suspend fun saveNote(updateNote: UpdateStudentNoteUseCase, studentId: Int, note: String): String? = try {
    if (updateNote(studentId, note)) null else getString(Res.string.ios_student_unavailable)
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    getString(Res.string.ios_note_save_failed)
}
