package com.appdrawer.adb

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings

/** Opens the system screen where the Wireless debugging pairing code is shown. */
object AdbSettings {
    private const val ARG_KEY = ":settings:fragment_args_key"
    private const val ARG_BUNDLE = ":settings:show_fragment_args"
    private const val WIRELESS_DEBUGGING = "toggle_adb_wireless"

    /** Developer options, scrolled to / highlighting "Wireless debugging" where the OS supports it. */
    fun intent(): Intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .putExtra(ARG_KEY, WIRELESS_DEBUGGING)
        .putExtra(ARG_BUNDLE, Bundle().apply { putString(ARG_KEY, WIRELESS_DEBUGGING) })
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** @return true if some settings screen was opened. */
    fun open(ctx: Context): Boolean {
        val candidates = listOf(
            intent(),
            Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        for (candidate in candidates) {
            try {
                ctx.startActivity(candidate)
                return true
            } catch (_: Exception) {
                // try the next one
            }
        }
        return false
    }
}
