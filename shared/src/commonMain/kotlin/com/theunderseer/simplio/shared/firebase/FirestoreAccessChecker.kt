package com.theunderseer.simplio.shared.firebase

import com.theunderseer.simplio.shared.firebase.auth.FirebaseSession
import com.theunderseer.simplio.shared.firebase.auth.FirebaseSessionManager
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments

class FirestoreAccessChecker(
    private val httpClient: HttpClient,
    private val config: FirebaseConfig,
    private val sessionManager: FirebaseSessionManager,
) {
    init {
        requireFirestoreProjectId(config.projectId)
    }

    suspend fun checkAccess() {
        val initialSession = sessionManager.getValidSession()
        try {
            checkAccess(initialSession)
        } catch (error: FirestoreAccessException) {
            if (error.statusCode != HttpStatusCode.Unauthorized.value) throw error
            val refreshedSession = sessionManager.refreshAfterUnauthorized(initialSession.idToken)
            checkAccess(refreshedSession)
        }
    }

    suspend fun checkAccess(session: FirebaseSession) {
        requireFirestoreSegment(session.userId)
        val url = URLBuilder("https://firestore.googleapis.com/v1/").apply {
            appendPathSegments(
                "projects",
                config.projectId,
                "databases",
                "(default)",
                "documents",
                "users",
                session.userId,
                "students",
            )
            parameters.append("pageSize", "1")
        }.buildString()
        val response = httpClient.get(url) {
            bearerAuth(session.idToken)
        }

        if (response.status != HttpStatusCode.OK) {
            response.discardResponseBody()
            throw FirestoreAccessException(response.status.value)
        }
    }
}

internal class FirestoreAccessException(val statusCode: Int) :
    IllegalStateException("Firestore access check failed: HTTP $statusCode")
