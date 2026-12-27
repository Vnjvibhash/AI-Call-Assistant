package `in`.innovateria.aicallassistant.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import `in`.innovateria.aicallassistant.MainActivity

class CallMonitorService : Service() {

    companion object {
        private const val TAG = "CallMonitorService"
        const val CHANNEL_ID = "ai_call_monitor_channel"
        const val CALL_ALERT_CHANNEL_ID = "ai_active_call_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "ACTION_START_MONITOR"
        const val ACTION_STOP = "ACTION_STOP_MONITOR"
        const val ACTION_UPDATE_STATUS = "ACTION_UPDATE_STATUS"

        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_STATUS = "extra_status"
        const val EXTRA_IN_CALL = "extra_in_call"
        const val EXTRA_IS_RINGING = "extra_is_ringing"

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        @Volatile
        private var startedForCallOnly: Boolean = false

        fun startService(context: Context): Boolean {
            startedForCallOnly = false
            return dispatchIntent(
                context,
                Intent(context, CallMonitorService::class.java).apply {
                    action = ACTION_START
                }
            )
        }

        fun updateCallStatus(
            context: Context,
            title: String,
            statusText: String,
            isInCall: Boolean,
            isRinging: Boolean
        ) {
            if (!isServiceRunning && isInCall) {
                startedForCallOnly = true
            }
            dispatchIntent(
                context,
                Intent(context, CallMonitorService::class.java).apply {
                    action = ACTION_UPDATE_STATUS
                    putExtra(EXTRA_TITLE, title)
                    putExtra(EXTRA_STATUS, statusText)
                    putExtra(EXTRA_IN_CALL, isInCall)
                    putExtra(EXTRA_IS_RINGING, isRinging)
                }
            )
        }

        fun resetToStandbyOrStop(context: Context) {
            if (!isServiceRunning) return
            if (startedForCallOnly) {
                stopService(context)
            } else {
                updateCallStatus(
                    context = context,
                    title = "AI Call Assistant Active",
                    statusText = "Listening for incoming calls to assist you",
                    isInCall = false,
                    isRinging = false
                )
            }
        }

        fun stopService(context: Context) {
            startedForCallOnly = false
            try {
                val intent = Intent(context, CallMonitorService::class.java).apply {
                    action = ACTION_STOP
                }
                context.stopService(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to stop CallMonitorService", e)
            }
        }

        private fun dispatchIntent(context: Context, intent: Intent): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start/update CallMonitorService", e)
                false
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        createNotificationChannels()
    }

    override fun onDestroy() {
        isServiceRunning = false
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "AI Call Assistant Active"
        val statusText = intent?.getStringExtra(EXTRA_STATUS) ?: "Listening for incoming calls to assist you"
        val isInCall = intent?.getBooleanExtra(EXTRA_IN_CALL, false) ?: false
        val isRinging = intent?.getBooleanExtra(EXTRA_IS_RINGING, false) ?: false

        val notification = createNotification(title, statusText, isInCall, isRinging)

        if (!startForegroundSafe(notification, isInCall)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundSafe(notification: Notification, isInCall: Boolean): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val primaryType = if (isInCall) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            return try {
                startForeground(NOTIFICATION_ID, notification, primaryType)
                true
            } catch (e: SecurityException) {
                Log.w(TAG, "Primary FGS type $primaryType rejected, falling back to SPECIAL_USE", e)
                try {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                    true
                } catch (fallbackEx: Exception) {
                    Log.e(TAG, "Foreground service start not permitted", fallbackEx)
                    false
                }
            } catch (e: Exception) {
                Log.e(TAG, "Foreground service start failed", e)
                false
            }
        }

        return try {
            startForeground(NOTIFICATION_ID, notification)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Foreground service start failed", e)
            false
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)

            val monitorChannel = NotificationChannel(
                CHANNEL_ID,
                "AI Call Assistant Active",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitors incoming calls and provides AI call answering"
                setShowBadge(false)
            }
            manager.createNotificationChannel(monitorChannel)

            val callChannel = NotificationChannel(
                CALL_ALERT_CHANNEL_ID,
                "Active AI Call Status",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Live status and full-screen incoming AI call alerts"
                setShowBadge(false)
            }
            manager.createNotificationChannel(callChannel)
        }
    }

    private fun createNotification(
        title: String,
        statusText: String,
        isInCall: Boolean,
        isRinging: Boolean
    ): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val channelId = if (isInCall) CALL_ALERT_CHANNEL_ID else CHANNEL_ID
        val builder = NotificationCompat.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setCategory(if (isInCall) NotificationCompat.CATEGORY_CALL else NotificationCompat.CATEGORY_SERVICE)
            .setPriority(if (isInCall) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)

        if (isRinging) {
            builder.setFullScreenIntent(pendingIntent, true)
        }

        return builder.build()
    }
}
