package com.appdrawer.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.appdrawer.MainActivity
import com.appdrawer.R
import com.appdrawer.data.AppSettings
import com.appdrawer.data.GitHubApi
import com.appdrawer.data.combineSources
import com.appdrawer.data.computeUpdates
import com.appdrawer.install.ApkInstaller
import java.util.concurrent.TimeUnit

/** Periodically compares the catalog with what's installed and posts one "updates available" notification. */
class UpdateCheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val settings = AppSettings(applicationContext)
        val config = settings.config
        if (!config.isConfigured && !config.scanRepos) return Result.success()
        val ctx = applicationContext
        val r = AppLoader.load(ctx, config, GitHubApi({ config }))
        if (r.offline) return Result.retry()
        // Use the freshest copy of each source; fall back to the last good one for a source that failed.
        val catalog = combineSources(
            r.catalog ?: AppLoader.cachedCatalog(ctx),
            r.discovered ?: AppLoader.cachedDiscovered(ctx),
            settings.hiddenApps,
        )
        val installed = ApkInstaller.installedVersions(applicationContext, catalog.apps.map { it.packageName })
        val updates = computeUpdates(catalog, installed)
        if (updates.isEmpty()) {
            settings.lastNotified = ""
            return Result.success()
        }
        val signature = updates.joinToString(",") { (a, v) -> "${a.packageName}:${v.versionCode}" }
        if (signature == settings.lastNotified) return Result.success()
        if (notify(applicationContext, updates.map { it.first.name })) settings.lastNotified = signature
        return Result.success()
    }

    private fun notify(ctx: Context, names: List<String>): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "updates")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = if (names.size == 1) "Update available for ${names[0]}" else "${names.size} app updates available"
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_update)
            .setContentTitle(title)
            .setContentText(names.joinToString(", "))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(1, n)
        return true
    }

    companion object {
        const val CHANNEL_ID = "updates"
        private const val WORK_NAME = "update-check"

        fun createChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_DEFAULT),
                )
            }
        }

        fun schedule(ctx: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(ctx)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
