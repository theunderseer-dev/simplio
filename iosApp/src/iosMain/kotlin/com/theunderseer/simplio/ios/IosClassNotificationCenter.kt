package com.theunderseer.simplio.ios

import com.theunderseer.simplio.feature.attendance.reminders.ClassNotification
import com.theunderseer.simplio.feature.attendance.reminders.ClassNotificationCenter
import com.theunderseer.simplio.feature.attendance.reminders.ClassNotificationEvent
import com.theunderseer.simplio.feature.attendance.reminders.NotificationAuthorization
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitSecond
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeZoneForSecondsFromGMT
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationSignificantTimeChangeNotification
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatus
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNCalendarNotificationTrigger
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationCategory
import platform.UserNotifications.UNNotificationCategoryOptionCustomDismissAction
import platform.UserNotifications.UNNotificationDefaultActionIdentifier
import platform.UserNotifications.UNNotificationDismissActionIdentifier
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Clock
import kotlin.time.Instant

private const val REMINDER_PREFIX = "simplio.attendance."
private const val REMINDER_CATEGORY = "simplio.attendance"
private const val REVISION_KEY = "revision"

internal class IosClassNotificationCenter private constructor(private val center: UNUserNotificationCenter) :
    ClassNotificationCenter {
    private val incoming = Channel<ClassNotificationEvent>(Channel.UNLIMITED)
    private val delegate = ReminderDelegate(incoming)
    override val events = incoming.receiveAsFlow()

    override suspend fun authorization(): NotificationAuthorization = suspendCancellableCoroutine { continuation ->
        center.getNotificationSettingsWithCompletionHandler { settings ->
            if (!continuation.isActive) return@getNotificationSettingsWithCompletionHandler
            continuation.resume(mapAuthorizationStatus(settings?.authorizationStatus))
        }
    }

    override suspend fun requestAuthorization(): NotificationAuthorization {
        val current = authorization()
        if (current != NotificationAuthorization.NOT_DETERMINED) return current
        val options = UNAuthorizationOptionAlert or UNAuthorizationOptionSound
        val error = suspendCancellableCoroutine<String?> { continuation ->
            center.requestAuthorizationWithOptions(options) { _, err ->
                if (continuation.isActive) continuation.resume(err?.localizedDescription)
            }
        }
        return if (error != null) NotificationAuthorization.ERROR else authorization()
    }

    override suspend fun pending(): Map<String, String> = suspendCancellableCoroutine { continuation ->
        center.getPendingNotificationRequestsWithCompletionHandler { requests ->
            if (!continuation.isActive) return@getPendingNotificationRequestsWithCompletionHandler
            val result = buildMap {
                requests.orEmpty().forEach { item ->
                    val request = item as? UNNotificationRequest ?: return@forEach
                    if (request.identifier.startsWith(REMINDER_PREFIX)) {
                        val revision = request.content.userInfo[REVISION_KEY] as? String ?: ""
                        put(request.identifier, revision)
                    }
                }
            }
            continuation.resume(result)
        }
    }

    override suspend fun delivered(): Set<String> = suspendCancellableCoroutine { continuation ->
        center.getDeliveredNotificationsWithCompletionHandler { notifications ->
            if (!continuation.isActive) return@getDeliveredNotificationsWithCompletionHandler
            val result = buildSet {
                notifications.orEmpty().forEach { item ->
                    val notification = item as? UNNotification ?: return@forEach
                    val identifier = notification.request.identifier
                    if (identifier.startsWith(REMINDER_PREFIX)) add(identifier)
                }
            }
            continuation.resume(result)
        }
    }

    override suspend fun remove(pending: Set<String>, delivered: Set<String>) {
        if (pending.isNotEmpty()) center.removePendingNotificationRequestsWithIdentifiers(pending.toList())
        if (delivered.isNotEmpty()) center.removeDeliveredNotificationsWithIdentifiers(delivered.toList())
    }

    override suspend fun add(notification: ClassNotification, immediately: Boolean) {
        val request = buildNotificationRequest(notification, immediately, Clock.System.now())
        suspendCancellableCoroutine { continuation ->
            center.addNotificationRequest(request) { error ->
                if (!continuation.isActive) return@addNotificationRequest
                if (error != null) {
                    continuation.resumeWithException(IllegalStateException(error.localizedDescription))
                } else {
                    continuation.resume(Unit)
                }
            }
        }
    }

    private fun install() {
        center.delegate = delegate
        val category = UNNotificationCategory.categoryWithIdentifier(
            identifier = REMINDER_CATEGORY,
            actions = emptyList<Any>(),
            intentIdentifiers = emptyList<String>(),
            options = UNNotificationCategoryOptionCustomDismissAction,
        )
        center.setNotificationCategories(setOf(category))
        val notifications = NSNotificationCenter.defaultCenter
        listOf(
            UIApplicationDidBecomeActiveNotification,
            UIApplicationSignificantTimeChangeNotification,
        ).forEach { name ->
            notifications.addObserverForName(name, null, NSOperationQueue.mainQueue) {
                incoming.trySend(ClassNotificationEvent.Refresh)
            }
        }
    }

    private class ReminderDelegate(private val incoming: Channel<ClassNotificationEvent>) :
        NSObject(),
        UNUserNotificationCenterDelegateProtocol {
        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            willPresentNotification: UNNotification,
            withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
        ) {
            val identifier = willPresentNotification.request.identifier
            if (!identifier.startsWith(REMINDER_PREFIX)) {
                withCompletionHandler(0u)
                return
            }
            incoming.trySend(ClassNotificationEvent.Observed(identifier, open = false))
            val options = UNNotificationPresentationOptionBanner or
                UNNotificationPresentationOptionList or
                UNNotificationPresentationOptionSound
            withCompletionHandler(options)
        }

        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            didReceiveNotificationResponse: UNNotificationResponse,
            withCompletionHandler: () -> Unit,
        ) {
            val identifier = didReceiveNotificationResponse.notification.request.identifier
            if (identifier.startsWith(REMINDER_PREFIX)) {
                when (didReceiveNotificationResponse.actionIdentifier) {
                    UNNotificationDefaultActionIdentifier ->
                        incoming.trySend(ClassNotificationEvent.Observed(identifier, open = true))
                    UNNotificationDismissActionIdentifier ->
                        incoming.trySend(ClassNotificationEvent.Observed(identifier, open = false))
                }
            }
            withCompletionHandler()
        }
    }

    companion object {
        private var instance: IosClassNotificationCenter? = null

        /** Installed before Compose mounts so a cold-start notification tap is queued immediately. */
        fun open(): IosClassNotificationCenter = instance ?: IosClassNotificationCenter(
            UNUserNotificationCenter.currentNotificationCenter(),
        ).also {
            it.install()
            instance = it
        }
    }
}

internal fun mapAuthorizationStatus(status: UNAuthorizationStatus?): NotificationAuthorization = when (status) {
    UNAuthorizationStatusAuthorized,
    UNAuthorizationStatusProvisional,
    UNAuthorizationStatusEphemeral,
    -> NotificationAuthorization.ALLOWED
    UNAuthorizationStatusNotDetermined -> NotificationAuthorization.NOT_DETERMINED
    else -> NotificationAuthorization.DENIED
}

internal fun buildNotificationRequest(
    notification: ClassNotification,
    immediately: Boolean,
    now: Instant,
): UNNotificationRequest {
    val content = UNMutableNotificationContent().apply {
        setTitle(notification.title)
        setBody(notification.body)
        setSound(UNNotificationSound.defaultSound())
        setCategoryIdentifier(REMINDER_CATEGORY)
        setUserInfo(mapOf(REVISION_KEY to notification.revision))
    }
    val trigger = if (!immediately && notification.endsAt > now) {
        calendarTrigger(notification.endsAt.epochSeconds)
    } else {
        null
    }
    return UNNotificationRequest.requestWithIdentifier(notification.id, content, trigger)
}

private fun calendarTrigger(epochSeconds: Long): UNCalendarNotificationTrigger {
    val calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian).apply {
        timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
    }
    val date = NSDate.dateWithTimeIntervalSince1970(epochSeconds.toDouble())
    val units = NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or
        NSCalendarUnitHour or NSCalendarUnitMinute or NSCalendarUnitSecond
    val components = calendar.components(units, fromDate = date).apply {
        this.calendar = calendar
        timeZone = calendar.timeZone
    }
    return UNCalendarNotificationTrigger.triggerWithDateMatchingComponents(components, repeats = false)
}
