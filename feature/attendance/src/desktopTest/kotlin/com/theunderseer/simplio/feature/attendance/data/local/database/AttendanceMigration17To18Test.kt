package com.theunderseer.simplio.feature.attendance.data.local.database

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals

private const val SOURCE_VERSION = 17
private const val TARGET_VERSION = 18
private const val SAMPLE_EPOCH_DAY = 20000L

class AttendanceMigration17To18Test {
    @Test
    fun migrationReplacesRedundantPackageIndexAndAddsDateIndexesWhilePreservingRows() = runTest {
        val directory = Files.createTempDirectory("simplio-date-indexes-")
        val path = directory.resolve("attendance.db")
        try {
            val helper = MigrationTestHelper(
                Paths.get(checkNotNull(System.getProperty("simplio.room.schemaDirectory"))),
                path,
                BundledSQLiteDriver(),
                AttendanceDatabase::class,
            )
            helper.createDatabase(SOURCE_VERSION).use { old ->
                old.execSQL("INSERT INTO student_groups (id,name,nameKey) VALUES (1,'Group A','group a')")
                old.execSQL("INSERT INTO students (id,fullName,groupId) VALUES (1,'Anna Smith',1)")
                old.execSQL("INSERT INTO package_types VALUES (1,'Five classes',5,6,1700,1,0)")
                old.execSQL(
                    "INSERT INTO student_packages (id,studentId,packageTypeId,packageName,totalClasses," +
                        "validityWeeks,price,purchasedOnEpochDay,startedOnEpochDay) " +
                        "VALUES (1,1,1,'Five classes',5,6,1700,$SAMPLE_EPOCH_DAY,$SAMPLE_EPOCH_DAY)",
                )
                old.execSQL(
                    "INSERT INTO attendance (packageId,attendedOnEpochDay,visitCount) " +
                        "VALUES (1,$SAMPLE_EPOCH_DAY,1)",
                )
                old.execSQL(
                    "INSERT INTO class_session_states (sessionId,scheduleId,dateEpochDay,status) " +
                        "VALUES ('session-1','schedule-1',$SAMPLE_EPOCH_DAY,'CANCELLED')",
                )
            }
            helper.runMigrationsAndValidate(TARGET_VERSION, listOf(AttendanceMigration17To18)).close()
            val database = createAttendanceDatabase(path.toString())
            try {
                assertEquals(listOf(SAMPLE_EPOCH_DAY), database.attendanceDao().getAll().map { it.attendedOnEpochDay })
                assertEquals(
                    listOf("session-1"),
                    database.classSessionStateDao().getSessionIdsBetween(SAMPLE_EPOCH_DAY, SAMPLE_EPOCH_DAY),
                )
            } finally {
                database.close()
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
