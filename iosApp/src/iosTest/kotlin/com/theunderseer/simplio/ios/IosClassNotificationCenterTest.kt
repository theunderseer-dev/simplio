package com.theunderseer.simplio.ios

import com.theunderseer.simplio.feature.attendance.reminders.ClassNotification
import com.theunderseer.simplio.feature.attendance.reminders.ClassNotificationIdentity
import com.theunderseer.simplio.feature.attendance.reminders.NotificationAuthorization
import platform.Foundation.timeIntervalSince1970
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNCalendarNotificationTrigger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class IosClassNotificationCenterTest {
    @Test
    fun mapsAllNotificationAuthorizationStatuses() {
        assertEquals(NotificationAuthorization.ALLOWED, mapAuthorizationStatus(UNAuthorizationStatusAuthorized))
        assertEquals(NotificationAuthorization.ALLOWED, mapAuthorizationStatus(UNAuthorizationStatusProvisional))
        assertEquals(NotificationAuthorization.ALLOWED, mapAuthorizationStatus(UNAuthorizationStatusEphemeral))
        assertEquals(
            NotificationAuthorization.NOT_DETERMINED,
            mapAuthorizationStatus(UNAuthorizationStatusNotDetermined),
        )
        assertEquals(NotificationAuthorization.DENIED, mapAuthorizationStatus(UNAuthorizationStatusDenied))
        assertEquals(NotificationAuthorization.DENIED, mapAuthorizationStatus(null))
    }

    @Test
    fun buildsScheduledRequestWithRevisionAndUtcTrigger() {
        val now = Clock.System.now()
        val endsAt = Instant.fromEpochSeconds((now + 2.hours).epochSeconds)
        val id = ClassNotificationIdentity("a".repeat(64), "test-schedule:slot-1:20700").id
        val notification = ClassNotification(id, "Track attendance", "Monday · Yoga", endsAt)

        val request = buildNotificationRequest(notification, immediately = false, now = now)

        assertEquals(id, request.identifier)
        assertEquals("Track attendance", request.content.title)
        assertEquals("Monday · Yoga", request.content.body)
        assertEquals("simplio.attendance", request.content.categoryIdentifier)
        assertNotNull(request.content.sound)
        assertEquals(notification.revision, request.content.userInfo["revision"])
        val trigger = assertIs<UNCalendarNotificationTrigger>(request.trigger)
        assertEquals(endsAt.epochSeconds, trigger.nextTriggerDate()?.timeIntervalSince1970?.toLong())
    }

    @Test
    fun buildsImmediateRequestWithoutTriggerForCatchUpOrPastClass() {
        val now = Clock.System.now()
        val id = ClassNotificationIdentity("b".repeat(64), "test-schedule:slot-1:20700").id
        val future = ClassNotification(id, "Track attendance", "Monday · Yoga", now + 2.hours)
        val past = future.copy(endsAt = now - 1.hours)

        assertNull(buildNotificationRequest(future, immediately = true, now = now).trigger)
        assertNull(buildNotificationRequest(past, immediately = false, now = now).trigger)
    }
}
