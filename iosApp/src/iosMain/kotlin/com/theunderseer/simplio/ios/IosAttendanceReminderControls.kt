package com.theunderseer.simplio.ios

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.theunderseer.simplio.feature.attendance.reminders.AttendanceRemindersCoordinator
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString

@Suppress("FunctionNaming")
@Composable
internal fun IosAttendanceReminderControls(
    reminders: AttendanceRemindersCoordinator,
    account: String,
    updating: Boolean,
    onEnabledChange: (Boolean) -> Unit,
) {
    val settings by reminders.settings.collectAsState()
    if (settings.account != account) return

    DropdownMenuItem(
        text = { Text("Attendance reminders") },
        onClick = { onEnabledChange(!settings.enabled) },
        enabled = !updating,
        trailingIcon = {
            Switch(checked = settings.enabled, onCheckedChange = null, enabled = !updating)
        },
        modifier = Modifier.semantics {
            role = Role.Switch
            toggleableState = ToggleableState(settings.enabled)
        },
    )
    if (settings.permissionDenied || settings.failed) {
        Column(Modifier.widthIn(max = 260.dp).padding(horizontal = 12.dp)) {
            if (settings.permissionDenied) {
                Text(
                    "Allow Simplio notifications in iPhone Settings.",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = ::openNotificationSettings) {
                    Text("Open Settings")
                }
            }
            if (settings.failed) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Couldn't update reminders.",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = reminders::retry) { Text("Retry") }
                }
            }
        }
    }
}

private fun openNotificationSettings() {
    val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
    UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>(), null)
}
