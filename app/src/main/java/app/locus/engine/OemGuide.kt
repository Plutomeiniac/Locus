package app.locus.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/** Manufacturer-specific advice for keeping long agent tasks and downloads alive. Uses only public settings screens. */
object OemGuide {
    fun isUnrestricted(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    fun batteryAdvice(manufacturer: String = Build.MANUFACTURER): String = when (manufacturer.lowercase()) {
        "xiaomi", "redmi", "poco" ->
            "HyperOS / MIUI: Settings › Apps › Locus › Battery saver › No restrictions, and enable Autostart. Long downloads and tasks may otherwise be paused."
        "samsung" ->
            "One UI: Settings › Battery › Background usage limits › Never sleeping apps › add Locus."
        "vivo", "iqoo" ->
            "OriginOS / Funtouch: Settings › Battery › Background power consumption management › Locus › Allow."
        "oppo", "realme", "oneplus" ->
            "ColorOS / OxygenOS: Settings › Battery › App battery management › Locus › Allow background activity."
        "huawei", "honor" ->
            "Settings › Battery › App launch › Locus › Manage manually, and allow running in background."
        "google" ->
            "Pixel: Settings › Apps › Locus › App battery usage › Unrestricted."
        else ->
            "Settings › Apps › Locus › Battery › Unrestricted (wording varies by manufacturer)."
    }

    /** Opens the most specific battery settings screen available without special permissions. */
    fun openBatterySettings(context: Context) {
        val candidates = listOf(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (i in candidates) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(i) }.isSuccess) return
        }
    }
}
