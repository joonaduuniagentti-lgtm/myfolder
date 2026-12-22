package io.github.joonaduuniagentti.myfolder

import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import androidx.test.runner.AndroidJUnitRunner
import java.io.File

/**
 * Prepares the device before any test runs: gives the app the permissions a user would give
 * by hand, and tells the shared core tests to use the phone's shared storage.
 */
class MyFolderTestRunner : AndroidJUnitRunner() {
    override fun onStart() {
        prepareDevice()
        super.onStart() // runs the tests
    }

    private fun prepareDevice() {
        val pkg = targetContext.packageName
        shell("appops set $pkg MANAGE_EXTERNAL_STORAGE allow")
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant $pkg android.permission.POST_NOTIFICATIONS")
        shell("pm grant $pkg android.permission.ACCESS_LOCAL_NETWORK") // only exists on the newest Android; harmless elsewhere
        shell("dumpsys deviceidle whitelist +$pkg")
        // The steps that press buttons need the screen on for the whole run. An emulator that
        // has sat untouched for a while turns its screen off, and a window opened after that
        // is stopped at once and never reads its state.
        shell("svc power stayon true")
        shell("settings put system screen_off_timeout 1800000")
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")

        val shared = File(Environment.getExternalStorageDirectory(), "MyFolderTest")
        shared.deleteRecursively()
        System.setProperty("myfolder.test.shared", shared.path)
        System.setProperty("myfolder.test.slowness", "5")
    }

    private fun shell(command: String) {
        try {
            val output = uiAutomation.executeShellCommand(command)
            ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
        } catch (_: Exception) {
        }
    }
}
