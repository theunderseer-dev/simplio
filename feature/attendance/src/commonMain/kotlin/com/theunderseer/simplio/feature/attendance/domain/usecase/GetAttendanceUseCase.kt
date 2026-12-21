package com.theunderseer.simplio.feature.attendance.domain.usecase

import com.theunderseer.simplio.feature.attendance.domain.model.Attendance
import com.theunderseer.simplio.feature.attendance.domain.model.RegisteredStudent
import com.theunderseer.simplio.feature.attendance.domain.repository.StudentPackageRepository
import com.theunderseer.simplio.feature.attendance.domain.repository.StudentRepository

class GetAttendanceUseCase(
    private val studentRepository: StudentRepository,
    private val studentPackageRepository: StudentPackageRepository,
) {
    suspend operator fun invoke(): Attendance {
        val students = studentRepository.getAll()
        if (students.isEmpty()) return Attendance(emptyList())
        val studentIds = students.map { it.id }
        val latestPackages = studentPackageRepository.getLatestPackagesForStudents(studentIds)
        val attendanceDates = studentPackageRepository.getAttendanceDatesForStudents(studentIds)
        val entries = students.map { student ->
            // Registration persists the student and initial package atomically,
            // so a registered student without a package indicates inconsistent data.
            val studentPackage = checkNotNull(latestPackages[student.id]) {
                "Registered student ${student.id} has no package"
            }

            RegisteredStudent(
                student = student,
                studentPackage = studentPackage,
                previousAttendanceDates = attendanceDates[student.id].orEmpty() - studentPackage.attendanceDates,
            )
        }

        return Attendance(
            entries = entries,
        )
    }
}
