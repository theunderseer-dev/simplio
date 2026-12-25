package com.theunderseer.simplio.feature.attendance.presentation

import com.theunderseer.simplio.feature.attendance.domain.model.ClassAttendanceFailure
import com.theunderseer.simplio.feature.attendance.domain.model.ClassAttendanceSheet
import com.theunderseer.simplio.feature.attendance.domain.model.PackageType
import com.theunderseer.simplio.feature.attendance.domain.repository.ClassAttendanceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Instant

internal class IosClassAttendanceController(
    private val repository: ClassAttendanceRepository,
    private val renewInClass: suspend (
        ClassAttendanceSheet,
        Int,
        PackageType,
        Int,
        Boolean,
        String,
    ) -> ClassAttendanceSheet,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = Clock.System,
) {
    private val mutableState = MutableStateFlow<ClassAttendanceUiState>(ClassAttendanceUiState.Closed)
    private var activeJob: Job? = null

    val state = mutableState.asStateFlow()

    fun openFromReminder(sessionId: String): Boolean {
        if (mutableState.value != ClassAttendanceUiState.Closed) return false
        loadSheet(sessionId, reminderOpenedAt = clock.now())
        return true
    }

    fun retry(sessionId: String) = loadSheet(sessionId, reminderOpenedAt = null)

    fun select(studentId: Int, count: Int) {
        val content = mutableState.value as? ClassAttendanceUiState.Content ?: return
        mutableState.value = content.withVisit(studentId, count)
    }

    fun close() {
        val current = mutableState.value as? ClassAttendanceUiState.Content
        if (current?.isSaving == true || current?.studentAction != null) return
        activeJob?.cancel()
        mutableState.value = ClassAttendanceUiState.Closed
    }

    fun save(visitsByStudent: Map<Int, Int>, cancel: Boolean) {
        val content = mutableState.value as? ClassAttendanceUiState.Content ?: return
        if (content.isSaving || content.studentAction != null) return
        mutableState.value = content.copy(isSaving = true, problem = null, saveFailed = false)
        activeJob = scope.launch {
            mutableState.value = try {
                withContext(ioDispatcher) { repository.save(content.sheet, visitsByStudent, cancel) }
                ClassAttendanceUiState.Closed
            } catch (error: CancellationException) {
                throw error
            } catch (error: ClassAttendanceFailure) {
                content.copy(problem = error.problem)
            } catch (_: Exception) {
                content.copy(saveFailed = true)
            }
        }
    }

    fun startRenew(studentId: Int) {
        val content = mutableState.value as? ClassAttendanceUiState.Content
        val eligible = content != null &&
            !content.isSaving &&
            content.studentAction == null &&
            content.sheet.rows.any { it.student.id == studentId && it.canRenew }
        if (!eligible) return
        mutableState.value = content.copy(studentAction = ClassStudentAction(ClassStudentActionKind.RENEW, studentId))
    }

    fun dismissRenew() {
        val content = mutableState.value as? ClassAttendanceUiState.Content ?: return
        if (content.studentAction?.isSaving == true) return
        mutableState.value = content.copy(studentAction = null)
    }

    fun renewPackage(packageType: PackageType, visitCount: Int, recordFirstAttendance: Boolean, note: String) {
        val content = mutableState.value as? ClassAttendanceUiState.Content ?: return
        val action = content.studentAction?.takeIf {
            it.kind == ClassStudentActionKind.RENEW && !content.isSaving && !it.isSaving
        }
        val studentId = action?.studentId ?: return
        mutableState.value = content.copy(
            studentAction = action.copy(isSaving = true, problem = null, saveFailed = false),
        )
        activeJob = scope.launch {
            mutableState.value = try {
                val updated = withContext(ioDispatcher) {
                    renewInClass(
                        content.sheet,
                        studentId,
                        packageType,
                        visitCount,
                        recordFirstAttendance,
                        note,
                    )
                }
                content.afterStudentSave(updated)
            } catch (error: CancellationException) {
                throw error
            } catch (error: ClassAttendanceFailure) {
                content.copy(studentAction = action.copy(problem = error.problem))
            } catch (_: Exception) {
                content.copy(studentAction = action.copy(saveFailed = true))
            }
        }
    }

    private fun loadSheet(sessionId: String, reminderOpenedAt: Instant?) {
        activeJob?.cancel()
        mutableState.value = ClassAttendanceUiState.Loading
        activeJob = scope.launch {
            mutableState.value = try {
                val sheet = withContext(ioDispatcher) { repository.load(sessionId) }
                if (reminderOpenedAt != null && isUnavailableFromReminder(sheet, reminderOpenedAt)) {
                    ClassAttendanceUiState.ReminderUnavailable
                } else {
                    ClassAttendanceUiState.Content(sheet)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (reminderOpenedAt != null) {
                    ClassAttendanceUiState.ReminderUnavailable
                } else {
                    ClassAttendanceUiState.LoadError(sessionId)
                }
            }
        }
    }

    private fun isUnavailableFromReminder(sheet: ClassAttendanceSheet, openedAt: Instant): Boolean =
        sheet.session.endsAt > openedAt || !sheet.canCancel || sheet.rows.none { it.studentPackage != null }
}
