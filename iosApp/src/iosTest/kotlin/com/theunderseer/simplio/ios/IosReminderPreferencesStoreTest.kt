package com.theunderseer.simplio.ios

import platform.Foundation.NSUserDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class IosReminderPreferencesStoreTest {
    @Test
    fun storesEnabledSinceAndPrunesExpiredReceiptsPerAccount() {
        val suiteName = "com.theunderseer.simplio.test.reminders"
        val defaults = checkNotNull(NSUserDefaults(suiteName = suiteName))
        try {
            val store = IosReminderPreferencesStore(defaults)
            val firstAccount = "a".repeat(64)
            val secondAccount = "b".repeat(64)
            val enabledAt = Instant.parse("2026-12-01T10:00:00Z")
            val oldReceipt = "simplio.attendance.$firstAccount/old-session"
            val freshReceipt = "simplio.attendance.$firstAccount/fresh-session"

            assertNull(store.enabledSince(firstAccount))
            store.setEnabledSince(firstAccount, enabledAt)
            assertEquals(enabledAt, store.enabledSince(firstAccount))
            assertNull(store.enabledSince(secondAccount))

            store.remember(firstAccount, setOf(oldReceipt), Instant.parse("2026-11-30T10:00:00Z"))
            store.remember(firstAccount, setOf(freshReceipt), Instant.parse("2026-12-02T10:00:00Z"))
            val acknowledged = store.acknowledged(firstAccount, setOf(oldReceipt, freshReceipt), enabledAt)
            assertEquals(setOf(freshReceipt), acknowledged)

            store.setEnabledSince(firstAccount, null)
            assertNull(store.enabledSince(firstAccount))
        } finally {
            defaults.removePersistentDomainForName(suiteName)
        }
    }
}
