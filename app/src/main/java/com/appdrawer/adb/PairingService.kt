package com.appdrawer.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.appdrawer.MainActivity
import com.appdrawer.R
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Android closes the "Pair with code" dialog (and its port) the moment you leave it, so the code has to be
 * typed somewhere that doesn't navigate away: a notification. This foreground service finds the pairing port
 * via mDNS, shows a notification with an inline text box, and pairs when the code arrives.
 */
class PairingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mdns: AdbMdns? = null
    @Volatile private var host: String? = null
    @Volatile private var port: Int = -1
    @Volatile private var pairing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            createChannel()
            if (intent?.action == ACTION_STOP) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            val code = intent?.let { RemoteInput.getResultsFromIntent(it)?.getCharSequence(KEY_CODE)?.toString() }
            if (code == null) {
                startForegroundCompat(notification(STEPS, askCode = true))
                startDiscovery()
                scope.launch {
                    delay(TIMEOUT_MS)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            } else {
                // Typing in the notification delivers the code here, to the already-running service.
                if (!pairing) handleCode(code.filter(Char::isDigit))
            }
        } catch (e: Exception) {
            AdbEvents.paired(false, e.message ?: e.toString())
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startDiscovery() {
        if (mdns != null) return
        mdns = AdbMdns(this, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { address, p ->
            host = address?.hostAddress
            port = if (address != null) p else -1
            if (!pairing) {
                update(
                    if (address != null) "Pairing service found ✓ Pull down and type the 6-digit code here."
                    else STEPS,
                    askCode = true,
                )
            }
        }.also { it.start() }
    }

    private fun handleCode(code: String) {
        val h = host
        val p = port
        if (code.length != 6) {
            update("The code has 6 digits. Try again.", askCode = true)
            return
        }
        if (h == null || p < 0) {
            update("Pairing service not found. Tap “Pair device with pairing code” and keep that dialog open, then type the code again.", askCode = true)
            return
        }
        pairing = true
        update("Pairing…", askCode = false)
        scope.launch {
            val result = runCatching { AdbInstaller.pair(applicationContext, h, p, code) }
            val ok = result.isSuccess
            AdbEvents.paired(ok, result.exceptionOrNull()?.message)
            pairing = false
            if (ok) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                nm().notify(
                    RESULT_ID,
                    base("Paired with Wireless debugging ✓")
                        .setContentText("App Drawer can now install apps silently.")
                        .setAutoCancel(true).build(),
                )
                stopSelf()
            } else {
                update("Pairing failed (${result.exceptionOrNull()?.message ?: "wrong code?"}). Type the code again.", askCode = true)
            }
        }
    }

    private fun update(text: String, askCode: Boolean) {
        nm().notify(ID, notification(text, askCode))
    }

    private fun base(title: String): NotificationCompat.Builder {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_update)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
    }

    private fun notification(text: String, askCode: Boolean): Notification {
        val builder = base("Wireless ADB pairing")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
        if (askCode) {
            val input = androidx.core.app.RemoteInput.Builder(KEY_CODE).setLabel("6-digit pairing code").build()
            val reply = PendingIntent.getService(
                this, 1, Intent(this, PairingService::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            builder.addAction(NotificationCompat.Action.Builder(0, "Enter code", reply).addRemoteInput(input).build())
        }
        val settings = PendingIntent.getActivity(this, 2, AdbSettings.intent(), PendingIntent.FLAG_IMMUTABLE)
        builder.addAction(0, "Open settings", settings)
        val stop = PendingIntent.getService(
            this, 3, Intent(this, PairingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        builder.addAction(0, "Cancel", stop)
        return builder.build()
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID, n)
        }
    }

    private fun nm() = getSystemService(NotificationManager::class.java)

    private fun createChannel() {
        nm().createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Wireless ADB pairing", NotificationManager.IMPORTANCE_HIGH),
        )
    }

    override fun onDestroy() {
        mdns?.stop()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "adb_pairing"
        private const val KEY_CODE = "pairing_code"
        private const val ACTION_STOP = "com.appdrawer.PAIRING_STOP"
        private const val ID = 2
        private const val RESULT_ID = 3
        private const val TIMEOUT_MS = 5 * 60 * 1000L
        private const val STEPS =
            "1) In Wireless debugging tap “Pair device with pairing code”.\n2) Pull this notification down, tap “Enter code” and type the 6 digits."

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, PairingService::class.java))
        }
    }
}
