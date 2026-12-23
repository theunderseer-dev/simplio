package com.theunderseer.simplio.feature.attendance.reminders

import com.theunderseer.simplio.feature.attendance.data.local.database.AttendanceDatabase
import com.theunderseer.simplio.feature.attendance.data.local.repository.RoomClassAttendanceReminderSource
import com.theunderseer.simplio.feature.attendance.domain.model.ClassAttendanceReminder
import com.theunderseer.simplio.feature.attendance.resources.Res
import com.theunderseer.simplio.feature.attendance.resources.attendance_reminder_body
import com.theunderseer.simplio.feature.attendance.resources.attendance_reminder_title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.getString
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

data class AttendanceReminderSettings(
    val account: String? = null,
    val enabled: Boolean = false,
    val permissionDenied: Boolean = false,
    val failed: Boolean = false,
)

class AttendanceRemindersCoordinator(
    private val center: ClassNotificationCenter,
    private val preferences: ReminderPreferencesStore,
    private val diagnostics: Boolean = false,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = Clock.System,
    private val formatDate: (LocalDate) -> String = LocalDate::toString,
    private val log: (String) -> Unit = {},
) {
    private val mutex = Mutex()
    private var activeAccount: String? = null
    private val refresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val activationQueue = ReminderActivationQueue()
    private val mutableSettings = MutableStateFlow(AttendanceReminderSettings())

    val activations = activationQueue.pending
    val settings = mutableSettings.asStateFlow()

    suspend fun observeNativeEvents(onOpen: () -> Unit = {}): Unit = coroutineScope {
        center.events.collect { event ->
            when (event) {
                ClassNotificationEvent.Refresh -> refresh.tryEmit(Unit)
                is ClassNotificationEvent.Observed -> {
                    val identity = ClassNotificationIdentity.parse(event.id) ?: return@collect
                    trace("native callback: ${if (event.open) "opened" else "observed"}")
                    if (event.open) {
                        activationQueue.enqueue(identity)
                        onOpen()
                    }
                    val observedAt = clock.now()
                    launch {
                        guarded {
                            preferences.remember(identity.account, setOf(event.id), observedAt)
                        }
                    }
                }
            }
        }
    }

    fun acknowledge(activation: ClassNotificationIdentity) = activationQueue.acknowledge(activation)

    fun retry() {
        refresh.tryEmit(Unit)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun runForAccount(account: String, database: AttendanceDatabase) {
        guarded(account) {
            activeAccount = account
            mutableSettings.value = AttendanceReminderSettings(account, preferences.enabledSince(account) != null)
            clearReminderNotifications(center) { it?.account != account }
            activationQueue.removeAccounts { it != account }
        }
        val source = RoomClassAttendanceReminderSource(database)
        val changes = database.invalidationTracker.createFlow(
            "students",
            "student_packages",
            "attendance",
            "class_session_states",
            "class_schedules",
            "class_schedule_slots",
            "student_group_schedules",
            emitInitialState = true,
        ).map { Unit }
        val periodic = flow {
            while (true) {
                delay(RECONCILE_INTERVAL)
                emit(Unit)
            }
        }
        val onResume = refresh.onStart { emit(Unit) }.transformLatest {
            emit(Unit)
            delay(wakeDeliveryGrace)
            emit(Unit)
        }
        merge(changes, onResume, periodic).conflate().collect {
            guarded(account) {
                if (activeAccount == account) reconcile(account, source)
            }
        }
    }

    // The application deliberately keeps pending requests on a normal quit.
    suspend fun accountSignedOut(account: String) = guarded {
        if (activeAccount == account) {
            activeAccount = null
            mutableSettings.value = AttendanceReminderSettings()
            activationQueue.removeAccounts { it == account }
            clearReminderNotifications(center) { it?.account == account }
        }
    }

    suspend fun setEnabled(account: String, enabled: Boolean) {
        if (!enabled) {
            guarded(account) {
                if (activeAccount != account) return@guarded
                preferences.setEnabledSince(account, null)
                mutableSettings.value = AttendanceReminderSettings(account)
                clearReminderNotifications(center) { it?.account == account }
            }
            refresh.tryEmit(Unit)
            return
        }
        var shouldRequestPermission = false
        guarded(account) { shouldRequestPermission = activeAccount == account }
        if (!shouldRequestPermission) return
        // Request OS permission outside the mutex so sign-out and sync are never blocked.
        val permission = requestPermissionSafely(account)
        guarded(account) {
            if (activeAccount != account) return@guarded
            if (permission == NotificationAuthorization.ALLOWED && preferences.enabledSince(account) == null) {
                preferences.setEnabledSince(account, clock.now())
            }
            mutableSettings.value = AttendanceReminderSettings(
                account = account,
                enabled = permission == NotificationAuthorization.ALLOWED,
                permissionDenied = permission == NotificationAuthorization.DENIED,
                failed = permission == NotificationAuthorization.ERROR,
            )
        }
        refresh.tryEmit(Unit)
    }

    @Suppress("TooGenericExceptionCaught") // Notification platform bridges can throw runtime errors.
    private suspend fun requestPermissionSafely(account: String): NotificationAuthorization = try {
        withContext(ioDispatcher) { center.requestAuthorization() }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        reportFailure(account, error)
        NotificationAuthorization.ERROR
    }

    private suspend fun reconcile(account: String, source: RoomClassAttendanceReminderSource) {
        val since = preferences.enabledSince(account)
        val authorization = center.authorization()
        mutableSettings.value = AttendanceReminderSettings(
            account = account,
            enabled = since != null,
            permissionDenied = authorization == NotificationAuthorization.DENIED,
            failed = authorization == NotificationAuthorization.ERROR,
        )
        trace("enabled=${since != null}, authorization=$authorization")
        if (authorization == NotificationAuthorization.ERROR) return
        if (since == null || authorization != NotificationAuthorization.ALLOWED) {
            clearReminderNotifications(center) { it?.account == account }
            return
        }
        val now = clock.now()
        val from = maxOf(minOf(since, now), now - REMINDER_WINDOW)
        val notifications = buildReminderNotifications(
            account = account,
            candidates = source.getCandidates(from, now + REMINDER_WINDOW),
            formatDate = formatDate,
        )
        applyReminderPlan(center, preferences, account, notifications, from, now, ::trace)
        if (diagnostics) traceUpcomingReminders(center, notifications, now, ::trace)
    }

    private fun trace(message: String) {
        if (diagnostics) log("[reminders] $message")
    }

    @Suppress("TooGenericExceptionCaught") // Keep background reminder reconciliation isolated from callers.
    private suspend fun guarded(account: String? = null, block: suspend () -> Unit) = mutex.withLock {
        try {
            withContext(ioDispatcher) { block() }
        } catch (error: TimeoutCancellationException) {
            reportFailure(account, error)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            reportFailure(account, error)
        }
    }

    private fun reportFailure(account: String?, error: Exception) {
        log("Simplio could not update attendance reminders: ${error.message}")
        if (account != null && activeAccount == account) {
            mutableSettings.value = mutableSettings.value.copy(failed = true)
        }
    }

    private companion object {
        val RECONCILE_INTERVAL = 15.minutes
        val REMINDER_WINDOW = 14.days
    }
}

private const val MAX_TRACED_UPCOMING = 5

private suspend fun clearReminderNotifications(
    center: ClassNotificationCenter,
    filter: (ClassNotificationIdentity?) -> Boolean,
) {
    // The native bridge returns only notifications with the attendance prefix.
    val ids = (center.pending().keys + center.delivered()).filterTo(mutableSetOf()) {
        filter(ClassNotificationIdentity.parse(it))
    }
    center.remove(pending = ids, delivered = ids)
}

private suspend fun buildReminderNotifications(
    account: String,
    candidates: List<ClassAttendanceReminder>,
    formatDate: (LocalDate) -> String,
): List<ClassNotification> {
    val title = getString(Res.string.attendance_reminder_title)
    return candidates.map { (session, name) ->
        ClassNotification(
            id = ClassNotificationIdentity(account, session.id).id,
            title = title,
            body = getString(Res.string.attendance_reminder_body, formatDate(session.date), name),
            endsAt = session.endsAt,
        )
    }
}

private suspend fun applyReminderPlan(
    center: ClassNotificationCenter,
    preferences: ReminderPreferencesStore,
    account: String,
    notifications: List<ClassNotification>,
    from: Instant,
    now: Instant,
    trace: (String) -> Unit,
) {
    fun owned(id: String) = ClassNotificationIdentity.parse(id)?.account == account
    val pending = center.pending().filterKeys(::owned)
    val delivered = center.delivered().filterTo(mutableSetOf(), ::owned)
    val acknowledged = preferences.acknowledged(account, notifications.mapTo(mutableSetOf()) { it.id }, from)
    preferences.remember(account, delivered - acknowledged, now)
    val plan = planClassNotifications(notifications, pending, delivered, acknowledged, now)
    trace(
        "candidates=${notifications.size}, pending=${pending.size}, delivered=${delivered.size}, " +
            "new=${plan.schedule.size}, catchUp=${plan.catchUp.size}",
    )
    // Finish accepted OS writes before a signed-out account is cleared.
    withContext(NonCancellable) {
        center.remove(plan.removePending, plan.removeDelivered)
        plan.schedule.forEach { center.add(it, immediately = false) }
        plan.catchUp.forEach {
            center.add(it, immediately = true)
            preferences.remember(account, setOf(it.id), now)
        }
    }
}

private suspend fun traceUpcomingReminders(
    center: ClassNotificationCenter,
    notifications: List<ClassNotification>,
    now: Instant,
    trace: (String) -> Unit,
) {
    val confirmed = center.pending()
    val upcoming = notifications.filter { it.endsAt > now }.sortedBy { it.endsAt }.take(MAX_TRACED_UPCOMING)
    for (notification in upcoming) {
        trace("endsAt=${notification.endsAt}, queued=${confirmed[notification.id] == notification.revision}")
    }
    if (upcoming.isEmpty()) trace("no eligible upcoming classes")
}
