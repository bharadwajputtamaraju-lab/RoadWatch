package com.roadwatch.app

import android.app.ActivityManager
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.service.DashcamController
import com.roadwatch.app.service.DashcamForegroundService
import com.roadwatch.app.ui.components.RoadWatchAnimatedLaunchOverlay
import com.roadwatch.app.ui.navigation.RoadWatchNavGraph
import com.roadwatch.app.ui.theme.RoadWatchTheme
import com.roadwatch.app.ui.theme.isRoadWatchDark
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class MainActivity : ComponentActivity() {

    private val _volumeDownEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val volumeDownEvents = _volumeDownEvents.asSharedFlow()

    private val _deepLinkIncidentIds = MutableSharedFlow<Long>(replay = 1, extraBufferCapacity = 2)
    private val deepLinkIncidentIds = _deepLinkIncidentIds.asSharedFlow()

    @Volatile
    var isDashcamActive: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handleNotificationDeepLink(intent)

        val container = (application as RoadWatchApp).container

        setContent {
            val loadedSettings by container.settingsRepository.settingsFlow
                .collectAsStateWithLifecycle(initialValue = null)
            val settings = loadedSettings ?: AppSettings()

            val useDark = isRoadWatchDark(settings.themeMode)
            var showLaunchAnimation by rememberSaveable { mutableStateOf(true) }

            // Sync system bars + Recents task header icon smoothly without touching PackageManager
            LaunchedEffect(useDark) {
                updateRecentsTaskAppearance(useDark)
                if (useDark) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
                    )
                } else {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    )
                }
            }

            RoadWatchTheme(themeMode = settings.themeMode) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        RoadWatchNavGraph(
                            container = container,
                            volumeDownEvents = volumeDownEvents,
                            deepLinkIncidentIds = deepLinkIncidentIds,
                            onDashcamVisibilityChanged = { active ->
                                isDashcamActive = active
                            }
                        )

                        if (showLaunchAnimation) {
                            RoadWatchAnimatedLaunchOverlay(
                                isDark = useDark,
                                onFinished = { showLaunchAnimation = false }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && isDashcamActive) {
            if (event?.repeatCount == 0) {
                _volumeDownEvents.tryEmit(Unit)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun updateRecentsTaskAppearance(useDark: Boolean) {
        val label = getString(R.string.app_name)
        val headerColor = if (useDark) Color.BLACK else Color.parseColor("#1D63ED")
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setTaskDescription(
                    ActivityManager.TaskDescription.Builder()
                        .setLabel(label)
                        .setIcon(if (useDark) R.mipmap.ic_launcher_dark else R.mipmap.ic_launcher_light)
                        .setPrimaryColor(headerColor)
                        .build()
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                setTaskDescription(
                    ActivityManager.TaskDescription(
                        label,
                        if (useDark) R.mipmap.ic_launcher_dark else R.mipmap.ic_launcher_light,
                        headerColor
                    )
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        DashcamController.setAppForeground(true)
    }

    override fun onStop() {
        DashcamController.setAppForeground(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationDeepLink(intent)
    }

    private fun handleNotificationDeepLink(intent: Intent?) {
        val incidentId = intent?.getLongExtra(DashcamForegroundService.EXTRA_OPEN_INCIDENT_ID, -1L) ?: -1L
        if (incidentId > 0L) {
            _deepLinkIncidentIds.tryEmit(incidentId)
            intent?.removeExtra(DashcamForegroundService.EXTRA_OPEN_INCIDENT_ID)
        }
    }

    override fun onDestroy() {
        DashcamController.setAppForeground(false)
        // Do NOT kill DashcamForegroundService on Back press: keep it armed so Android Auto
        // background recording works seamlessly (smart auto-sleep stops idle service automatically).
        super.onDestroy()
    }
}
