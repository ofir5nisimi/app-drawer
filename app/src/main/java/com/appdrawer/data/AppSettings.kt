package com.appdrawer.data

import android.content.Context

/** Small SharedPreferences wrapper (app-private storage; backups are disabled in the manifest). */
class AppSettings(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var config: RepoConfig
        get() {
            val d = RepoConfig()
            return RepoConfig(
                owner = sp.getString("owner", d.owner).orEmpty(),
                repo = sp.getString("repo", d.repo).orEmpty(),
                branch = sp.getString("branch", d.branch).orEmpty().ifBlank { d.branch },
                token = sp.getString("token", "").orEmpty(),
                scanToken = sp.getString("scanToken", "").orEmpty(),
                scanRepos = sp.getBoolean("scanRepos", d.scanRepos),
            )
        }
        set(v) {
            sp.edit()
                .putString("owner", v.owner.trim())
                .putString("repo", v.repo.trim())
                .putString("branch", v.branch.trim())
                .putString("token", v.token.trim())
                .putString("scanToken", v.scanToken.trim())
                .putBoolean("scanRepos", v.scanRepos)
                .apply()
        }

    var autoCheck: Boolean
        get() = sp.getBoolean("autoCheck", true)
        set(v) = sp.edit().putBoolean("autoCheck", v).apply()

    /** Install through Wireless ADB (silent) instead of the system installer dialog. */
    var useAdb: Boolean
        get() = sp.getBoolean("useAdb", false)
        set(v) = sp.edit().putBoolean("useAdb", v).apply()

    var adbPaired: Boolean
        get() = sp.getBoolean("adbPaired", false)
        set(v) = sp.edit().putBoolean("adbPaired", v).apply()

    /** Keep the install helper running, so installs work without Wi-Fi too. */
    var offlineInstalls: Boolean
        get() = sp.getBoolean("offlineInstalls", true)
        set(v) = sp.edit().putBoolean("offlineInstalls", v).apply()

    /** The secret App Drawer and its install helper recognise each other by. */
    var helperKey: String
        get() = sp.getString("helperKey", "").orEmpty()
        set(v) = sp.edit().putString("helperKey", v).apply()

    /** Package names the user chose to hide from the app list. */
    var hiddenApps: Set<String>
        get() = sp.getStringSet("hiddenApps", emptySet()).orEmpty().toSet()
        set(v) = sp.edit().putStringSet("hiddenApps", v.toSet()).apply()

    /** Signature of the last update set we notified about, to avoid repeating notifications. */
    var lastNotified: String
        get() = sp.getString("lastNotified", "").orEmpty()
        set(v) = sp.edit().putString("lastNotified", v).apply()
}
