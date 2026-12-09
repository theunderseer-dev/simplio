package com.theunderseer.simplio.ios

import com.theunderseer.simplio.feature.attendance.domain.model.DefaultStudentGroups
import com.theunderseer.simplio.feature.attendance.domain.model.PackagePlan
import com.theunderseer.simplio.feature.attendance.domain.repository.PackageTypeRepository
import com.theunderseer.simplio.feature.attendance.domain.repository.StudentGroupRepository
import com.theunderseer.simplio.shared.firebase.FirebaseConfig
import com.theunderseer.simplio.shared.firebase.FirestoreRestClient
import com.theunderseer.simplio.shared.firebase.auth.FirebaseAuthApi
import com.theunderseer.simplio.shared.firebase.auth.FirebaseSession
import com.theunderseer.simplio.shared.firebase.auth.FirebaseSessionManager
import com.theunderseer.simplio.shared.firebase.createFirebaseHttpClient
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalForeignApi::class)
class IosAttendanceSessionTest {
    @Test
    fun `initialize seeds default groups and package types`() = runTest {
        val dir = "${NSTemporaryDirectory()}simplio-session-${NSUUID().UUIDString}"
        NSFileManager.defaultManager.createDirectoryAtPath(
            dir,
            withIntermediateDirectories = true,
            attributes = null,
            error = null,
        )
        val dbPath = "$dir/simplio.db"
        val http = createFirebaseHttpClient()
        val sessions = FirebaseSessionManager(
            object : FirebaseAuthApi {
                override suspend fun signIn(email: String, password: String) =
                    FirebaseSession("owner", "id", "refresh", 3600)

                override suspend fun refreshSession(refreshToken: String) =
                    FirebaseSession("owner", "id", "refresh", 3600)
            },
        )
        val client = FirestoreRestClient(http, FirebaseConfig("key", "project"), sessions, "owner")
        val session = IosAttendanceSession(dbPath, client)
        try {
            session.initialize()
            val groups = session.application.koin.get<StudentGroupRepository>().getAll()
            val packages = session.application.koin.get<PackageTypeRepository>().getAll()
            assertEquals(DefaultStudentGroups.ALL.map { it.name }, groups.map { it.name })
            assertEquals(PackagePlan.entries.map { it.packageName }.toSet(), packages.map { it.name }.toSet())
        } finally {
            session.close()
            http.close()
            NSFileManager.defaultManager.removeItemAtPath(dir, error = null)
        }
    }
}
