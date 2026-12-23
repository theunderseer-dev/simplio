package com.theunderseer.simplio.feature.attendance.reminders

import com.theunderseer.simplio.feature.attendance.fixtures.testSyncDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AttendanceRemindersCoordinatorTest {
    @Test
    fun `authorization error marks settings as failed without throwing or clearing`() = runTest {
        val account = "0".repeat(64)
        val ownNotificationId = "simplio.attendance.$account/session-1"
        val removedIds = mutableSetOf<String>()
        val center = object : ClassNotificationCenter {
            override val events: Flow<ClassNotificationEvent> = emptyFlow()
            override suspend fun authorization() = NotificationAuthorization.ERROR
            override suspend fun requestAuthorization() = NotificationAuthorization.ERROR
            override suspend fun pending() = mapOf(ownNotificationId to "rev-1")
            override suspend fun delivered() = emptySet<String>()
            override suspend fun remove(pending: Set<String>, delivered: Set<String>) {
                removedIds += pending
                removedIds += delivered
            }
            override suspend fun add(notification: ClassNotification, immediately: Boolean) = Unit
        }
        val database = testSyncDatabase()
        val reminders = AttendanceRemindersCoordinator(
            center = center,
            preferences = InMemoryReminderPreferences(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        val job = launch { reminders.runForAccount(account, database) }
        try {
            reminders.settings.first { it.account == account && it.failed }
            reminders.setEnabled(account, enabled = true)

            assertTrue(reminders.settings.value.failed)
            assertFalse(reminders.settings.value.enabled)
            assertFalse(reminders.settings.value.permissionDenied)
            assertEquals(emptySet(), removedIds)
        } finally {
            job.cancel()
            database.close()
        }
    }

    @Test
    fun `sign out completes while authorization prompt is pending and ignores late grant`() = runTest {
        val account = "1".repeat(64)
        val permissionGate = CompletableDeferred<NotificationAuthorization>()
        val center = object : ClassNotificationCenter {
            override val events: Flow<ClassNotificationEvent> = emptyFlow()
            override suspend fun authorization() = NotificationAuthorization.NOT_DETERMINED
            override suspend fun requestAuthorization() = permissionGate.await()
            override suspend fun pending() = emptyMap<String, String>()
            override suspend fun delivered() = emptySet<String>()
            override suspend fun remove(pending: Set<String>, delivered: Set<String>) = Unit
            override suspend fun add(notification: ClassNotification, immediately: Boolean) = Unit
        }
        val database = testSyncDatabase()
        val reminders = AttendanceRemindersCoordinator(
            center = center,
            preferences = InMemoryReminderPreferences(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        val accountJob = launch { reminders.runForAccount(account, database) }
        try {
            reminders.settings.first { it.account == account }
            val enableJob = launch { reminders.setEnabled(account, enabled = true) }
            reminders.accountSignedOut(account)
            assertEquals(null, reminders.settings.value.account)
            permissionGate.complete(NotificationAuthorization.ALLOWED)
            enableJob.join()
            assertEquals(null, reminders.settings.value.account)
            assertFalse(reminders.settings.value.enabled)
        } finally {
            accountJob.cancel()
            database.close()
        }
    }

    private class InMemoryReminderPreferences : ReminderPreferencesStore {
        private val enabled = mutableMapOf<String, Instant>()
        private val receipts = mutableMapOf<String, MutableMap<String, Instant>>()

        override fun enabledSince(account: String): Instant? = enabled[account]

        override fun setEnabledSince(account: String, instant: Instant?) {
            if (instant == null) enabled.remove(account) else enabled[account] = instant
        }

        override fun acknowledged(account: String, candidates: Set<String>, since: Instant): Set<String> {
            val entries = receipts[account] ?: return emptySet()
            return candidates.filterTo(mutableSetOf()) { (entries[it] ?: Instant.DISTANT_PAST) >= since }
        }

        override fun remember(account: String, ids: Set<String>, now: Instant) {
            val entries = receipts.getOrPut(account) { mutableMapOf() }
            ids.forEach { entries[it] = now }
        }
    }
}
