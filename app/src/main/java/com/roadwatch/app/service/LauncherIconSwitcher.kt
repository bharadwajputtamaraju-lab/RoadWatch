package com.roadwatch.app.service

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.work.WorkManager
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.ThemeMode

/**
 * Theme resolution & legacy launcher state healer.
 *
 * RoadWatch uses a single always-enabled MainActivity launcher with native Day/Night
 * adaptive icon resources (`values/colors.xml` + `values-night/colors.xml` + `<monochrome>`).
 * We NEVER disable any launcher component at runtime, preventing Android 13–16
 * ActivityTaskManager task kills and Recent Apps wipes during theme transitions.
 */
object LauncherIconSwitcher {

    private const val MAIN_ACTIVITY_CLASS = "com.roadwatch.app.MainActivity"
    private const val LEGACY_SOLAR_WORK_NAME = "roadwatch_solar_icon_sync"

    fun resolveIsDark(context: Context, settings: AppSettings): Boolean =
        resolveIsDark(context.resources.configuration.uiMode, settings)

    fun resolveIsDark(uiMode: Int, settings: AppSettings): Boolean {
        return when (settings.themeMode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> {
                val nightFlags = uiMode and Configuration.UI_MODE_NIGHT_MASK
                nightFlags == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    /**
     * Pure state check: only heal MainActivity if a previous install/system state disabled it.
     */
    internal fun needsMainComponentHeal(componentState: Int): Boolean {
        return componentState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            componentState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
    }

    /**
     * Cancels any legacy periodic solar theme worker from earlier installs to save battery.
     */
    fun cancelLegacySolarWorker(context: Context) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(LEGACY_SOLAR_WORK_NAME)
        }
    }

    /**
     * One-time safe guard: ensures `.MainActivity` is never stuck disabled after an upgrade.
     * Never calls COMPONENT_ENABLED_STATE_DISABLED on any component.
     */
    fun ensureMainLauncherEnabled(context: Context) {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val mainComponent = ComponentName(appCtx.packageName, MAIN_ACTIVITY_CLASS)
        runCatching {
            val state = pm.getComponentEnabledSetting(mainComponent)
            if (needsMainComponentHeal(state)) {
                pm.setComponentEnabledSetting(
                    mainComponent,
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    PackageManager.DONT_KILL_APP
                )
            }
        }
    }
}
