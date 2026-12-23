package com.theunderseer.simplio.feature.attendance.reminders

import com.theunderseer.simplio.shared.crypto.sha256Hex

private const val NOTIFICATION_PREFIX = "simplio.attendance."
private const val ACCOUNT_HASH_LENGTH = 64
private const val MAX_SESSION_ID_LENGTH = 280

data class ClassNotificationIdentity(val account: String, val sessionId: String) {
    val id: String get() = "$NOTIFICATION_PREFIX$account/$sessionId"

    companion object {
        fun parse(id: String): ClassNotificationIdentity? {
            if (!id.startsWith(NOTIFICATION_PREFIX)) return null
            val payload = id.removePrefix(NOTIFICATION_PREFIX)
            val account = payload.substringBefore('/')
            val sessionId = payload.substringAfter('/', missingDelimiterValue = "")
            val validAccount = account.length == ACCOUNT_HASH_LENGTH &&
                account.all { it in '0'..'9' || it in 'a'..'f' }
            val validSession = sessionId.isNotEmpty() && sessionId.length <= MAX_SESSION_ID_LENGTH && '/' !in sessionId
            return if (validAccount && validSession) ClassNotificationIdentity(account, sessionId) else null
        }
    }
}

fun reminderAccount(userId: String?): String = sha256Hex(if (userId == null) "local" else "firebase:$userId")
