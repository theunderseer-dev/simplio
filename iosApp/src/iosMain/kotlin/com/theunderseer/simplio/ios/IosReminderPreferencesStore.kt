package com.theunderseer.simplio.ios

import com.theunderseer.simplio.feature.attendance.reminders.ReminderPreferencesStore
import com.theunderseer.simplio.shared.crypto.sha256Hex
import platform.Foundation.NSNumber
import platform.Foundation.NSUserDefaults
import kotlin.time.Instant

private const val KEY_PREFIX = "com.theunderseer.simplio.attendance-reminders."

internal class IosReminderPreferencesStore(
    private val defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults,
) : ReminderPreferencesStore {
    override fun enabledSince(account: String): Instant? {
        val number = defaults.objectForKey(enabledKey(account)) as? NSNumber ?: return null
        return Instant.fromEpochMilliseconds(number.longLongValue)
    }

    override fun setEnabledSince(account: String, instant: Instant?) {
        val key = enabledKey(account)
        if (instant == null) {
            defaults.removeObjectForKey(key)
        } else {
            defaults.setObject(NSNumber(longLong = instant.toEpochMilliseconds()), forKey = key)
        }
    }

    override fun acknowledged(account: String, candidates: Set<String>, since: Instant): Set<String> {
        val cutoff = since.toEpochMilliseconds()
        val stored = readReceipts(account)
        val retained = stored.filterValues { it >= cutoff }
        if (retained.size != stored.size) writeReceipts(account, retained)
        return candidates.filterTo(mutableSetOf()) { (retained[sha256Hex(it)] ?: Long.MIN_VALUE) >= cutoff }
    }

    override fun remember(account: String, ids: Set<String>, now: Instant) {
        if (ids.isEmpty()) return
        val updated = readReceipts(account).toMutableMap()
        val millis = now.toEpochMilliseconds()
        ids.forEach { updated[sha256Hex(it)] = millis }
        writeReceipts(account, updated)
    }

    private fun readReceipts(account: String): Map<String, Long> {
        val raw = defaults.dictionaryForKey(receiptsKey(account)) ?: return emptyMap()
        return buildMap {
            raw.forEach { (key, value) ->
                val name = key as? String ?: return@forEach
                val millis = (value as? NSNumber)?.longLongValue ?: return@forEach
                put(name, millis)
            }
        }
    }

    private fun writeReceipts(account: String, receipts: Map<String, Long>) {
        val key = receiptsKey(account)
        if (receipts.isEmpty()) {
            defaults.removeObjectForKey(key)
        } else {
            defaults.setObject(receipts.mapValues { NSNumber(longLong = it.value) }, forKey = key)
        }
    }

    private fun enabledKey(account: String): String = "$KEY_PREFIX$account.enabledSince"

    private fun receiptsKey(account: String): String = "$KEY_PREFIX$account.receipts"
}
