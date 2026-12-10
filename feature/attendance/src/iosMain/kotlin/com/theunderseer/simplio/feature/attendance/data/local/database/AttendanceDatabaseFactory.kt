package com.theunderseer.simplio.feature.attendance.data.local.database

import androidx.room.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

fun createAttendanceDatabase(path: String): AttendanceDatabase = Room
    .databaseBuilder<AttendanceDatabase>(name = path)
    .configureAttendanceDatabase()
    .setQueryCoroutineContext(Dispatchers.IO)
    .build()
