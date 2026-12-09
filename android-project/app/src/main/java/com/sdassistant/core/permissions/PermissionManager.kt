package com.sdassistant.core.permissions

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PermissionStatus {
    GRANTED,
    DENIED,
    PERMANENTLY_DENIED
}

data class PermissionSnapshot(
    val recordAudio: PermissionStatus = PermissionStatus.DENIED,
    val readContacts: PermissionStatus = PermissionStatus.DENIED,
    val callPhone: PermissionStatus = PermissionStatus.DENIED,
    val postNotifications: PermissionStatus = PermissionStatus.GRANTED,
    val camera: PermissionStatus = PermissionStatus.DENIED
)

/**
 * Runtime permission manager that requests permissions strictly on demand,
 * tracks permanently denied states, and prevents crashes when permissions are absent.
 */
class PermissionManager(private val context: Context) {

    private val prefs = context.getSharedPreferences("sd_permission_state", Context.MODE_PRIVATE)
    private val _snapshot = MutableStateFlow(readSnapshot())
    val snapshot: StateFlow<PermissionSnapshot> = _snapshot.asStateFlow()

    fun isGranted(permission: String): Boolean {
        if (permission == Manifest.permission.POST_NOTIFICATIONS &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        ) {
            return true
        }
        return ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun hasMicrophonePermission(): Boolean = isGranted(Manifest.permission.RECORD_AUDIO)
    fun hasContactsPermission(): Boolean = isGranted(Manifest.permission.READ_CONTACTS)
    fun hasCallPhonePermission(): Boolean = isGranted(Manifest.permission.CALL_PHONE)
    fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            isGranted(Manifest.permission.POST_NOTIFICATIONS)

    fun requiredVoicePermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.filterNot { isGranted(it) }.toTypedArray()
    }

    fun markRequested(permission: String) {
        prefs.edit().putBoolean("requested_$permission", true).apply()
    }

    fun evaluateStatus(activity: Activity?, permission: String): PermissionStatus {
        if (isGranted(permission)) return PermissionStatus.GRANTED
        val requestedBefore = prefs.getBoolean("requested_$permission", false)
        if (activity != null && requestedBefore &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        ) {
            return PermissionStatus.PERMANENTLY_DENIED
        }
        return PermissionStatus.DENIED
    }

    fun refresh(activity: Activity? = null) {
        _snapshot.value = readSnapshot(activity)
    }

    fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    private fun readSnapshot(activity: Activity? = null): PermissionSnapshot {
        return PermissionSnapshot(
            recordAudio = evaluateStatus(activity, Manifest.permission.RECORD_AUDIO),
            readContacts = evaluateStatus(activity, Manifest.permission.READ_CONTACTS),
            callPhone = evaluateStatus(activity, Manifest.permission.CALL_PHONE),
            postNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                evaluateStatus(activity, Manifest.permission.POST_NOTIFICATIONS)
            } else {
                PermissionStatus.GRANTED
            },
            camera = evaluateStatus(activity, Manifest.permission.CAMERA)
        )
    }
}
