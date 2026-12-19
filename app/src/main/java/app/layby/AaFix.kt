package app.layby

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/**
 * Fix for "Layby is not in the car's app list".
 * On a real car Android Auto looks at WHO STARTED the installation (not only at the installer name that was recorded).
 * Installing from a PC (adb / Android Studio) leaves "com.android.shell" as the starter, so the car hides the app,
 * while the Desktop Head Unit emulator doesn't check. Here Layby asks Android's own installer to reinstall itself
 * with Google Play as the recorded installer: that is the same trick KingInstaller uses.
 * (Rule taken from third-party analysis, not from Google: Fermata #846, KingInstaller README.)
 */
object AaFix {
    private const val PLAY = "com.android.vending"
    private const val SYSTEM_INSTALLER = "com.google.android.packageinstaller"
    const val REQ = 4711

    /** Who started the installation (Android 11+), or null if unknown. */
    fun initiator(c: Context): String? = if (Build.VERSION.SDK_INT >= 30)
        try { c.packageManager.getInstallSourceInfo(c.packageName).initiatingPackageName } catch (_: Exception) { null }
    else null

    /** True only when the car should list Layby: started by Play, or by Android's installer with Play recorded. */
    fun carWillShow(c: Context): Boolean {
        val inst = Diagnostics.installer(c)
        if (Build.VERSION.SDK_INT < 30) return Diagnostics.installerLooksOk(inst)
        val init = initiator(c)
        return init == PLAY || (init == SYSTEM_INSTALLER && inst == PLAY)
    }

    /** Starts the reinstall. First asks (once) for the "install unknown apps" permission for Layby itself. */
    fun start(a: Activity) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName)))
            return
        }
        val apk = File(File(a.cacheDir, "apk").apply { mkdirs() }, "layby.apk")
        File(a.applicationInfo.sourceDir).copyTo(apk, overwrite = true)
        val uri = FileProvider.getUriForFile(a, a.packageName + ".files", apk)
        @Suppress("DEPRECATION")
        a.startActivityForResult(
            Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                .putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, PLAY)
                .putExtra(Intent.EXTRA_RETURN_RESULT, true), REQ)
    }
}
