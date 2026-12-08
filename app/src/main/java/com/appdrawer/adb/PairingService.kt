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
import kotlinx.coroutines.launch

/**
 * Android only keeps the "Pair with code" port alive while its dialog is on screen, so the usual trick is
 * to let the user type the 6-digit code into a notification instead (no need to leave Developer options).
 * This service finds the pairing port via mDNS and waits for the code from that notification.
 */
class PairingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mdns: AdbMdns? = null
    @Volatile private var host: String? = null
    @Volatile private var port: Int = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val code = intent?.let { RemoteInput.getResultsFromIntent(it)?.getCharSequence(KEY_CODE)?.toString() }
        if (code == null) {
            startForegroundCompat(buildNotification("Looking for the pairing service…", askCode = true))
            startDiscovery()
        } else {
            handleCode(code.trim())
        }
        return START_NOT_STICKY
    }

    private fun startDiscovery() {
        if (mdns != null) return
        mdns = AdbMdns(this, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { address, p ->
            host = address?.hostAddress
            port = if (address != null) p else -1
            if (address != null) update("Pairing service found. Enter the 6-digit code.", askCode = true)
        }.also { it.start() }
    }

    private fun handleCode(code: String) {
        val h = host
        val p = port
        if (h == null || p < 0) {
            update("Pairing service not found. Keep the \"Pair with pairing code\" dialog open and try again.", askCode = true)
            return
        }
        update("Pairing…", askCode = false)
        scope.launch {
            val result = runCatching { AdbInstaller.pair(applicationContext, h, p, code) }
            val ok = result.isSuccess
            AdbEvents.paired(ok, result.exceptionOrNull()?.message)
            stopForeground(STOP_FOREGROUND_REMOVE)
            nm().notify(
                RESULT_ID,
                baseBuilder(if (ok) "Paired with Wireless debugging ✓" else "Pairing failed")
                    .setContentText(if (ok) "App Drawer can now install apps silently." else (result.exceptionOrNull()?.message ?: "Wrong code or the dialog was closed."))
                    .setAutoCancel(true).build(),
            )
            stopSelf()
        }
    }

    private fun update(text: String, askCode: Boolean) {
        nm().notify(ID, buildNotification(text, askCode))
    }

    private fun baseBuilder(title: String): NotificationCompat.Builder {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_update)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
    }

    private fun buildNotification(text: String, askCode: Boolean): Notification {
        val builder = baseBuilder("Wireless ADB pairing").setContentText(text).setOngoing(true)
        if (askCode) {
            val input = androidx.core.app.RemoteInput.Builder(KEY_CODE).setLabel("6-digit pairing code").build()
            val reply = PendingIntent.getService(
                this, 1, Intent(this, PairingService::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            builder.addAction(NotificationCompat.Action.Builder(0, "Enter code", reply).addRemoteInput(input).build())
        }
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
        nm().createNotificationChannel(NotificationChannel(CHANNEL_ID, "Wireless ADB pairing", NotificationManager.IMPORTANCE_HIGH))
    }

    override fun onDestroy() {
        mdns?.stop()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "adb_pairing"
        private const val KEY_CODE = "pairing_code"
        private const val ID = 2
        private const val RESULT_ID = 3

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, PairingService::class.java))
        }
    }
}
