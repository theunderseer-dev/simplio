package com.theunderseer.simplio.feature.attendance.domain.model

import com.theunderseer.simplio.feature.attendance.fixtures.testClassAttendanceSheet
import kotlin.test.Test
import kotlin.test.assertEquals

class ClassAttendanceGroupSectionsTest {
    @Test
    fun `orders non-empty group sections by studentGroups and appends unknown groups last`() {
        val firstGroup = StudentGroup(id = 2, name = "Group B")
        val emptyGroup = StudentGroup(id = 3, name = "Empty Group")
        val secondGroup = StudentGroup(id = 1, name = "Group A")
        val firstRow = ClassAttendanceRow(Student(1, "Anna", groupId = 1), null, 0, true, false)
        val secondRow = ClassAttendanceRow(Student(2, "Ben", groupId = 2), null, 0, true, false)
        val orphanRow = ClassAttendanceRow(Student(3, "Cara", groupId = 99), null, 0, true, false)
        val sheet = testClassAttendanceSheet().copy(
            rows = listOf(firstRow, secondRow, orphanRow),
            groupIds = setOf(1, 2, 99),
        )

        val sections = sheet.groupSections(listOf(firstGroup, emptyGroup, secondGroup))

        assertEquals(
            listOf(
                ClassAttendanceGroupSection(firstGroup, listOf(secondRow)),
                ClassAttendanceGroupSection(secondGroup, listOf(firstRow)),
                ClassAttendanceGroupSection(null, listOf(orphanRow)),
            ),
            sections,
        )
    }

    @Test
    fun `returns empty list for an empty sheet`() {
        val sheet = testClassAttendanceSheet().copy(rows = emptyList())
        assertEquals(emptyList(), sheet.groupSections(listOf(StudentGroup(1, "Group A"))))
    }
}
