package com.sdassistant.tools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import com.sdassistant.core.permissions.PermissionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder

data class PendingToolConfirmation(
    val callId: String,
    val toolName: String,
    val summary: String,
    val details: Map<String, String>
)

data class ToolExecutionResult(
    val success: Boolean,
    val message: String,
    val data: Map<String, String> = emptyMap()
)

/**
 * Native Android ToolExecutionEngine for Gemini Live Function Calling.
 * Validates arguments, checks runtime permissions and app availability,
 * enforces explicit Boss confirmation before sensitive actions (calls, WhatsApp, Gmail),
 * and returns real structured results to Gemini.
 */
class ToolExecutionEngine(
    private val context: Context,
    private val permissionManager: PermissionManager
) {
    private val _pendingConfirmation = MutableStateFlow<PendingToolConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingToolConfirmation?> =
        _pendingConfirmation.asStateFlow()

    @Volatile
    private var confirmationDeferred: CompletableDeferred<Boolean>? = null

    fun resolveConfirmation(approved: Boolean) {
        confirmationDeferred?.complete(approved)
        confirmationDeferred = null
        _pendingConfirmation.value = null
    }

    suspend fun execute(
        callId: String,
        toolName: String,
        args: JsonObject
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        try {
            when (toolName) {
                "openApp" -> openApp(args.str("packageName"))
                "getBatteryInfo" -> getBatteryInfo()
                "toggleFlashlight" -> toggleFlashlight(args.bool("enabled"))
                "openCamera" -> openCamera()
                "openSettings" -> openSettings()
                "openWifiSettings" -> openWifiSettings()
                "openBluetoothSettings" -> openBluetoothSettings()
                "setMediaVolume" -> setMediaVolume(args.int("level"))
                "searchContact" -> searchContact(args.str("contactName"))
                "callContact" -> callContact(callId, args.str("contactName"))
                "sendWhatsAppMessage" -> sendWhatsAppMessage(
                    callId,
                    args.str("contactName"),
                    args.str("message")
                )
                "sendGmail" -> sendGmail(
                    callId,
                    args.str("recipientEmail"),
                    args.str("subject"),
                    args.str("body")
                )
                "setAlarm" -> setAlarm(args.int("hour"), args.int("minute"))
                else -> ToolExecutionResult(false, "Unknown tool requested: $toolName")
            }
        } catch (e: SecurityException) {
            ToolExecutionResult(false, "Missing Android permission: ${e.message}")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Tool execution error: ${e.message ?: "unknown error"}")
        }
    }

    private fun openApp(packageName: String?): ToolExecutionResult {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) {
            return ToolExecutionResult(false, "Missing required argument: packageName.")
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return ToolExecutionResult(
                false,
                "App with package '$pkg' is not installed or cannot be launched."
            )
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return ToolExecutionResult(true, "Opened app $pkg.", mapOf("packageName" to pkg))
    }

    private fun getBatteryInfo(): ToolExecutionResult {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val batteryStatus = context.registerReceiver(null, filter)
            ?: return ToolExecutionResult(false, "Unable to read battery status.")

        val level = batteryStatus.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = batteryStatus.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryStatus.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempC = batteryStatus.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0

        return ToolExecutionResult(
            success = true,
            message = "Battery is at $pct%, ${if (charging) "charging" else "not charging"}, temperature ${tempC}C.",
            data = mapOf(
                "percentage" to pct.toString(),
                "charging" to charging.toString(),
                "temperatureC" to tempC.toString()
            )
        )
    }

    private fun toggleFlashlight(enabled: Boolean?): ToolExecutionResult {
        if (enabled == null) {
            return ToolExecutionResult(false, "Missing required boolean argument: enabled.")
        }
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val torchCameraId = cameraManager.cameraIdList.firstOrNull { id ->
            val chars = cameraManager.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val lensFacing = chars.get(CameraCharacteristics.LENS_FACING)
            hasFlash && lensFacing == CameraCharacteristics.LENS_FACING_BACK
        } ?: cameraManager.cameraIdList.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return ToolExecutionResult(false, "No camera flashlight hardware found on this device.")

        cameraManager.setTorchMode(torchCameraId, enabled)
        return ToolExecutionResult(
            true,
            "Flashlight turned ${if (enabled) "ON" else "OFF"}.",
            mapOf("enabled" to enabled.toString())
        )
    }

    private fun openCamera(): ToolExecutionResult {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            return ToolExecutionResult(false, "No camera application available on this device.")
        }
        context.startActivity(intent)
        return ToolExecutionResult(true, "Camera launched.")
    }

    private fun openSettings(): ToolExecutionResult {
        val intent = Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return ToolExecutionResult(true, "Opened Android Settings.")
    }

    private fun openWifiSettings(): ToolExecutionResult {
        val intent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return ToolExecutionResult(true, "Opened Wi-Fi settings.")
    }

    private fun openBluetoothSettings(): ToolExecutionResult {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return ToolExecutionResult(true, "Opened Bluetooth settings.")
    }

    private fun setMediaVolume(level: Int?): ToolExecutionResult {
        if (level == null || level !in 0..100) {
            return ToolExecutionResult(false, "Volume level must be an integer between 0 and 100.")
        }
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = ((level / 100.0) * maxVol).toInt().coerceIn(0, maxVol)
        audioManager.setStreamVolume(
            AudioManager.STREAM_MUSIC,
            target,
            AudioManager.FLAG_SHOW_UI
        )
        return ToolExecutionResult(
            true,
            "Media volume set to $level% ($target/$maxVol).",
            mapOf("level" to level.toString(), "streamStep" to target.toString())
        )
    }

    private fun searchContact(contactName: String?): ToolExecutionResult {
        val query = contactName?.trim().orEmpty()
        if (query.isEmpty()) {
            return ToolExecutionResult(false, "Please provide a contact name to search.")
        }
        if (!permissionManager.hasContactsPermission()) {
            return ToolExecutionResult(
                false,
                "READ_CONTACTS permission is not granted. Please grant Contacts permission first."
            )
        }

        val matches = lookupContacts(query)
        if (matches.isEmpty()) {
            return ToolExecutionResult(false, "No contact found matching '$query'.")
        }
        val summary = matches.take(5).joinToString("; ") { "${it.first}: ${it.second}" }
        return ToolExecutionResult(
            true,
            "Found contacts: $summary",
            mapOf("primaryName" to matches.first().first, "primaryPhone" to matches.first().second)
        )
    }

    private suspend fun callContact(callId: String, contactName: String?): ToolExecutionResult {
        val name = contactName?.trim().orEmpty()
        if (name.isEmpty()) {
            return ToolExecutionResult(false, "Missing required argument: contactName.")
        }
        if (!permissionManager.hasContactsPermission()) {
            return ToolExecutionResult(
                false,
                "READ_CONTACTS permission is required to look up '$name'."
            )
        }
        val match = lookupContacts(name).firstOrNull()
            ?: return ToolExecutionResult(false, "Could not find a phone number for '$name'.")

        val approved = requestUserConfirmation(
            PendingToolConfirmation(
                callId = callId,
                toolName = "callContact",
                summary = "Call ${match.first} (${match.second})?",
                details = mapOf("Contact" to match.first, "Number" to match.second)
            )
        )
        if (!approved) {
            return ToolExecutionResult(false, "Boss cancelled the call to ${match.first}.")
        }

        val action = if (permissionManager.hasCallPhonePermission()) {
            Intent.ACTION_CALL
        } else {
            Intent.ACTION_DIAL
        }
        val intent = Intent(action, Uri.parse("tel:${Uri.encode(match.second)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        val verb = if (action == Intent.ACTION_CALL) "Calling" else "Opened dialer for"
        return ToolExecutionResult(true, "$verb ${match.first} (${match.second}).")
    }

    private suspend fun sendWhatsAppMessage(
        callId: String,
        contactName: String?,
        message: String?
    ): ToolExecutionResult {
        val name = contactName?.trim().orEmpty()
        val body = message?.trim().orEmpty()
        if (name.isEmpty() || body.isEmpty()) {
            return ToolExecutionResult(false, "Both contactName and message are required.")
        }
        val whatsappPkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pkg ->
            context.packageManager.getLaunchIntentForPackage(pkg) != null
        } ?: return ToolExecutionResult(false, "WhatsApp is not installed on this device.")

        if (!permissionManager.hasContactsPermission()) {
            return ToolExecutionResult(
                false,
                "READ_CONTACTS permission is required to resolve WhatsApp number for '$name'."
            )
        }
        val match = lookupContacts(name).firstOrNull()
            ?: return ToolExecutionResult(false, "No phone number found in Contacts for '$name'.")

        val approved = requestUserConfirmation(
            PendingToolConfirmation(
                callId = callId,
                toolName = "sendWhatsAppMessage",
                summary = "Send WhatsApp message to ${match.first}?",
                details = mapOf(
                    "Recipient" to "${match.first} (${match.second})",
                    "Message" to body
                )
            )
        )
        if (!approved) {
            return ToolExecutionResult(false, "Boss cancelled the WhatsApp message to ${match.first}.")
        }

        val cleanPhone = match.second.replace(Regex("[^0-9]"), "")
        val encodedMsg = URLEncoder.encode(body, "UTF-8")
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$cleanPhone&text=$encodedMsg")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(whatsappPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return ToolExecutionResult(
            true,
            "Opened WhatsApp chat with ${match.first} pre-filled with your message ready to send."
        )
    }

    private suspend fun sendGmail(
        callId: String,
        recipientEmail: String?,
        subject: String?,
        body: String?
    ): ToolExecutionResult {
        val email = recipientEmail?.trim().orEmpty()
        val subj = subject?.trim().orEmpty()
        val msgBody = body?.trim().orEmpty()
        if (email.isEmpty() || !email.contains("@")) {
            return ToolExecutionResult(false, "Please provide a valid recipientEmail address.")
        }

        val approved = requestUserConfirmation(
            PendingToolConfirmation(
                callId = callId,
                toolName = "sendGmail",
                summary = "Open Gmail draft to $email?",
                details = mapOf(
                    "To" to email,
                    "Subject" to subj.ifEmpty { "(no subject)" },
                    "Body" to msgBody
                )
            )
        )
        if (!approved) {
            return ToolExecutionResult(false, "Boss cancelled sending the Gmail email to $email.")
        }

        val gmailInstalled = context.packageManager
            .getLaunchIntentForPackage("com.google.android.gm") != null

        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            putExtra(Intent.EXTRA_EMAIL, arrayOf(email))
            putExtra(Intent.EXTRA_SUBJECT, subj)
            putExtra(Intent.EXTRA_TEXT, msgBody)
            if (gmailInstalled) setPackage("com.google.android.gm")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            return ToolExecutionResult(false, "No email app (Gmail) available on this device.")
        }
        context.startActivity(intent)
        return ToolExecutionResult(
            true,
            "Prepared Gmail compose screen to $email with subject '$subj'."
        )
    }

    private fun setAlarm(hour: Int?, minute: Int?): ToolExecutionResult {
        if (hour == null || minute == null || hour !in 0..23 || minute !in 0..59) {
            return ToolExecutionResult(
                false,
                "Invalid alarm time. Hour must be 0..23 and minute must be 0..59."
            )
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(context.packageManager) == null) {
            return ToolExecutionResult(false, "No clock/alarm app available to set alarm.")
        }
        context.startActivity(intent)
        val formatted = String.format("%02d:%02d", hour, minute)
        return ToolExecutionResult(true, "Alarm set for $formatted.", mapOf("time" to formatted))
    }

    private suspend fun requestUserConfirmation(req: PendingToolConfirmation): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        confirmationDeferred = deferred
        _pendingConfirmation.value = req
        return deferred.await()
    }

    private fun lookupContacts(nameQuery: String): List<Pair<String, String>> {
        val results = mutableListOf<Pair<String, String>>()
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("%$nameQuery%")

        context.contentResolver.query(
            uri,
            projection,
            selection,
            selectionArgs,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext() && results.size < 10) {
                val n = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                val p = if (numIdx >= 0) cursor.getString(numIdx) else null
                if (!n.isNullOrBlank() && !p.isNullOrBlank()) {
                    results.add(n to p)
                }
            }
        }
        return results
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.content
    private fun JsonObject.int(key: String): Int? = this[key]?.jsonPrimitive?.intOrNull
    private fun JsonObject.bool(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull
}
