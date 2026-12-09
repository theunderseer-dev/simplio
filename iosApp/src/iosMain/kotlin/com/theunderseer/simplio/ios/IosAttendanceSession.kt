package com.theunderseer.simplio.ios

import com.theunderseer.simplio.feature.attendance.data.local.database.AttendanceDatabase
import com.theunderseer.simplio.feature.attendance.data.local.database.createAttendanceDatabase
import com.theunderseer.simplio.feature.attendance.data.local.seed.PackageTypeSeeder
import com.theunderseer.simplio.feature.attendance.data.local.seed.StudentGroupSeeder
import com.theunderseer.simplio.feature.attendance.data.remote.createFirestoreAttendanceSync
import com.theunderseer.simplio.feature.attendance.di.attendanceModule
import com.theunderseer.simplio.shared.firebase.FirestoreRestClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.koin.core.KoinApplication
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.koin.dsl.onClose

internal class IosAttendanceSession(databasePath: String, client: FirestoreRestClient) {
    val application: KoinApplication = koinApplication {
        modules(
            module {
                single<AttendanceDatabase> { createAttendanceDatabase(databasePath) } onClose { it?.close() }
            },
            attendanceModule(),
        )
    }

    val database: AttendanceDatabase get() = application.koin.get()
    val sync = createFirestoreAttendanceSync(database, client)

    suspend fun initialize() {
        withContext(Dispatchers.IO) {
            application.koin.get<PackageTypeSeeder>().seedDefaults()
            application.koin.get<StudentGroupSeeder>().seedDefaults()
        }
    }

    suspend fun close() {
        withContext(NonCancellable + Dispatchers.IO) {
            application.close()
        }
    }
}
