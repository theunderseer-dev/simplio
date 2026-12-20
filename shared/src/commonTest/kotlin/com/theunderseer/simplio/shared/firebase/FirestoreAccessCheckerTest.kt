package com.theunderseer.simplio.shared.firebase

import com.theunderseer.simplio.shared.firebase.auth.FirebaseAuthApi
import com.theunderseer.simplio.shared.firebase.auth.FirebaseSession
import com.theunderseer.simplio.shared.firebase.auth.FirebaseSessionManager
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FirestoreAccessCheckerTest {
    private val config = FirebaseConfig(apiKey = "test-key", projectId = "test-project")

    @Test
    fun `checkAccess refreshes rejected 401 token once and succeeds`() = runTest {
        val seenTokens = mutableListOf<String>()
        val sessions = FirebaseSessionManager(object : FirebaseAuthApi {
            override suspend fun signIn(email: String, password: String) =
                FirebaseSession("user-1", "stale-token", "refresh-1", 3600)

            override suspend fun refreshSession(refreshToken: String) =
                FirebaseSession("user-1", "fresh-token", "refresh-2", 3600)
        })
        sessions.signIn("owner@example.com", "test-password")

        val http = createFirebaseHttpClient(
            MockEngine { request ->
                seenTokens += request.headers["Authorization"].orEmpty()
                assertEquals("1", request.url.parameters["pageSize"])
                assertEquals(
                    "/v1/projects/test-project/databases/(default)/documents/users/user-1/students",
                    request.url.encodedPath,
                )
                if (request.headers["Authorization"] == "Bearer stale-token") {
                    respond("{}", HttpStatusCode.Unauthorized)
                } else {
                    respond("{}")
                }
            },
        )
        try {
            val checker = FirestoreAccessChecker(http, config, sessions)
            checker.checkAccess()
            assertEquals(listOf("Bearer stale-token", "Bearer fresh-token"), seenTokens)
        } finally {
            http.close()
        }
    }

    @Test
    fun `checkAccess reports 403 permission denial and rejects traversal segments`() = runTest {
        val sessions = FirebaseSessionManager(object : FirebaseAuthApi {
            override suspend fun signIn(email: String, password: String) =
                FirebaseSession("user-1", "token-1", "refresh-1", 3600)

            override suspend fun refreshSession(refreshToken: String) = error("Not expected")
        })
        sessions.signIn("owner@example.com", "test-password")

        val http = createFirebaseHttpClient(MockEngine { respond("{}", HttpStatusCode.Forbidden) })
        try {
            val checker = FirestoreAccessChecker(http, config, sessions)
            val failure = assertFailsWith<FirestoreAccessException> { checker.checkAccess() }
            assertEquals(403, failure.statusCode)
            assertFailsWith<IllegalArgumentException> {
                checker.checkAccess(FirebaseSession("../other", "token-1", "refresh-1", 3600))
            }
        } finally {
            http.close()
        }
    }
}
