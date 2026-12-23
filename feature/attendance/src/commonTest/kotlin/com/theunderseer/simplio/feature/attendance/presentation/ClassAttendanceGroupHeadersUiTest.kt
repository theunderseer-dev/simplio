package com.theunderseer.simplio.feature.attendance.presentation

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import com.theunderseer.simplio.feature.attendance.domain.model.ClassAttendanceRow
import com.theunderseer.simplio.feature.attendance.domain.model.Student
import com.theunderseer.simplio.feature.attendance.domain.model.StudentGroup
import com.theunderseer.simplio.feature.attendance.fixtures.testClassAttendanceSheet
import com.theunderseer.simplio.shared.presentation.theme.SimplioTheme
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ClassAttendanceGroupHeadersUiTest {
    @Test
    fun `shows group headers in main screen order when class spans multiple groups`() = runComposeUiTest {
        val groups = listOf(StudentGroup(2, "Evening"), StudentGroup(1, "Morning"))
        val sheet = testClassAttendanceSheet().copy(
            rows = listOf(
                ClassAttendanceRow(Student(1, "Anna", groupId = 1), null, 0, true, false),
                ClassAttendanceRow(Student(2, "Ben", groupId = 2), null, 0, true, false),
            ),
            groupIds = setOf(1, 2),
        )
        setContent {
            SimplioTheme {
                ClassAttendanceDialog(
                    state = ClassAttendanceUiState.Content(sheet),
                    onClose = {},
                    onRetry = {},
                    onSave = { _, _ -> },
                    onSelect = { _, _ -> },
                    onAddStudent = {},
                    onRenewStudent = {},
                    studentGroups = groups,
                )
            }
        }
        val firstTop = onNodeWithTag("class-group-header-2").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        val secondTop = onNodeWithTag("class-group-header-1").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        assertTrue(firstTop < secondTop)
    }

    @Test
    fun `omits group header for a single-group class`() = runComposeUiTest {
        val groups = listOf(StudentGroup(1, "Morning"))
        val sheet = testClassAttendanceSheet().copy(
            rows = listOf(ClassAttendanceRow(Student(1, "Anna", groupId = 1), null, 0, true, false)),
            groupIds = setOf(1),
        )
        setContent {
            SimplioTheme {
                ClassAttendanceDialog(
                    state = ClassAttendanceUiState.Content(sheet),
                    onClose = {},
                    onRetry = {},
                    onSave = { _, _ -> },
                    onSelect = { _, _ -> },
                    onAddStudent = {},
                    onRenewStudent = {},
                    studentGroups = groups,
                )
            }
        }
        onNodeWithTag("class-group-header-1").assertDoesNotExist()
    }
}
