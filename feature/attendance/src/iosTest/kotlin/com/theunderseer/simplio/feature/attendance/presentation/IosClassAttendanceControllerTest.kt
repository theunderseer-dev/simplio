package com.theunderseer.simplio.feature.attendance.presentation

import com.theunderseer.simplio.feature.attendance.domain.model.ClassAttendanceRow
import com.theunderseer.simplio.feature.attendance.domain.model.ClassAttendanceSheet
import com.theunderseer.simplio.feature.attendance.domain.repository.ClassAttendanceRepository
import com.theunderseer.simplio.feature.attendance.fixtures.ClassAttendanceTestClock
import com.theunderseer.simplio.feature.attendance.fixtures.testClassAttendanceSheet
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

@OptIn(ExperimentalCoroutinesApi::class)
class IosClassAttendanceControllerTest {
    private val fixedClock = ClassAttendanceTestClock()

    @Test
    fun `opens eligible reminder sheet toggles visits saves and ignores second reminder`() = runTest {
        val sheet = testClassAttendanceSheet()
        val repository = FakeClassAttendanceRepository(sheet)
        val controller = IosClassAttendanceController(
            repository = repository,
            renewInClass = { _, _, _, _, _, _ -> error("Not expected") },
            scope = this,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            clock = fixedClock,
        )

        assertTrue(controller.openFromReminder(sheet.session.id))
        advanceUntilIdle()
        val opened = assertIs<ClassAttendanceUiState.Content>(controller.state.value)
        assertFalse(controller.openFromReminder("other-session"))

        val studentId = opened.sheet.rows.first().student.id
        controller.select(studentId, 1)
        assertEquals(mapOf(studentId to 1), (controller.state.value as ClassAttendanceUiState.Content).visitsByStudent)
        controller.select(studentId, 0)
        assertEquals(emptyMap(), (controller.state.value as ClassAttendanceUiState.Content).visitsByStudent)

        controller.select(studentId, 1)
        controller.save(mapOf(studentId to 1), cancel = false)
        advanceUntilIdle()

        assertEquals(ClassAttendanceUiState.Closed, controller.state.value)
        assertEquals(mapOf(studentId to 1), repository.savedVisits)
        assertFalse(repository.savedCancel)
    }

    @Test
    fun `cancels class when saving with zero students confirmed`() = runTest {
        val sheet = testClassAttendanceSheet()
        val repository = FakeClassAttendanceRepository(sheet)
        val controller = IosClassAttendanceController(
            repository = repository,
            renewInClass = { _, _, _, _, _, _ -> error("Not expected") },
            scope = this,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            clock = fixedClock,
        )

        assertTrue(controller.openFromReminder(sheet.session.id))
        advanceUntilIdle()
        controller.save(emptyMap(), cancel = true)
        advanceUntilIdle()

        assertEquals(ClassAttendanceUiState.Closed, controller.state.value)
        assertEquals(emptyMap(), repository.savedVisits)
        assertTrue(repository.savedCancel)
    }

    @Test
    fun `marks reminder unavailable when class has not ended or has no packages`() = runTest {
        val futureSheet = testClassAttendanceSheet().let {
            it.copy(session = it.session.copy(endsAt = fixedClock.instant + 2.hours))
        }
        val futureController = IosClassAttendanceController(
            repository = FakeClassAttendanceRepository(futureSheet),
            renewInClass = { _, _, _, _, _, _ -> error("Not expected") },
            scope = this,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            clock = fixedClock,
        )

        assertTrue(futureController.openFromReminder(futureSheet.session.id))
        advanceUntilIdle()
        assertEquals(ClassAttendanceUiState.ReminderUnavailable, futureController.state.value)

        val emptySheet = testClassAttendanceSheet().copy(
            rows = listOf(
                ClassAttendanceRow(
                    student = testClassAttendanceSheet().rows.first().student,
                    studentPackage = null,
                    recordedVisitCount = 0,
                    canRecord = false,
                    canRenew = false,
                ),
            ),
        )
        val emptyController = IosClassAttendanceController(
            repository = FakeClassAttendanceRepository(emptySheet),
            renewInClass = { _, _, _, _, _, _ -> error("Not expected") },
            scope = this,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            clock = fixedClock,
        )
        assertTrue(emptyController.openFromReminder(emptySheet.session.id))
        advanceUntilIdle()
        assertEquals(ClassAttendanceUiState.ReminderUnavailable, emptyController.state.value)
    }

    private class FakeClassAttendanceRepository(private val sheet: ClassAttendanceSheet) : ClassAttendanceRepository {
        var savedVisits: Map<Int, Int>? = null
        var savedCancel: Boolean = false

        override suspend fun load(sessionId: String): ClassAttendanceSheet = sheet

        override suspend fun save(expected: ClassAttendanceSheet, visitsByStudent: Map<Int, Int>, cancel: Boolean) {
            savedVisits = visitsByStudent
            savedCancel = cancel
        }
    }
}
