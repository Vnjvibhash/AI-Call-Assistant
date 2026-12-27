package `in`.innovateria.aicallassistant.permissions

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat

class PermissionManager(private val context: Context) {

    companion object {
        const val REQUEST_CODE_DEFAULT_DIALER = 2001
        const val REQUEST_CODE_CALL_SCREENING = 2002
        const val REQUEST_CODE_BATTERY_OPTIMIZATION = 2003
    }

    private val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    fun isDefaultDialer(): Boolean {
        val defaultPackage = telecomManager.defaultDialerPackage
        return defaultPackage != null && defaultPackage == context.packageName
    }

    fun requestDefaultDialer(activity: Activity): Boolean {
        if (isDefaultDialer()) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(Context.ROLE_SERVICE) as RoleManager
            if (roleManager.isRoleAvailable(RoleManager.ROLE_DIALER) && !roleManager.isRoleHeld(RoleManager.ROLE_DIALER)) {
                val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_DIALER)
                @Suppress("DEPRECATION")
                activity.startActivityForResult(intent, REQUEST_CODE_DEFAULT_DIALER)
                return true
            }
        }

        @Suppress("DEPRECATION")
        val intent = Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).apply {
            putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, context.packageName)
        }
        @Suppress("DEPRECATION")
        activity.startActivityForResult(intent, REQUEST_CODE_DEFAULT_DIALER)
        return true
    }

    fun isCallScreeningRoleHeld(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(Context.ROLE_SERVICE) as RoleManager
            return roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        }
        return false
    }

    fun requestCallScreeningRole(activity: Activity): Boolean {
        if (isCallScreeningRoleHeld()) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(Context.ROLE_SERVICE) as RoleManager
            if (roleManager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && !roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)) {
                val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
                @Suppress("DEPRECATION")
                activity.startActivityForResult(intent, REQUEST_CODE_CALL_SCREENING)
                return true
            }
        }
        return false
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun requestIgnoreBatteryOptimizations(activity: Activity): Boolean {
        if (isIgnoringBatteryOptimizations()) return false
        return try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, REQUEST_CODE_BATTERY_OPTIMIZATION)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getPermissionStatus(): Map<String, Boolean> {
        val permissions = mutableMapOf<String, Boolean>()
        permissions["isDefaultDialer"] = isDefaultDialer()
        permissions["isCallScreeningHeld"] = isCallScreeningRoleHeld()
        permissions["ignoringBatteryOptimizations"] = isIgnoringBatteryOptimizations()
        permissions["readPhoneState"] = ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        permissions["answerPhoneCalls"] = ContextCompat.checkSelfPermission(context, android.Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        permissions["readCallLog"] = ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        permissions["recordAudio"] = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        permissions["readContacts"] = ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions["postNotifications"] = ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            permissions["postNotifications"] = true
        }
        return permissions
    }
}
