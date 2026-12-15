package com.roadwatch.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.roadwatch.app.AppContainer
import com.roadwatch.app.ui.dashcam.DashcamScreen
import com.roadwatch.app.ui.dashcam.DashcamViewModel
import com.roadwatch.app.ui.history.HistoryScreen
import com.roadwatch.app.ui.history.HistoryViewModel
import com.roadwatch.app.ui.review.ReviewDispatchScreen
import com.roadwatch.app.ui.review.ReviewDispatchViewModel
import com.roadwatch.app.ui.settings.SettingsScreen
import com.roadwatch.app.ui.settings.SettingsViewModel
import kotlinx.coroutines.flow.SharedFlow

object Routes {
    const val DASHCAM = "dashcam"
    const val HISTORY = "history?tab={tab}"
    const val SETTINGS = "settings"
    const val REVIEW = "review/{incidentId}"

    fun reviewRoute(incidentId: Long): String = "review/$incidentId"
    fun historyRoute(initialTab: Int = 0): String = "history?tab=$initialTab"
}

@Composable
fun RoadWatchNavGraph(
    container: AppContainer,
    volumeDownEvents: SharedFlow<Unit>,
    deepLinkIncidentIds: SharedFlow<Long>,
    onDashcamVisibilityChanged: (Boolean) -> Unit
) {
    val navController = rememberNavController()

    LaunchedEffect(Unit) {
        deepLinkIncidentIds.collect { incidentId ->
            if (incidentId > 0L) {
                onDashcamVisibilityChanged(false)
                navController.navigate(Routes.reviewRoute(incidentId)) {
                    launchSingleTop = true
                }
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = Routes.DASHCAM
    ) {
        composable(Routes.DASHCAM) {
            LaunchedEffect(Unit) { onDashcamVisibilityChanged(true) }
            val vm: DashcamViewModel = viewModel(
                factory = DashcamViewModel.factory(
                    rollingBufferManager = container.rollingBufferManager,
                    incidentProcessor = container.incidentProcessor,
                    telemetryTracker = container.telemetryTracker,
                    settingsRepository = container.settingsRepository
                )
            )
            DashcamScreen(
                viewModel = vm,
                volumeDownEvents = volumeDownEvents,
                onNavigateToReview = { incidentId ->
                    onDashcamVisibilityChanged(false)
                    navController.navigate(Routes.reviewRoute(incidentId))
                },
                onNavigateToHistory = { initialTab ->
                    onDashcamVisibilityChanged(false)
                    navController.navigate(Routes.historyRoute(initialTab))
                },
                onNavigateToSettings = {
                    onDashcamVisibilityChanged(false)
                    navController.navigate(Routes.SETTINGS)
                }
            )
        }

        composable(
            route = Routes.REVIEW,
            arguments = listOf(navArgument("incidentId") { type = NavType.LongType })
        ) { backStackEntry ->
            LaunchedEffect(Unit) { onDashcamVisibilityChanged(false) }
            val incidentId = backStackEntry.arguments?.getLong("incidentId") ?: -1L
            val vm: ReviewDispatchViewModel = viewModel(
                key = "review_$incidentId",
                factory = ReviewDispatchViewModel.factory(
                    incidentId = incidentId,
                    incidentRepository = container.incidentRepository,
                    settingsRepository = container.settingsRepository,
                    incidentProcessor = container.incidentProcessor,
                    telemetryTracker = container.telemetryTracker
                )
            )
            ReviewDispatchScreen(
                viewModel = vm,
                onBack = { navController.popBackStack() },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) }
            )
        }

        composable(
            route = Routes.HISTORY,
            arguments = listOf(
                navArgument("tab") {
                    type = NavType.IntType
                    defaultValue = 0
                }
            )
        ) { backStackEntry ->
            LaunchedEffect(Unit) { onDashcamVisibilityChanged(false) }
            val initialTab = backStackEntry.arguments?.getInt("tab") ?: 0
            val vm: HistoryViewModel = viewModel(
                factory = HistoryViewModel.factory(
                    incidentRepository = container.incidentRepository,
                    rollingBufferManager = container.rollingBufferManager,
                    settingsRepository = container.settingsRepository,
                    incidentProcessor = container.incidentProcessor,
                    photosVaultExporter = container.photosVaultExporter
                )
            )
            HistoryScreen(
                viewModel = vm,
                initialTab = initialTab,
                onBack = { navController.popBackStack() },
                onOpenIncident = { id -> navController.navigate(Routes.reviewRoute(id)) },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) }
            )
        }

        composable(Routes.SETTINGS) {
            LaunchedEffect(Unit) { onDashcamVisibilityChanged(false) }
            val vm: SettingsViewModel = viewModel(
                factory = SettingsViewModel.factory(
                    settingsRepository = container.settingsRepository,
                    incidentRepository = container.incidentRepository,
                    rollingBufferManager = container.rollingBufferManager,
                    telemetryTracker = container.telemetryTracker
                )
            )
            SettingsScreen(
                viewModel = vm,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
