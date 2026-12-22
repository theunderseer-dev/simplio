package com.theunderseer.simplio.feature.attendance.data.local.repository

import com.theunderseer.simplio.feature.attendance.data.local.database.AttendanceDatabase
import com.theunderseer.simplio.feature.attendance.data.local.entity.AttendanceEntity
import com.theunderseer.simplio.feature.attendance.data.local.entity.StudentPackageEntity
import com.theunderseer.simplio.feature.attendance.data.local.mapper.toDomain
import com.theunderseer.simplio.feature.attendance.data.local.sync.RoomSyncJournal
import com.theunderseer.simplio.feature.attendance.domain.model.InitialAttendance
import com.theunderseer.simplio.feature.attendance.domain.model.PackageType
import com.theunderseer.simplio.feature.attendance.domain.model.StudentPackage
import com.theunderseer.simplio.feature.attendance.domain.repository.StudentPackageRepository
import com.theunderseer.simplio.feature.attendance.domain.schedule.DefaultClassSchedule
import com.theunderseer.simplio.feature.attendance.domain.schedule.isRegistrationClassDate
import kotlinx.datetime.LocalDate

class RoomStudentPackageRepository(private val database: AttendanceDatabase) : StudentPackageRepository {
    private val studentPackageDao = database.studentPackageDao()
    private val attendanceDao = database.attendanceDao()

    override suspend fun create(
        studentId: Int,
        packageType: PackageType,
        purchasedOn: LocalDate,
        initialAttendance: InitialAttendance?,
    ): StudentPackage = RoomSyncJournal.write(database) { journal ->
        require(initialAttendance == null || initialAttendance.date !in getAttendanceDatesForStudent(studentId)) {
            "Attendance already recorded for this date"
        }
        require(database.packageTypeDao().getById(packageType.id)?.isArchived == false) {
            "Choose an available package template"
        }
        val student = checkNotNull(database.studentDao().getById(studentId))
        val scheduleRepository = RoomClassScheduleRepository(database)
        val schedules = scheduleRepository.getForGroup(student.groupId)
        if (schedules.any { it.id != DefaultClassSchedule.ID }) {
            require(schedules.isRegistrationClassDate(purchasedOn)) { "Choose a scheduled class date for this group" }
            schedules.filter { listOf(it).isRegistrationClassDate(purchasedOn) }.forEach { schedule ->
                if (schedule.startsOn != null && purchasedOn < schedule.startsOn) {
                    scheduleRepository.save(schedule.copy(startsOn = purchasedOn))
                }
            }
        }
        val entity = StudentPackageEntity(
            studentId = studentId,
            packageTypeId = packageType.id,
            packageName = packageType.name,
            totalClasses = packageType.totalClasses,
            validityWeeks = packageType.validityWeeks,
            price = packageType.price,
            purchasedOnEpochDay = purchasedOn.toEpochDays(),
            startedOnEpochDay = initialAttendance?.date?.toEpochDays(),
            maxVisitsPerAttendance = packageType.maxVisitsPerAttendance,
        )

        val id = studentPackageDao.insert(entity).toInt()

        val attendance = initialAttendance?.let {
            AttendanceEntity(
                packageId = id,
                attendedOnEpochDay = it.date.toEpochDays(),
                visitCount = it.visitCount,
                sessionId = database.attendanceSessionId(studentId, it.date),
            )
        }

        if (attendance != null) {
            attendanceDao.insert(attendance)
        }

        journal.ensurePackage(id)
        if (attendance != null) {
            journal.ensureAttendance(id, attendance.attendedOnEpochDay)
        }

        entity
            .copy(id = id)
            .toDomain(attendance = listOfNotNull(attendance))
    }

    override suspend fun getLatestPackageForStudent(studentId: Int): StudentPackage? {
        val entity =
            studentPackageDao.getLatestForStudent(studentId)
                ?: return null

        val attendance = attendanceDao.getForPackage(entity.id)

        return entity.toDomain(attendance = attendance)
    }

    override suspend fun getLatestPackagesForStudents(studentIds: Collection<Int>): Map<Int, StudentPackage> {
        if (studentIds.isEmpty()) return emptyMap()
        val requested = studentIds.toSet()
        val latest = studentPackageDao.getLatestForAllStudents().filter { it.studentId in requested }
        val attendanceByPackage = if (latest.isEmpty()) {
            emptyMap()
        } else {
            attendanceDao.getForLatestPackages().groupBy { it.packageId }
        }
        return latest.associate { entity ->
            entity.studentId to entity.toDomain(attendance = attendanceByPackage[entity.id].orEmpty())
        }
    }

    override suspend fun recordAttendance(packageId: Int, attendedOn: LocalDate, visitCount: Int) {
        RoomSyncJournal.write(database) { journal ->
            val epochDay = attendedOn.toEpochDays()
            if (attendanceDao.getForPackage(packageId).any { it.attendedOnEpochDay == epochDay }) {
                return@write
            }
            val previous = checkNotNull(studentPackageDao.getById(packageId))
            val studentId = previous.studentId
            require(attendedOn !in getAttendanceDatesForStudent(studentId)) {
                "Attendance already recorded for this date"
            }
            attendanceDao.insert(
                AttendanceEntity(
                    packageId = packageId,
                    attendedOnEpochDay = epochDay,
                    visitCount = visitCount,
                    sessionId = database.attendanceSessionId(
                        checkNotNull(studentPackageDao.getById(packageId)).studentId,
                        attendedOn,
                    ),
                ),
            )
            studentPackageDao.activateIfNeeded(packageId, epochDay)
            database.realignPackageValidity(packageId, previous.startedOnEpochDay, journal)
            journal.upsertAttendance(packageId, epochDay)
        }
    }

    override suspend fun removeAttendance(packageId: Int, attendedOn: LocalDate) {
        RoomSyncJournal.write(database) { journal ->
            val epochDay = attendedOn.toEpochDays()
            if (attendanceDao.getForPackage(packageId).none { it.attendedOnEpochDay == epochDay }) {
                return@write
            }
            val previous = checkNotNull(studentPackageDao.getById(packageId))
            journal.deleteAttendance(packageId, epochDay)
            attendanceDao.deleteForPackageOnDate(packageId, epochDay)
            studentPackageDao.updateStartedOnFromAttendance(packageId)
            database.realignPackageValidity(packageId, previous.startedOnEpochDay, journal)
        }
    }

    override suspend fun getAttendanceDatesForStudent(studentId: Int): Set<LocalDate> =
        attendanceDao.getAttendanceDatesForStudent(studentId).map(LocalDate::fromEpochDays).toSet()

    override suspend fun getAttendanceDatesForStudents(studentIds: Collection<Int>): Map<Int, Set<LocalDate>> {
        if (studentIds.isEmpty()) return emptyMap()
        val requested = studentIds.toSet()
        val grouped = mutableMapOf<Int, MutableSet<LocalDate>>()
        for (row in attendanceDao.getAllAttendanceDatesByStudent()) {
            if (row.studentId in requested) {
                grouped.getOrPut(row.studentId) { mutableSetOf() }.add(LocalDate.fromEpochDays(row.attendedOnEpochDay))
            }
        }
        return studentIds.associateWith { grouped[it].orEmpty() }
    }
}
