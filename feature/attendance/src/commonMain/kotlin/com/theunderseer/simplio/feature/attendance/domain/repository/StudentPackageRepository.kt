package com.theunderseer.simplio.feature.attendance.domain.repository

import com.theunderseer.simplio.feature.attendance.domain.model.InitialAttendance
import com.theunderseer.simplio.feature.attendance.domain.model.PackageType
import com.theunderseer.simplio.feature.attendance.domain.model.StudentPackage
import kotlinx.datetime.LocalDate

interface StudentPackageRepository {
    suspend fun create(
        studentId: Int,
        packageType: PackageType,
        purchasedOn: LocalDate,
        initialAttendance: InitialAttendance? = null,
    ): StudentPackage

    suspend fun getLatestPackageForStudent(studentId: Int): StudentPackage?

    suspend fun getLatestPackagesForStudents(studentIds: Collection<Int>): Map<Int, StudentPackage> =
        studentIds.mapNotNull { studentId ->
            getLatestPackageForStudent(studentId)?.let { studentId to it }
        }.toMap()

    suspend fun getAttendanceDatesForStudent(studentId: Int): Set<LocalDate>

    suspend fun getAttendanceDatesForStudents(studentIds: Collection<Int>): Map<Int, Set<LocalDate>> =
        studentIds.associateWith { studentId -> getAttendanceDatesForStudent(studentId) }

    suspend fun recordAttendance(packageId: Int, attendedOn: LocalDate, visitCount: Int = 1)

    suspend fun removeAttendance(packageId: Int, attendedOn: LocalDate)
}
