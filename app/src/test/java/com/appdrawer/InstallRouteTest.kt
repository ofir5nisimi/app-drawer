package com.appdrawer

import com.appdrawer.install.InstallRoute
import com.appdrawer.install.InstallRoute.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression: on a phone with a work profile, the IT policy blocks "Install unknown apps" for App Drawer.
 * App Drawer then kept sending the user to that blocked settings screen and never offered
 * Wireless debugging, which Android does not block (it is the same as `adb install`).
 */
class InstallRouteTest {

    @Test fun policyBlockedPhoneIsSentToWirelessAdbSetupNotToTheBlockedSetting() {
        assertEquals(Plan.SETUP_ADB, InstallRoute.plan(useAdb = false, systemAllowed = false, policyBlocked = true))
    }

    @Test fun wirelessAdbIsUsedWhenOnEvenIfTheNormalInstallerIsBlocked() {
        assertEquals(Plan.ADB, InstallRoute.plan(useAdb = true, systemAllowed = false, policyBlocked = true))
    }

    @Test fun normalPhonesKeepTheOldBehaviour() {
        assertEquals(Plan.SYSTEM, InstallRoute.plan(useAdb = false, systemAllowed = true, policyBlocked = false))
        assertEquals(Plan.ASK_ALLOW, InstallRoute.plan(useAdb = false, systemAllowed = false, policyBlocked = false))
    }

    @Test fun whenWirelessAdbFailsOnABlockedPhoneTheAdbReasonIsShownNotTheBlockedSetting() {
        assertEquals(Plan.SHOW_ADB_ERROR, InstallRoute.afterAdbFailure(systemAllowed = false))
        assertEquals(Plan.SYSTEM, InstallRoute.afterAdbFailure(systemAllowed = true))
    }

    @Test fun adbInstallStaysInTheUsersOwnProfile() {
        // Without --user, `cmd package install` from the shell installs for every user on the phone,
        // the work profile included, where the IT policy can refuse it.
        val cmd = InstallRoute.adbInstallCommand(size = 1234, installer = "com.appdrawer", userId = 0)
        assertEquals("exec:cmd package install -r --user 0 -S 1234 -i com.appdrawer", cmd)
        assertTrue(InstallRoute.adbInstallCommand(5, "x", 10).contains("--user 10 "))
    }

    @Test fun userIdComesFromTheUid() {
        assertEquals(0, InstallRoute.userIdOf(10234))
        assertEquals(10, InstallRoute.userIdOf(1_010_234))
    }

    /** Regression: without Wi-Fi, one app that failed in "Update all" stopped all the others, though the helper was there. */
    @Test fun updateAllGoesOnAfterOneAppFails() {
        assertEquals(true, InstallRoute.goOnAfterFailure(useAdb = true, adbConnected = false, helperReady = true))
        assertEquals(true, InstallRoute.goOnAfterFailure(useAdb = true, adbConnected = true, helperReady = false))
        assertEquals(true, InstallRoute.goOnAfterFailure(useAdb = false, adbConnected = false, helperReady = false))
        // Nothing left to install with: the same error for every app helps nobody.
        assertEquals(false, InstallRoute.goOnAfterFailure(useAdb = true, adbConnected = false, helperReady = false))
    }
}
