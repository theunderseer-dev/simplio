package com.theunderseer.simplio.feature.attendance.data.local.sync

import com.theunderseer.simplio.feature.attendance.data.local.entity.AttendanceEntity
import com.theunderseer.simplio.feature.attendance.data.local.entity.ClassSessionStateEntity
import com.theunderseer.simplio.feature.attendance.data.local.entity.PackageTypeEntity
import com.theunderseer.simplio.feature.attendance.data.local.entity.StudentEntity
import com.theunderseer.simplio.feature.attendance.data.local.entity.StudentGroupEntity
import com.theunderseer.simplio.feature.attendance.data.local.entity.StudentGroupScheduleEntity
import com.theunderseer.simplio.feature.attendance.data.local.entity.StudentPackageEntity
import com.theunderseer.simplio.feature.attendance.data.local.entity.SyncRecordEntity
import com.theunderseer.simplio.feature.attendance.data.local.mapper.slotEntities
import com.theunderseer.simplio.feature.attendance.data.local.mapper.toEntity
import com.theunderseer.simplio.feature.attendance.data.sync.AttendanceCloudDocument
import com.theunderseer.simplio.feature.attendance.data.sync.AttendanceCloudSnapshot
import com.theunderseer.simplio.feature.attendance.domain.model.normalizedGroupName
import com.theunderseer.simplio.feature.attendance.domain.schedule.DefaultClassSchedule
import com.theunderseer.simplio.feature.attendance.domain.schedule.sessionsBetween
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Instant

/** Validate the entire graph before the first write to the database. */
internal fun mapCloudSnapshot(
    snapshot: AttendanceCloudSnapshot,
    existing: List<SyncRecordEntity>,
): ImportedAttendanceRows {
    val readTime = Instant.parse(snapshot.head.readTime)
    require(snapshot.head.updateTime != null)
    require(Instant.parse(checkNotNull(snapshot.head.updateTime)) <= readTime)
    val documents = snapshot.documents
    require(documents.isNotEmpty())
    require(documents.size <= 50_000)
    val byKey = documents.associateBy { it.type to it.cloudId }
    require(byKey.size == documents.size)
    documents.forEach { document ->
        requireCloudId(document.cloudId)
        require(Instant.parse(document.updateTime) <= readTime)
        val version = document.number("schemaVersion")
        require(version in 1L..5L)
        require(version != 3L || document.type in setOf(SyncEntityType.PACKAGE_TYPE, SyncEntityType.STUDENT_PACKAGE))
        require(version != 4L || document.type == SyncEntityType.STUDENT_PACKAGE)
        require(version != 5L || document.type == SyncEntityType.PACKAGE_TYPE)
        require("isArchived" !in document.fields || version == 5L)
        document.isArchivedPackageType()
        require("validityExtensions" !in document.fields || version == 4L)
        require(document.type != SyncEntityType.CLASS_SCHEDULE || version == 2L)
        require("scheduleIds" !in document.fields || document.type == SyncEntityType.STUDENT_GROUP && version == 2L)
        require(
            "archivedAtEpochMillis" !in document.fields ||
                document.type == SyncEntityType.CLASS_SCHEDULE &&
                version == 2L,
        )
        requireCloudId(document.text("lastMutationId"))
        document.deleted()
    }
    // The upload protocol retains tombstones. Missing acknowledged documents mean an incomplete or reset cloud.
    existing.filter { it.acknowledgedRevision > 0 }.forEach {
        require(byKey.containsKey(it.entityType to it.cloudId))
    }
    val old = existing.associateBy { it.entityType to it.cloudId }
    val ids = mutableMapOf<Pair<SyncEntityType, String>, Int>()
    SyncEntityType.entries.filter {
        it !in setOf(SyncEntityType.ATTENDANCE, SyncEntityType.CLASS_SCHEDULE, SyncEntityType.CLASS_SESSION)
    }.forEach { type ->
        var next = (
            existing.filter { it.entityType == type }.maxOfOrNull {
                checkNotNull(it.localId.toIntOrNull()).also { id -> require(id > 0) }
            } ?: 0
            ).toLong() + 1
        documents.filter { it.type == type }.forEach { document ->
            val key = type to document.cloudId
            val id = old[key]?.localId?.toInt() ?: next++.also { require(it <= Int.MAX_VALUE) }.toInt()
            ids[key] = id
        }
    }
    fun id(type: SyncEntityType, cloudId: String): Int = checkNotNull(ids[type to cloudId])
    fun parent(type: SyncEntityType, cloudId: String): Int {
        require(!checkNotNull(byKey[type to cloudId]).deleted())
        return id(type, cloudId)
    }
    val groupKeys = mutableSetOf<String>()
    val groups = documents.live(SyncEntityType.STUDENT_GROUP).map {
        val groupId = id(SyncEntityType.STUDENT_GROUP, it.cloudId)
        val name = it.nonBlank("name")
        val normalized = normalizedGroupName(name)
        val key = if (groupKeys.add(normalized)) normalized else "$normalized\u0000legacy-$groupId"
        StudentGroupEntity(groupId, name, key)
    }
    val schedulesById = documents.live(SyncEntityType.CLASS_SCHEDULE).map { it.toSchedule() }.associateBy { it.id }
        .toMutableMap()
    val groupSchedules = documents.live(SyncEntityType.STUDENT_GROUP).flatMap { group ->
        val references = group.scheduleIds() ?: listOf(DefaultClassSchedule.ID)
        references.map { scheduleId ->
            if (scheduleId == DefaultClassSchedule.ID && scheduleId !in schedulesById) {
                require(byKey[SyncEntityType.CLASS_SCHEDULE to scheduleId]?.deleted() != true)
                schedulesById[scheduleId] = DefaultClassSchedule.schedule
            }
            require(scheduleId in schedulesById) { "Missing schedule parent" }
            require(schedulesById.getValue(scheduleId).archivedAt == null) {
                "A live group cannot use an archived schedule"
            }
            StudentGroupScheduleEntity(id(SyncEntityType.STUDENT_GROUP, group.cloudId), scheduleId)
        }
    }
    val types = documents.live(SyncEntityType.PACKAGE_TYPE).map {
        it.requireTerms()
        PackageTypeEntity(
            id(SyncEntityType.PACKAGE_TYPE, it.cloudId),
            it.nonBlank("name"),
            it.int("totalClasses"),
            it.validityWeeks(),
            it.int("price"),
            it.int("maxVisitsPerAttendance"),
            isArchived = it.isArchivedPackageType(),
        )
    }
    val students = documents.live(SyncEntityType.STUDENT).map {
        StudentEntity(
            id(SyncEntityType.STUDENT, it.cloudId),
            it.nonBlank("fullName"),
            parent(SyncEntityType.STUDENT_GROUP, it.text("groupId")),
            it.text("note"),
        )
    }
    val packages = documents.live(SyncEntityType.STUDENT_PACKAGE).map {
        it.requireTerms()
        val purchased = it.number("purchasedOnEpochDay").also { day -> LocalDate.fromEpochDays(day) }
        StudentPackageEntity(
            id = id(SyncEntityType.STUDENT_PACKAGE, it.cloudId),
            studentId = parent(SyncEntityType.STUDENT, it.text("studentId")),
            packageTypeId = parent(SyncEntityType.PACKAGE_TYPE, it.text("packageTypeId")),
            packageName = it.nonBlank("packageName"), totalClasses = it.int("totalClasses"),
            validityWeeks = it.validityWeeks(), price = it.int("price"),
            purchasedOnEpochDay = purchased, maxVisitsPerAttendance = it.int("maxVisitsPerAttendance"),
            validityExtensions = it.validityExtensions(),
        )
    }
    val studentsById = students.associateBy { it.id }
    val packagesById = packages.associateBy { it.id }
    val scheduleIdsByGroup = groupSchedules.groupBy({ it.groupId }, { it.scheduleId })
    val sessionCache = HashMap<Pair<String, Long>, Set<String>>()
    fun sessionIdsFor(scheduleId: String, day: Long): Set<String> = sessionCache.getOrPut(scheduleId to day) {
        val date = LocalDate.fromEpochDays(day)
        schedulesById.getValue(scheduleId).sessionsBetween(date, date).mapTo(HashSet()) { it.id }
    }
    val attendance = documents.live(SyncEntityType.ATTENDANCE).map {
        val packageCloudId = it.text("packageId")
        val day = it.number("attendedOnEpochDay").also { value -> LocalDate.fromEpochDays(value) }
        require(it.cloudId == "${packageCloudId}_$day")
        val packageId = parent(SyncEntityType.STUDENT_PACKAGE, packageCloudId)
        val groupId = studentsById.getValue(packagesById.getValue(packageId).studentId).groupId
        val groupScheduleIds = scheduleIdsByGroup[groupId].orEmpty()
        val sessionId = if ("sessionId" in it.fields) it.text("sessionId") else null
        if (sessionId != null) {
            require(it.number("schemaVersion") == 2L)
            require(groupScheduleIds.any { scheduleId -> sessionId in sessionIdsFor(scheduleId, day) })
        }
        AttendanceEntity(packageId, day, it.int("visitCount"), sessionId)
    }
    val groupsBySchedule = groupSchedules.groupBy({ it.scheduleId }, { it.groupId })
    val studentIdsByGroup = students.groupBy({ it.groupId }, { it.id })
    val packageIdsByStudent = packages.groupBy({ it.studentId }, { it.id })
    val attendanceSessionIds = attendance.mapNotNullTo(HashSet()) { it.sessionId }
    val legacyAttendanceByDay = attendance.filter { it.sessionId == null }
        .groupBy({ it.attendedOnEpochDay }, { it.packageId })
        .mapValues { (_, ids) -> ids.toHashSet() }
    val classSessions = documents.live(SyncEntityType.CLASS_SESSION).map { document ->
        require(document.number("schemaVersion") == 1L)
        val scheduleId = document.text("scheduleId")
        val day = document.number("dateEpochDay")
        LocalDate.fromEpochDays(day)
        require(scheduleId in schedulesById)
        require(document.cloudId in sessionIdsFor(scheduleId, day))
        val status = document.text("status")
        require(status in setOf("HELD", "CANCELLED"))
        if (status == "CANCELLED") {
            require(document.cloudId !in attendanceSessionIds)
            val legacyPackages = legacyAttendanceByDay[day]
            if (!legacyPackages.isNullOrEmpty()) {
                val hasLegacyVisit = groupsBySchedule[scheduleId].orEmpty().any { groupId ->
                    studentIdsByGroup[groupId].orEmpty().any { studentId ->
                        packageIdsByStudent[studentId].orEmpty().any { it in legacyPackages }
                    }
                }
                require(!hasLegacyVisit)
            }
        }
        ClassSessionStateEntity(document.cloudId, scheduleId, day, status)
    }
    val classSessionsById = classSessions.associateBy { it.sessionId }
    require(classSessionsById.size == classSessions.size)
    packages.forEach { pack ->
        pack.validityExtensions.keys.forEach { sessionId ->
            val decision = checkNotNull(classSessionsById[sessionId])
            require(decision.status == "CANCELLED" && decision.dateEpochDay >= pack.purchasedOnEpochDay)
        }
    }
    val attendanceKeys = attendance.mapTo(HashSet(attendance.size)) { it.packageId to it.attendedOnEpochDay }
    require(attendanceKeys.size == attendance.size)
    val attendanceByPackage = attendance.groupBy { it.packageId }
    val restoredPackages = packages.map { pack ->
        val visits = attendanceByPackage[pack.id].orEmpty()
        require(
            visits.all {
                it.attendedOnEpochDay >= pack.purchasedOnEpochDay && it.visitCount in 1..pack.maxVisitsPerAttendance
            },
        )
        require(visits.sumOf { it.visitCount.toLong() } <= pack.totalClasses)
        val start = visits.minOfOrNull { it.attendedOnEpochDay }
        pack.validityWeeks?.let { weeks ->
            start?.let {
                LocalDate.fromEpochDays(it).plus(DatePeriod(days = weeks * 7))
                    .plus(DatePeriod(days = pack.validityExtensions.values.sum()))
            }
        }
        pack.copy(startedOnEpochDay = start)
    }
    val studentsWithPackages = restoredPackages.mapTo(HashSet(restoredPackages.size)) { it.studentId }
    require(students.all { it.id in studentsWithPackages })
    val packageOwner = restoredPackages.associate { it.id to it.studentId }
    val records = documents.map { document ->
        val key = document.type to document.cloudId
        val localId = if (document.type in setOf(SyncEntityType.CLASS_SCHEDULE, SyncEntityType.CLASS_SESSION)) {
            document.cloudId
        } else if (document.type == SyncEntityType.ATTENDANCE) {
            val separator = document.cloudId.lastIndexOf('_')
            require(separator > 0)
            val packageCloudId = document.cloudId.substring(0, separator)
            val day = document.cloudId.substring(separator + 1).toLong()
            LocalDate.fromEpochDays(day)
            "${id(SyncEntityType.STUDENT_PACKAGE, packageCloudId)}:$day"
        } else {
            id(document.type, document.cloudId).toString()
        }
        val aggregate = when (document.type) {
            SyncEntityType.CLASS_SCHEDULE -> "CLASS_SCHEDULE:$localId"
            SyncEntityType.CLASS_SESSION -> "CLASS_SESSION:$localId"
            SyncEntityType.STUDENT_GROUP -> "STUDENT_GROUP:$localId"
            SyncEntityType.PACKAGE_TYPE -> "PACKAGE_TYPE:$localId"
            SyncEntityType.STUDENT -> if (document.deleted()) "legacy-deletions" else "STUDENT:$localId"
            SyncEntityType.STUDENT_PACKAGE -> packageOwner[localId.toInt()]?.let { "STUDENT:$it" } ?: "legacy-deletions"
            SyncEntityType.ATTENDANCE -> packageOwner[localId.substringBefore(':').toInt()]
                ?.let { "STUDENT:$it" } ?: "legacy-deletions"
        }
        val revision = old[key]?.revision ?: 1L
        SyncRecordEntity(
            document.type,
            localId,
            document.cloudId,
            revision,
            acknowledgedRevision = revision,
            isDeleted = document.deleted(),
            serverUpdateTime = document.updateTime,
            aggregateKey = aggregate,
        )
    }
    return ImportedAttendanceRows(
        groups, types, students, restoredPackages, attendance, records,
        schedulesById.values.map {
            it.toEntity()
        },
        schedulesById.values.flatMap { it.slotEntities() }, groupSchedules, classSessions,
    )
}

private fun List<AttendanceCloudDocument>.live(type: SyncEntityType) = filter { it.type == type && !it.deleted() }
private fun AttendanceCloudDocument.text(key: String): String = fields.getValue(key).jsonObject
    .getValue("stringValue").jsonPrimitive.also { require(it.isString) }.content
private fun AttendanceCloudDocument.nonBlank(key: String): String = text(key).also { require(it.isNotBlank()) }
private fun AttendanceCloudDocument.number(key: String): Long = fields.getValue(key).jsonObject
    .getValue("integerValue").jsonPrimitive.content.toLong()
private fun AttendanceCloudDocument.int(key: String): Int = number(key).also {
    require(it in Int.MIN_VALUE..Int.MAX_VALUE)
}.toInt()
private fun AttendanceCloudDocument.deleted(): Boolean = fields.getValue("isDeleted").jsonObject
    .getValue("booleanValue").jsonPrimitive.also { require(!it.isString) }.boolean
private fun AttendanceCloudDocument.requireTerms() {
    require(int("totalClasses") > 0)
    validityWeeks()
    require(int("price") >= 0 && int("maxVisitsPerAttendance") in 1..int("totalClasses"))
}
private fun requireCloudId(value: String) {
    require(value.isNotBlank() && '/' !in value && value != "." && value != "..")
}
