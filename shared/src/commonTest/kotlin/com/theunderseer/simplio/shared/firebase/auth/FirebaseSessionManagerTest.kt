package com.theunderseer.simplio.shared.firebase.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class FirebaseSessionManagerTest {
    private val initialSession = FirebaseSession(
        userId = "user-123",
        idToken = "initial-id-token",
        refreshToken = "initial-refresh-token",
        expiresInSeconds = 3_600,
    )

    private val refreshedSession = FirebaseSession(
        userId = "user-123",
        idToken = "new-id-token",
        refreshToken = "new-refresh-token",
        expiresInSeconds = 3_600,
    )

    @Test
    fun `a rejected sign-in validation never exposes an authenticated session`() = runTest {
        val manager = FirebaseSessionManager(FakeAuthApi())

        assertFailsWith<IllegalStateException> {
            manager.signIn("owner@example.com", "test-password") { candidate ->
                assertSame(initialSession, candidate)
                assertNull(manager.session.value)
                error("Email verification required")
            }
        }
        assertNull(manager.session.value)
    }

    @Test
    fun `returns valid session without refreshing`() = runTest {
        val api = FakeAuthApi()
        val clock = TestClock()
        val manager = FirebaseSessionManager(api, clock)

        manager.signIn("owner@example.com", "test-password")
        clock += 3_539.seconds

        assertSame(initialSession, manager.getValidSession())
        assertEquals(emptyList(), api.requestedRefreshTokens)
    }

    @Test
    fun `parallel requests refresh session only once`() = runTest {
        val api = FakeAuthApi()
        val clock = TestClock()
        val manager = FirebaseSessionManager(api, clock)
        val refreshStarted = CompletableDeferred<Unit>()
        val finishRefresh = CompletableDeferred<Unit>()

        api.refreshHandler = {
            refreshStarted.complete(Unit)
            finishRefresh.await()
            refreshedSession
        }

        manager.signIn("owner@example.com", "test-password")
        clock += 3_540.seconds

        val requests = List(5) {
            async { manager.getValidSession() }
        }

        refreshStarted.await()
        finishRefresh.complete(Unit)

        requests.awaitAll().forEach { session ->
            assertSame(refreshedSession, session)
        }

        assertEquals(
            listOf(initialSession.refreshToken),
            api.requestedRefreshTokens,
        )
        assertSame(refreshedSession, manager.session.value)
    }

    @Test
    fun `signing out during refresh does not restore session`() = runTest {
        val api = FakeAuthApi()
        val clock = TestClock()
        val manager = FirebaseSessionManager(api, clock)
        val refreshStarted = CompletableDeferred<Unit>()
        val finishRefresh = CompletableDeferred<Unit>()

        api.refreshHandler = {
            refreshStarted.complete(Unit)
            finishRefresh.await()
            refreshedSession
        }

        manager.signIn("owner@example.com", "test-password")
        clock += 3_540.seconds

        val request = async { manager.getValidSession() }

        refreshStarted.await()
        manager.signOut()
        finishRefresh.complete(Unit)

        assertFailsWith<CancellationException> {
            request.await()
        }

        assertNull(manager.session.value)
    }

    @Test
    fun `invalid refresh token clears session`() = runTest {
        val api = FakeAuthApi()
        val clock = TestClock()
        val store = FakeSessionStore()
        val manager = FirebaseSessionManager(api, clock, store)

        api.refreshHandler = {
            throw FirebaseAuthException(
                statusCode = 400,
                requiresSignIn = true,
            )
        }

        manager.signIn("owner@example.com", "test-password", rememberSession = true)
        clock += 3_540.seconds

        assertFailsWith<FirebaseAuthException> {
            manager.getValidSession()
        }

        assertNull(manager.session.value)
        assertNull(store.saved)
        assertEquals(listOf(false), store.clearInteractions)
    }

    @Test
    fun `invalid background refresh still requires sign-in when Keychain cleanup fails`() = runTest {
        val authError = FirebaseAuthException(statusCode = 400, requiresSignIn = true)
        val api = FakeAuthApi().apply { refreshHandler = { throw authError } }
        val clock = TestClock()
        val store = FakeSessionStore()
        val manager = FirebaseSessionManager(api, clock, store)
        manager.signIn("owner@example.com", "test-password", rememberSession = true)
        store.failClear = true
        clock += 3_540.seconds

        val failure = assertFailsWith<FirebaseAuthException> { manager.getValidSession() }
        assertSame(authError, failure)
        assertIs<FirebaseSessionStorageException>(failure.suppressedExceptions.single())
        assertNull(manager.session.value)
        assertEquals(listOf(false), store.clearInteractions)
    }

    @Test
    fun `background refresh retries an unsaved token even if Firebase returns it again`() = runTest {
        val clock = TestClock()
        val store = FakeSessionStore()
        val manager = FirebaseSessionManager(FakeAuthApi(), clock, store)
        manager.signIn("owner@example.com", "test-password", rememberSession = true)
        store.requireInteractionForWrite = true
        clock += 3_540.seconds

        assertSame(refreshedSession, manager.getValidSession())
        assertSame(refreshedSession, manager.session.value)
        assertEquals(initialSession.refreshToken, store.saved?.refreshToken)
        assertEquals(listOf(true, false), store.writeInteractions)

        store.requireInteractionForWrite = false
        clock += 3_540.seconds
        assertSame(refreshedSession, manager.getValidSession())
        assertEquals(refreshedSession.refreshToken, store.saved?.refreshToken)
        assertEquals(listOf(true, false, false), store.writeInteractions)
    }

    @Test
    fun `temporary refresh failure preserves session for retry`() = runTest {
        val api = FakeAuthApi()
        val clock = TestClock()
        val manager = FirebaseSessionManager(api, clock)

        api.refreshHandler = {
            throw FirebaseAuthException(
                statusCode = 503,
                requiresSignIn = false,
            )
        }

        manager.signIn("owner@example.com", "test-password")
        clock += 3_540.seconds

        assertFailsWith<FirebaseAuthException> {
            manager.getValidSession()
        }

        assertSame(initialSession, manager.session.value)

        api.refreshHandler = { refreshedSession }

        assertSame(refreshedSession, manager.getValidSession())
        assertEquals(2, api.requestedRefreshTokens.size)
    }

    @Test
    fun `opted in sign-in can be restored after a restart and sign-out removes it`() = runTest {
        val api = FakeAuthApi()
        val store = FakeSessionStore()
        val manager = FirebaseSessionManager(api, sessionStore = store)
        manager.signIn("owner@example.com", "test-password", rememberSession = true)
        assertEquals(initialSession.refreshToken, store.saved?.refreshToken)

        val restarted = FirebaseSessionManager(api, sessionStore = store)
        assertSame(
            refreshedSession,
            restarted.restoreSession { candidate ->
                assertSame(refreshedSession, candidate)
                assertNull(restarted.session.value)
            },
        )
        assertEquals(listOf(initialSession.refreshToken), api.requestedRefreshTokens)
        assertEquals(refreshedSession.refreshToken, store.saved?.refreshToken)
        assertEquals(listOf(true, false), store.writeInteractions)

        restarted.signOut()
        assertNull(restarted.session.value)
        assertNull(FirebaseSessionManager(api, sessionStore = store).restoreSession())
        assertEquals(listOf(true), store.clearInteractions)
    }

    @Test
    fun `restore skips rewriting an unchanged refresh token`() = runTest {
        val store = FakeSessionStore().apply {
            saved = RememberedFirebaseSession(initialSession.userId, initialSession.refreshToken)
            requireInteractionForWrite = true
        }
        val api = FakeAuthApi().apply { refreshHandler = { initialSession } }
        val manager = FirebaseSessionManager(api, sessionStore = store)

        assertSame(initialSession, manager.restoreSession())
        assertSame(initialSession, manager.session.value)
        assertEquals(emptyList(), store.writeInteractions)
    }

    @Test
    fun `temporary write failure during restore keeps the confirmed session`() = runTest {
        val store = FakeSessionStore().apply {
            saved = RememberedFirebaseSession(initialSession.userId, initialSession.refreshToken)
            requireInteractionForWrite = true
        }
        val manager = FirebaseSessionManager(FakeAuthApi(), sessionStore = store)

        assertSame(refreshedSession, manager.restoreSession())
        assertSame(refreshedSession, manager.session.value)
        assertEquals(initialSession.refreshToken, store.saved?.refreshToken)
        assertEquals(listOf(false), store.writeInteractions)

        store.requireInteractionForWrite = false
        manager.retrySavingRememberedSession()
        manager.retrySavingRememberedSession()
        assertEquals(refreshedSession.refreshToken, store.saved?.refreshToken)
        assertEquals(listOf(false, false), store.writeInteractions)
    }

    @Test
    fun `manual retry authorizes reading and saving while automatic restore stays silent`() = runTest {
        val store = FakeSessionStore().apply {
            saved = RememberedFirebaseSession(initialSession.userId, initialSession.refreshToken)
            requireInteractionForRead = true
            requireInteractionForWrite = true
        }
        val api = FakeAuthApi()
        val manager = FirebaseSessionManager(api, sessionStore = store)

        assertFailsWith<FirebaseSessionStorageException> { manager.restoreSession() }
        assertEquals(emptyList(), api.requestedRefreshTokens)
        assertSame(refreshedSession, manager.restoreSession(allowUserInteraction = true))
        assertEquals(listOf(false, true), store.readInteractions)
        assertEquals(listOf(true), store.writeInteractions)
        assertEquals(refreshedSession.refreshToken, store.saved?.refreshToken)
    }

    @Test
    fun `sign-in without remember me clears an older saved account`() = runTest {
        val store = FakeSessionStore()
        store.saved = RememberedFirebaseSession("other-user", "old-token")
        val manager = FirebaseSessionManager(FakeAuthApi(), sessionStore = store)
        manager.signIn("owner@example.com", "test-password")

        assertSame(initialSession, manager.session.value)
        assertNull(store.saved)
        assertEquals(listOf(true), store.clearInteractions)
    }

    @Test
    fun `temporary restore failure retains saved session while invalid credentials remove it`() = runTest {
        val api = FakeAuthApi()
        val store = FakeSessionStore()
        store.saved = RememberedFirebaseSession(initialSession.userId, initialSession.refreshToken)
        val manager = FirebaseSessionManager(api, sessionStore = store)
        api.refreshHandler = { throw FirebaseAuthException(503, requiresSignIn = false) }
        assertFailsWith<FirebaseAuthException> { manager.restoreSession() }
        assertEquals(initialSession.refreshToken, store.saved?.refreshToken)
        assertNull(manager.session.value)

        api.refreshHandler = { throw FirebaseAuthException(400, requiresSignIn = true) }
        assertNull(manager.restoreSession())
        assertNull(store.saved)
        assertEquals(listOf(false), store.clearInteractions)
    }

    @Test
    fun `restore rejects a refresh response for a different account`() = runTest {
        val store = FakeSessionStore()
        store.saved = RememberedFirebaseSession("other-user", initialSession.refreshToken)
        val manager = FirebaseSessionManager(FakeAuthApi(), sessionStore = store)

        assertNull(manager.restoreSession())
        assertNull(manager.session.value)
        assertNull(store.saved)
        assertEquals(listOf(false), store.clearInteractions)
    }

    @Test
    fun `sign-out during restore prevents both session activation and credential re-saving`() = runTest {
        val api = FakeAuthApi()
        val store = FakeSessionStore()
        store.saved = RememberedFirebaseSession(initialSession.userId, initialSession.refreshToken)
        val manager = FirebaseSessionManager(api, sessionStore = store)
        val refreshStarted = CompletableDeferred<Unit>()
        val finishRefresh = CompletableDeferred<Unit>()
        api.refreshHandler = {
            refreshStarted.complete(Unit)
            finishRefresh.await()
            refreshedSession
        }

        val restore = async { manager.restoreSession() }
        refreshStarted.await()
        manager.signOut()
        finishRefresh.complete(Unit)

        assertFailsWith<CancellationException> { restore.await() }
        assertNull(manager.session.value)
        assertNull(store.saved)
    }

    @Test
    fun `failed sign-out keeps the session visible until stored credentials can be cleared`() = runTest {
        val store = FakeSessionStore()
        val manager = FirebaseSessionManager(FakeAuthApi(), sessionStore = store)
        manager.signIn("owner@example.com", "test-password", rememberSession = true)
        store.failClear = true

        assertFailsWith<FirebaseSessionStorageException> { manager.signOut() }
        assertSame(initialSession, manager.session.value)
        assertEquals(initialSession.refreshToken, store.saved?.refreshToken)
    }

    @Test
    fun `wall-clock jump across device sleep refreshes expired token even without uptime progress`() = runTest {
        val api = FakeAuthApi()
        val clock = TestClock()
        val manager = FirebaseSessionManager(api, clock)

        manager.signIn("owner@example.com", "test-password")
        // Simulate 10m awake + 70m lid-closed sleep (80m UTC wall-clock elapsed, zero monotonic delay).
        clock += 80.minutes

        assertSame(refreshedSession, manager.getValidSession())
        assertEquals(listOf(initialSession.refreshToken), api.requestedRefreshTokens)
    }

    @Test
    fun `refreshAfterUnauthorized forces refresh of rejected token and coalesces concurrent callers`() = runTest {
        val api = FakeAuthApi()
        val clock = TestClock()
        val manager = FirebaseSessionManager(api, clock)
        val refreshStarted = CompletableDeferred<Unit>()
        val finishRefresh = CompletableDeferred<Unit>()

        api.refreshHandler = {
            refreshStarted.complete(Unit)
            finishRefresh.await()
            refreshedSession
        }

        manager.signIn("owner@example.com", "test-password")
        clock += 10.seconds

        val callers = List(5) {
            async { manager.refreshAfterUnauthorized(initialSession.idToken) }
        }
        refreshStarted.await()
        finishRefresh.complete(Unit)

        callers.awaitAll().forEach { session ->
            assertSame(refreshedSession, session)
        }
        assertSame(refreshedSession, manager.refreshAfterUnauthorized(initialSession.idToken))
        assertEquals(listOf(initialSession.refreshToken), api.requestedRefreshTokens)
    }

    @Test
    fun `sessionExpired distinguishes background credential revocation from explicit sign-out`() = runTest {
        val api = FakeAuthApi()
        val clock = TestClock()
        val manager = FirebaseSessionManager(api, clock)
        assertFalse(manager.sessionExpired.value)

        manager.signIn("owner@example.com", "test-password")
        assertFalse(manager.sessionExpired.value)

        api.refreshHandler = { throw FirebaseAuthException(statusCode = 400, requiresSignIn = true) }
        assertFailsWith<FirebaseAuthException> {
            manager.refreshAfterUnauthorized(initialSession.idToken)
        }
        assertNull(manager.session.value)
        assertTrue(manager.sessionExpired.value)

        manager.signIn("owner@example.com", "test-password")
        assertFalse(manager.sessionExpired.value)

        manager.signOut()
        assertFalse(manager.sessionExpired.value)
    }

    private class TestClock(private var current: Instant = Instant.parse("2026-12-18T09:00:00Z")) : Clock {
        override fun now(): Instant = current

        operator fun plusAssign(duration: Duration) {
            current += duration
        }
    }

    private class FakeSessionStore : FirebaseSessionStore {
        var saved: RememberedFirebaseSession? = null
        var failClear = false
        var requireInteractionForRead = false
        var requireInteractionForWrite = false
        val readInteractions = mutableListOf<Boolean>()
        val writeInteractions = mutableListOf<Boolean>()
        val clearInteractions = mutableListOf<Boolean>()

        override suspend fun read(allowUserInteraction: Boolean): RememberedFirebaseSession? {
            readInteractions += allowUserInteraction
            if (requireInteractionForRead && !allowUserInteraction) {
                throw FirebaseSessionStorageException(operation = FirebaseSessionStorageOperation.Read)
            }
            return saved
        }

        override suspend fun write(session: RememberedFirebaseSession, allowUserInteraction: Boolean) {
            writeInteractions += allowUserInteraction
            if (requireInteractionForWrite && !allowUserInteraction) {
                throw FirebaseSessionStorageException(
                    operation = FirebaseSessionStorageOperation.Write,
                    isTemporarilyUnavailable = true,
                )
            }
            saved = session
        }

        override suspend fun clear(allowUserInteraction: Boolean) {
            clearInteractions += allowUserInteraction
            if (failClear) throw FirebaseSessionStorageException()
            saved = null
        }
    }

    private inner class FakeAuthApi : FirebaseAuthApi {
        val requestedRefreshTokens = mutableListOf<String>()

        var refreshHandler: suspend () -> FirebaseSession = {
            refreshedSession
        }

        override suspend fun signIn(email: String, password: String): FirebaseSession = initialSession

        override suspend fun refreshSession(refreshToken: String): FirebaseSession {
            requestedRefreshTokens += refreshToken
            return refreshHandler()
        }
    }
}
