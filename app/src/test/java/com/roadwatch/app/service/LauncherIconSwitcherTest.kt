package com.roadwatch.app.service

import android.content.pm.PackageManager
import android.content.res.Configuration
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.ThemeMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherIconSwitcherTest {

    @Test
    fun mainComponentHealTriggersOnlyWhenDisabled() {
        assertFalse(LauncherIconSwitcher.needsMainComponentHeal(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT))
        assertFalse(LauncherIconSwitcher.needsMainComponentHeal(PackageManager.COMPONENT_ENABLED_STATE_ENABLED))
        assertTrue(LauncherIconSwitcher.needsMainComponentHeal(PackageManager.COMPONENT_ENABLED_STATE_DISABLED))
        assertTrue(LauncherIconSwitcher.needsMainComponentHeal(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER))
    }

    @Test
    fun resolveIsDarkFollowsUiModeInSystemModeAndRespectsExplicitOverrides() {
        val systemSettings = AppSettings(themeMode = ThemeMode.SYSTEM)
        assertTrue(LauncherIconSwitcher.resolveIsDark(Configuration.UI_MODE_NIGHT_YES, systemSettings))
        assertFalse(LauncherIconSwitcher.resolveIsDark(Configuration.UI_MODE_NIGHT_NO, systemSettings))

        val darkSettings = AppSettings(themeMode = ThemeMode.DARK)
        assertTrue(LauncherIconSwitcher.resolveIsDark(Configuration.UI_MODE_NIGHT_NO, darkSettings))

        val lightSettings = AppSettings(themeMode = ThemeMode.LIGHT)
        assertFalse(LauncherIconSwitcher.resolveIsDark(Configuration.UI_MODE_NIGHT_YES, lightSettings))
    }
}
