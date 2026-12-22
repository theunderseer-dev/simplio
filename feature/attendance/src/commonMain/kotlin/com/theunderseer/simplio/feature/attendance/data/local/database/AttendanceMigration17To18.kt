package com.theunderseer.simplio.feature.attendance.data.local.database

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

private const val VERSION_17 = 17
private const val VERSION_18 = 18

object AttendanceMigration17To18 : Migration(VERSION_17, VERSION_18) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("DROP INDEX IF EXISTS `index_attendance_packageId`")
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_attendance_attendedOnEpochDay` " +
                "ON `attendance` (`attendedOnEpochDay`)",
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_class_session_states_dateEpochDay` " +
                "ON `class_session_states` (`dateEpochDay`)",
        )
    }
}
