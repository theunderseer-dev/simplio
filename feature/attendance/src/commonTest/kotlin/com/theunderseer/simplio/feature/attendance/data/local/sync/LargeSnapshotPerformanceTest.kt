package com.theunderseer.simplio.feature.attendance.data.local.sync

import com.theunderseer.simplio.feature.attendance.data.remote.FirestoreUploadProtocol
import com.theunderseer.simplio.feature.attendance.data.sync.AttendanceCloudDocument
import com.theunderseer.simplio.feature.attendance.data.sync.AttendanceCloudHead
import com.theunderseer.simplio.feature.attendance.data.sync.AttendanceCloudSnapshot
import com.theunderseer.simplio.feature.attendance.data.sync.ConflictChoice
import com.theunderseer.simplio.feature.attendance.data.sync.ConflictLocalSnapshot
import com.theunderseer.simplio.feature.attendance.data.sync.UploadTarget
import com.theunderseer.simplio.feature.attendance.domain.schedule.DefaultClassSchedule
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.time.measureTime

class LargeSnapshotPerformanceTest {
    @Test
    fun `mapCloudSnapshot and ConflictPlan scale linearly on large account snapshots`() {
        val target = UploadTarget("test-project", "owner")
        val readTime = "2026-11-01T12:00:00Z"
        val studentCount = 250
        val packagesPerStudent = 2
        val visitsPerPackage = 10
        val docs = buildLargeDocuments(readTime, studentCount, packagesPerStudent, visitsPerPackage)
        val snapshot = AttendanceCloudSnapshot(AttendanceCloudHead(target, readTime, readTime), docs)

        lateinit var imported: ImportedAttendanceRows
        val mapDuration = measureTime {
            imported = mapCloudSnapshot(snapshot, emptyList())
        }
        assertEquals(studentCount, imported.students.size)
        assertEquals(studentCount * packagesPerStudent, imported.packages.size)
        assertEquals(studentCount * packagesPerStudent * visitsPerPackage, imported.attendance.size)

        val (localSnapshot, cloudSnapshot) = buildConflictPair(target, readTime, docs, imported)
        val conflictDuration = measureTime {
            val plan = ConflictPlan(localSnapshot, cloudSnapshot)
            val items = plan.items()
            assertEquals(50, items.size)
            val merged = plan.merge(
                items.associate { it.key to ConflictChoice.DEVICE },
                emptyMap(),
                Instant.parse(readTime),
            )
            assertEquals(docs.size, merged.documents.size)
        }
        assertTrue(mapDuration.inWholeMilliseconds < 5_000, "mapCloudSnapshot took $mapDuration")
        assertTrue(conflictDuration.inWholeMilliseconds < 5_000, "ConflictPlan took $conflictDuration")
    }

    private fun buildLargeDocuments(
        readTime: String,
        studentCount: Int,
        packagesPerStudent: Int,
        visitsPerPackage: Int,
    ): List<AttendanceCloudDocument> {
        val docs = ArrayList<AttendanceCloudDocument>(
            3 + studentCount + studentCount * packagesPerStudent * (1 + visitsPerPackage),
        )
        docs += catalogDocs(readTime)
        val baseDay = LocalDate(2026, 10, 5).toEpochDays()
        for (s in 1..studentCount) {
            appendStudentDocs(docs, readTime, s, baseDay, packagesPerStudent, visitsPerPackage)
        }
        val cancelledDay = baseDay + 14L
        val sessionId = "${DefaultClassSchedule.ID}:${DefaultClassSchedule.schedule.slots.first().id}:$cancelledDay"
        docs += doc(
            SyncEntityType.CLASS_SESSION,
            sessionId,
            readTime,
            buildJsonObject {
                put("scheduleId", FirestoreUploadProtocol.string(DefaultClassSchedule.ID))
                put("dateEpochDay", FirestoreUploadProtocol.integer(cancelledDay))
                put("status", FirestoreUploadProtocol.string("HELD"))
                put("schemaVersion", FirestoreUploadProtocol.integer(1))
            },
        )
        return docs
    }

    private fun catalogDocs(readTime: String): List<AttendanceCloudDocument> = listOf(
        doc(
            SyncEntityType.STUDENT_GROUP,
            "default-group-a",
            readTime,
            buildJsonObject {
                put("name", FirestoreUploadProtocol.string("Group A"))
                put("schemaVersion", FirestoreUploadProtocol.integer(1))
            },
        ),
        doc(
            SyncEntityType.PACKAGE_TYPE,
            "default-plan-four",
            readTime,
            buildJsonObject {
                put("name", FirestoreUploadProtocol.string("4 classes"))
                put("totalClasses", FirestoreUploadProtocol.integer(20))
                put("validityWeeks", FirestoreUploadProtocol.integer(8))
                put("price", FirestoreUploadProtocol.integer(100))
                put("maxVisitsPerAttendance", FirestoreUploadProtocol.integer(1))
                put("schemaVersion", FirestoreUploadProtocol.integer(1))
            },
        ),
    )

    private fun appendStudentDocs(
        docs: MutableList<AttendanceCloudDocument>,
        readTime: String,
        studentIndex: Int,
        baseDay: Long,
        packagesPerStudent: Int,
        visitsPerPackage: Int,
    ) {
        val studentCloudId = "student-$studentIndex"
        docs += doc(
            SyncEntityType.STUDENT,
            studentCloudId,
            readTime,
            buildJsonObject {
                put("fullName", FirestoreUploadProtocol.string("Student $studentIndex"))
                put("note", FirestoreUploadProtocol.string(""))
                put("groupId", FirestoreUploadProtocol.string("default-group-a"))
                put("schemaVersion", FirestoreUploadProtocol.integer(1))
            },
        )
        for (p in 1..packagesPerStudent) {
            val packCloudId = "pack-$studentIndex-$p"
            docs += doc(
                SyncEntityType.STUDENT_PACKAGE,
                packCloudId,
                readTime,
                buildJsonObject {
                    put("studentId", FirestoreUploadProtocol.string(studentCloudId))
                    put("packageTypeId", FirestoreUploadProtocol.string("default-plan-four"))
                    put("packageName", FirestoreUploadProtocol.string("4 classes"))
                    put("totalClasses", FirestoreUploadProtocol.integer(20))
                    put("validityWeeks", FirestoreUploadProtocol.integer(8))
                    put("price", FirestoreUploadProtocol.integer(100))
                    put("maxVisitsPerAttendance", FirestoreUploadProtocol.integer(1))
                    put("purchasedOnEpochDay", FirestoreUploadProtocol.integer(baseDay))
                    put("schemaVersion", FirestoreUploadProtocol.integer(1))
                },
            )
            for (v in 0 until visitsPerPackage) {
                val day = baseDay + v * 7L
                docs += doc(
                    SyncEntityType.ATTENDANCE,
                    "${packCloudId}_$day",
                    readTime,
                    buildJsonObject {
                        put("packageId", FirestoreUploadProtocol.string(packCloudId))
                        put("attendedOnEpochDay", FirestoreUploadProtocol.integer(day))
                        put("visitCount", FirestoreUploadProtocol.integer(1))
                        put("schemaVersion", FirestoreUploadProtocol.integer(1))
                    },
                )
            }
        }
    }

    private fun buildConflictPair(
        target: UploadTarget,
        readTime: String,
        docs: List<AttendanceCloudDocument>,
        imported: ImportedAttendanceRows,
    ): Pair<ConflictLocalSnapshot, AttendanceCloudSnapshot> {
        val localDocs = docs.map { it.withNoteIfFirstFifty("local edit") }
        val cloudDocs = docs.map {
            it.withNoteIfFirstFifty("cloud edit").let { updated ->
                if (updated !== it) updated.copy(updateTime = "2026-11-02T12:00:00Z") else updated
            }
        }
        val pending = (1..50).map { s ->
            PendingSyncChange(
                queueId = s.toLong(),
                entityType = SyncEntityType.STUDENT,
                localId = s.toString(),
                cloudId = "student-$s",
                revision = 2L,
                acknowledgedRevision = 1L,
                operation = SyncOperation.UPSERT,
                mutationId = "mut-$s",
                serverUpdateTime = readTime,
                aggregateKey = "STUDENT:$s",
            )
        }
        return ConflictLocalSnapshot(
            target,
            readTime,
            imported.records,
            pending,
            localDocs,
            frozenBatchId = null,
            frozenSnapshotJson = null,
            frozenCommitBody = null,
        ) to AttendanceCloudSnapshot(
            AttendanceCloudHead(target, "2026-11-02T12:00:00Z", "2026-11-02T12:00:00Z"),
            cloudDocs,
        )
    }

    private fun AttendanceCloudDocument.withNoteIfFirstFifty(note: String): AttendanceCloudDocument {
        if (type != SyncEntityType.STUDENT || cloudId.substringAfter('-').toInt() > 50) return this
        return copy(
            fields = buildJsonObject {
                fields.forEach { (k, v) -> put(k, v) }
                put("note", FirestoreUploadProtocol.string(note))
            },
        )
    }

    private fun doc(
        type: SyncEntityType,
        cloudId: String,
        updateTime: String,
        business: JsonObject,
    ): AttendanceCloudDocument = AttendanceCloudDocument(
        type = type,
        cloudId = cloudId,
        updateTime = updateTime,
        fields = buildJsonObject {
            business.forEach { (k, v) -> put(k, v) }
            put("isDeleted", FirestoreUploadProtocol.boolean(false))
            put("lastMutationId", FirestoreUploadProtocol.string("m-$cloudId"))
        },
    )
}
