package com.theunderseer.simplio.feature.attendance.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.theunderseer.simplio.feature.attendance.data.local.entity.AttendanceEntity
import com.theunderseer.simplio.feature.attendance.data.local.model.ClassAttendancePresence
import com.theunderseer.simplio.feature.attendance.data.local.model.ClassAttendanceRow
import com.theunderseer.simplio.feature.attendance.data.local.model.StudentAttendanceDate

@Dao
interface AttendanceDao {
    @Query(
        """
        SELECT DISTINCT attendance.attendedOnEpochDay
        FROM attendance
        INNER JOIN student_packages ON student_packages.id = attendance.packageId
        WHERE student_packages.studentId = :studentId
        """,
    )
    suspend fun getAttendanceDatesForStudent(studentId: Int): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(attendance: AttendanceEntity): Long

    @Upsert
    suspend fun save(attendance: AttendanceEntity)

    @Query(
        """
        SELECT DISTINCT attendance.attendedOnEpochDay, attendance.sessionId, students.groupId
        FROM attendance
        INNER JOIN student_packages ON student_packages.id = attendance.packageId
        INNER JOIN students ON students.id = student_packages.studentId
        WHERE attendance.attendedOnEpochDay BETWEEN :firstDay AND :lastDay
        """,
    )
    suspend fun getClassAttendancePresence(firstDay: Long, lastDay: Long): List<ClassAttendancePresence>

    @Query(
        """
        SELECT DISTINCT student_packages.studentId, attendance.attendedOnEpochDay
        FROM attendance
        INNER JOIN student_packages ON student_packages.id = attendance.packageId
        """,
    )
    suspend fun getAllAttendanceDatesByStudent(): List<StudentAttendanceDate>

    @Query(
        """
        SELECT attendance.*
        FROM attendance
        INNER JOIN (
            SELECT sp.id
            FROM student_packages sp
            WHERE sp.id = (
                SELECT sp2.id
                FROM student_packages sp2
                WHERE sp2.studentId = sp.studentId
                ORDER BY sp2.purchasedOnEpochDay DESC, sp2.id DESC
                LIMIT 1
            )
        ) latest_packages ON latest_packages.id = attendance.packageId
        ORDER BY attendance.packageId, attendance.attendedOnEpochDay
        """,
    )
    suspend fun getForLatestPackages(): List<AttendanceEntity>

    @Query("SELECT * FROM attendance ORDER BY packageId, attendedOnEpochDay")
    suspend fun getAll(): List<AttendanceEntity>

    @Query(
        """
        SELECT *
        FROM attendance
        WHERE packageId = :packageId
        ORDER BY attendedOnEpochDay
        """,
    )
    suspend fun getForPackage(packageId: Int): List<AttendanceEntity>

    @Query(
        """
        DELETE FROM attendance
        WHERE packageId = :packageId
          AND attendedOnEpochDay = :attendedOnEpochDay
        """,
    )
    suspend fun deleteForPackageOnDate(packageId: Int, attendedOnEpochDay: Long)

    @Query(
        """
        SELECT MIN(attendedOnEpochDay)
        FROM attendance
        """,
    )
    suspend fun getFirstAttendanceEpochDay(): Long?

    @Query(
        """
    SELECT
        attendance.attendedOnEpochDay,
        attendance.sessionId,
        students.id AS studentId,
        students.fullName,
        students.groupId,
        SUM(attendance.visitCount) AS visitCount
    FROM attendance
    INNER JOIN student_packages
        ON student_packages.id = attendance.packageId
    INNER JOIN students
        ON students.id = student_packages.studentId
    WHERE attendance.attendedOnEpochDay IN (
        SELECT DISTINCT attendedOnEpochDay
        FROM attendance
        WHERE :beforeEpochDay IS NULL
            OR attendedOnEpochDay < :beforeEpochDay
        ORDER BY attendedOnEpochDay DESC
        LIMIT :limit
    )
    GROUP BY
        attendance.attendedOnEpochDay,
        attendance.sessionId,
        students.id,
        students.fullName,
        students.groupId
    ORDER BY
        attendance.attendedOnEpochDay DESC,
        students.fullName COLLATE NOCASE,
        students.id
    """,
    )
    suspend fun getClassHistoryPage(beforeEpochDay: Long?, limit: Int): List<ClassAttendanceRow>
}
