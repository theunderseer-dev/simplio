package com.theunderseer.simplio.feature.attendance.reminders

import kotlin.time.Instant

interface ReminderPreferencesStore {
    fun enabledSince(account: String): Instant?
    fun setEnabledSince(account: String, instant: Instant?)
    fun acknowledged(account: String, candidates: Set<String>, since: Instant): Set<String>
    fun remember(account: String, ids: Set<String>, now: Instant)
}
