package com.theunderseer.simplio.ios

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import com.theunderseer.simplio.feature.attendance.presentation.IosAttendanceHome
import com.theunderseer.simplio.feature.attendance.reminders.AttendanceRemindersCoordinator
import com.theunderseer.simplio.feature.attendance.reminders.reminderAccount
import com.theunderseer.simplio.shared.firebase.FirebaseConfig
import com.theunderseer.simplio.shared.firebase.FirestoreAccessChecker
import com.theunderseer.simplio.shared.firebase.FirestoreRestClient
import com.theunderseer.simplio.shared.firebase.auth.FirebaseAuthClient
import com.theunderseer.simplio.shared.firebase.auth.FirebaseSessionManager
import com.theunderseer.simplio.shared.firebase.auth.FirebaseSessionStorageException
import com.theunderseer.simplio.shared.firebase.createFirebaseHttpClient
import com.theunderseer.simplio.shared.firebase.presentation.FirebaseSignInGate
import com.theunderseer.simplio.shared.presentation.theme.SimplioTheme
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterFullStyle
import platform.Foundation.NSLog
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeZoneForSecondsFromGMT
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.UIKit.UIViewController
import kotlin.time.Instant

private const val SECONDS_PER_DAY = 86_400L

/** Call from AppDelegate didFinishLaunchingWithOptions so cold-start taps reach the delegate. */
fun installNotificationCenter() {
    IosClassNotificationCenter.open()
}

fun makeAppController(
    apiKey: String,
    projectId: String,
    databasePath: (String, String) -> String?,
    diagnostics: Boolean = false,
): UIViewController {
    val notificationCenter = IosClassNotificationCenter.open()
    val reminders = AttendanceRemindersCoordinator(
        center = notificationCenter,
        preferences = IosReminderPreferencesStore(),
        diagnostics = diagnostics,
        formatDate = ::formatReminderDate,
        log = { NSLog("%@", it) },
    )
    return ComposeUIViewController {
        SimplioTheme {
            Surface(Modifier.fillMaxSize()) {
                if (apiKey.isBlank() || projectId.isBlank()) {
                    Box(
                        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Set the Firebase project ID and API key in Firebase.local.xcconfig to sign in.")
                    }
                } else {
                    SignedInAttendance(FirebaseConfig(apiKey, projectId), reminders, databasePath)
                }
            }
        }
    }
}

@Suppress("FunctionNaming") // Compose UI functions use PascalCase.
@Composable
private fun SignedInAttendance(
    config: FirebaseConfig,
    reminders: AttendanceRemindersCoordinator,
    databasePath: (String, String) -> String?,
) {
    val http = remember(config) { createFirebaseHttpClient() }
    DisposableEffect(http) { onDispose { http.close() } }
    val auth = remember(http, config) { FirebaseAuthClient(http, config) }
    val sessions = remember(auth, config.projectId) {
        FirebaseSessionManager(auth, sessionStore = IosFirebaseSessionStore(config.projectId))
    }
    val access = remember(http, config, sessions) { FirestoreAccessChecker(http, config, sessions) }
    val keychainAvailability = remember { keychainAvailabilityEvents() }

    LaunchedEffect(reminders) {
        reminders.observeNativeEvents()
    }
    LaunchedEffect(sessions, reminders) {
        var previous: String? = null
        sessions.session.map { it?.userId }.distinctUntilChanged().collect { current ->
            previous?.takeIf { it != current }?.let {
                reminders.accountSignedOut(reminderAccount(it))
            }
            previous = current
        }
    }

    FirebaseSignInGate(
        sessions,
        access,
        auth,
        keychainAvailability = keychainAvailability,
        formModifier = Modifier.safeDrawingPadding(),
    ) { session ->
        key(session.userId) {
            AccountAttendanceHost(
                userId = session.userId,
                http = http,
                config = config,
                sessions = sessions,
                reminders = reminders,
                databasePath = databasePath,
            )
        }
    }
}

@Suppress("FunctionNaming") // Compose UI functions use PascalCase.
@Composable
private fun AccountAttendanceHost(
    userId: String,
    http: HttpClient,
    config: FirebaseConfig,
    sessions: FirebaseSessionManager,
    reminders: AttendanceRemindersCoordinator,
    databasePath: (String, String) -> String?,
) {
    val scope = rememberCoroutineScope()
    val account = remember(userId) { reminderAccount(userId) }
    var updatingReminders by remember(account) { mutableStateOf(false) }
    var signingOut by remember { mutableStateOf(false) }
    var signOutFailed by remember { mutableStateOf(false) }
    val client = remember(userId, sessions) {
        FirestoreRestClient(http, config, sessions, userId = userId)
    }
    var attempt by remember(client) { mutableIntStateOf(0) }
    var activeSession by remember(client) { mutableStateOf<IosAttendanceSession?>(null) }
    var loadFailed by remember(client) { mutableStateOf(false) }

    LaunchedEffect(client, attempt) {
        loadFailed = false
        activeSession = null
        openAttendanceSession(config.projectId, userId, client, databasePath, { activeSession = it }, {
            loadFailed = true
        }) { activeSession = null }
    }
    LaunchedEffect(activeSession, reminders, account) {
        activeSession?.let { reminders.runForAccount(account, it.database) }
    }
    val activations by reminders.activations.collectAsState()
    val pendingReminder = activations.firstOrNull { it.account == account }

    IosAttendanceHome(
        database = activeSession?.database,
        sync = activeSession?.sync,
        dependencies = activeSession?.application?.koin,
        loadFailed = loadFailed,
        onRetry = { attempt++ },
        onSignOut = {
            if (!signingOut) {
                signingOut = true
                scope.launchSignOut(sessions, { signOutFailed = true }) { signingOut = false }
            }
        },
        reminderSessionId = pendingReminder?.sessionId,
        onReminderHandled = { pendingReminder?.let(reminders::acknowledge) },
        additionalOptions = {
            IosAttendanceReminderControls(reminders, account, updatingReminders) { enabled ->
                updatingReminders = true
                scope.launchReminderToggle(reminders, account, enabled) { updatingReminders = false }
            }
        },
    )
    if (signOutFailed) {
        SignOutFailedDialog(onDismiss = { signOutFailed = false })
    }
}

private fun formatReminderDate(date: LocalDate): String {
    val formatter = NSDateFormatter().apply {
        dateStyle = NSDateFormatterFullStyle
        timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
    }
    val epochSeconds = Instant.fromEpochSeconds(date.toEpochDays() * SECONDS_PER_DAY).epochSeconds
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(epochSeconds.toDouble()))
}

private fun CoroutineScope.launchSignOut(
    sessions: FirebaseSessionManager,
    onFailed: () -> Unit,
    onFinished: () -> Unit,
) {
    launch {
        try {
            sessions.signOut()
        } catch (_: FirebaseSessionStorageException) {
            onFailed()
        } finally {
            onFinished()
        }
    }
}

private fun CoroutineScope.launchReminderToggle(
    reminders: AttendanceRemindersCoordinator,
    account: String,
    enabled: Boolean,
    onFinished: () -> Unit,
) {
    launch {
        try {
            reminders.setEnabled(account, enabled)
        } finally {
            onFinished()
        }
    }
}

private suspend fun openAttendanceSession(
    projectId: String,
    userId: String,
    client: FirestoreRestClient,
    databasePath: (String, String) -> String?,
    onOpened: (IosAttendanceSession) -> Unit,
    onFailed: () -> Unit,
    onClosed: () -> Unit,
) {
    var opened: IosAttendanceSession? = null
    try {
        val path = withContext(Dispatchers.IO) { checkNotNull(databasePath(projectId, userId)) }
        opened = IosAttendanceSession(path, client)
        opened.initialize()
        onOpened(opened)
        awaitCancellation()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        onFailed()
    } finally {
        onClosed()
        opened?.close()
    }
}

@Suppress("FunctionNaming") // Compose UI functions use PascalCase.
@Composable
private fun SignOutFailedDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Couldn't sign out") },
        text = { Text("Couldn't clear the saved sign-in in Keychain. Unlock your device and try again.") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}

private fun keychainAvailabilityEvents(): Flow<Unit> = callbackFlow {
    val center = NSNotificationCenter.defaultCenter
    val observers = listOf(
        UIApplicationDidBecomeActiveNotification,
        UIApplicationProtectedDataDidBecomeAvailable,
    ).map { notification ->
        center.addObserverForName(notification, null, NSOperationQueue.mainQueue) { trySend(Unit) }
    }
    awaitClose { observers.forEach { center.removeObserver(it) } }
}.conflate()
