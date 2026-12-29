package com.appdrawer.install

import android.content.Context
import android.os.Build
import android.os.UserManager

/**
 * Decides how an APK gets installed.
 *
 * A work profile's IT policy can block "Install unknown apps" for App Drawer, so the normal installer
 * never works. Wireless debugging still does: Android treats it as `adb install` (the shell user),
 * which that policy does not block. On such a phone App Drawer must lead to Wireless ADB, never to the
 * blocked settings screen.
 */
object InstallRoute {
    enum class Plan {
        /** Silent install through Wireless debugging. */
        ADB,
        /** Android's own installer, with its confirm dialog. */
        SYSTEM,
        /** Send the user to "Install unknown apps" to allow App Drawer once. */
        ASK_ALLOW,
        /** The normal installer is blocked by a policy: set up Wireless ADB instead. */
        SETUP_ADB,
        /** Wireless ADB was chosen but failed, and the normal installer is not an option: show why. */
        SHOW_ADB_ERROR,
    }

    fun plan(useAdb: Boolean, systemAllowed: Boolean, policyBlocked: Boolean): Plan = when {
        useAdb -> Plan.ADB
        systemAllowed -> Plan.SYSTEM
        policyBlocked -> Plan.SETUP_ADB
        else -> Plan.ASK_ALLOW
    }

    /** "Update all": is it worth trying the next app after one failed? */
    fun goOnAfterFailure(useAdb: Boolean, adbConnected: Boolean, helperReady: Boolean) = !useAdb || adbConnected || helperReady

    fun afterAdbFailure(systemAllowed: Boolean): Plan = if (systemAllowed) Plan.SYSTEM else Plan.SHOW_ADB_ERROR

    /**
     * `adb install` streamed from stdin. `--user` keeps it in App Drawer's own profile: without it the shell
     * installs for every user on the phone, the work profile included.
     */
    fun installArgs(size: Long, installer: String, userId: Int) =
        listOf("cmd", "package", "install", "-r", "--user", "$userId", "-S", "$size", "-i", installer)

    fun adbInstallCommand(size: Long, installer: String, userId: Int) =
        "exec:" + installArgs(size, installer, userId).joinToString(" ")

    /** Android user id of a uid (each user owns a block of 100000 uids). */
    fun userIdOf(uid: Int) = uid / 100_000

    fun myUserId() = userIdOf(android.os.Process.myUid())

    /** True when a device or profile policy (not just a missing OK) stops App Drawer from installing normally. */
    fun systemInstallBlockedByPolicy(ctx: Context): Boolean {
        val um = ctx.getSystemService(UserManager::class.java) ?: return false
        return runCatching {
            um.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES) ||
                (Build.VERSION.SDK_INT >= 29 && um.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY))
        }.getOrDefault(false)
    }

    /** True when the policy also turns off debugging, so Wireless ADB can't help either. */
    fun debuggingBlockedByPolicy(ctx: Context): Boolean {
        val um = ctx.getSystemService(UserManager::class.java) ?: return false
        return runCatching { um.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES) }.getOrDefault(false)
    }
}
