package com.nexo.transvideo

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.nexo.transvideo.feature.dubbing.api.DubbingHomeRoute
import com.nexo.transvideo.feature.dubbing.api.DubbingStudioRoute
import com.nexo.transvideo.feature.dubbing.api.VideoEditorRoute
import com.nexo.transvideo.feature.dubbing.api.WorkflowSetupRoute
import com.nexo.transvideo.feature.dubbing.impl.DubbingHomeScreen
import com.nexo.transvideo.feature.dubbing.impl.DubbingHomeViewModel
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioScreen
import com.nexo.transvideo.feature.dubbing.impl.DubbingStudioViewModel
import com.nexo.transvideo.feature.dubbing.impl.StudioMode
import com.nexo.transvideo.feature.dubbing.impl.workflow.WorkflowSetupScreen
import com.nexo.transvideo.feature.dubbing.impl.workflow.WorkflowSetupViewModel
import com.nexo.transvideo.feature.models.api.ModelsRoute
import com.nexo.transvideo.feature.models.impl.ModelsScreen
import com.nexo.transvideo.feature.models.impl.ModelsViewModel
import com.nexo.transvideo.feature.settings.api.SettingsRoute
import com.nexo.transvideo.feature.settings.impl.SettingsScreen
import com.nexo.transvideo.feature.settings.impl.SettingsViewModel
import com.nexo.transvideo.ui.theme.NexoTransVTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyImmersiveFullscreen()
        val container = (application as NexoTransVApp).container
        setContent {
            val appSettings by container.settingsRepository.settings.collectAsStateWithLifecycle()
            NexoTransVTheme(themeMode = appSettings.themeMode) {
                NexoTransVNavHost(container = container)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
        }
    }

    private fun applyImmersiveFullscreen() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
fun NexoTransVNavHost(container: AppContainer) {
    val navController = rememberNavController()

    NavHost(
        navController = navController,
        startDestination = DubbingHomeRoute,
    ) {
        composable<DubbingHomeRoute> {
            val homeViewModel: DubbingHomeViewModel = viewModel {
                DubbingHomeViewModel(
                    dubbingRepository = container.dubbingRepository,
                    modelCatalogRepository = container.modelCatalogRepository,
                    settingsRepository = container.settingsRepository,
                )
            }
            DubbingHomeScreen(
                viewModel = homeViewModel,
                onOpenStudio = { projectId ->
                    navController.navigate(DubbingStudioRoute(projectId))
                },
                onOpenEditor = { projectId ->
                    navController.navigate(VideoEditorRoute(projectId))
                },
                onManageModels = {
                    navController.navigate(ModelsRoute)
                },
                onOpenSettings = {
                    navController.navigate(SettingsRoute)
                },
                onOpenWorkflowSetup = {
                    navController.navigate(WorkflowSetupRoute())
                },
            )
        }

        composable<DubbingStudioRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<DubbingStudioRoute>()
            val studioViewModel: DubbingStudioViewModel = viewModel(
                key = "studio_${route.projectId}",
            ) {
                DubbingStudioViewModel(
                    projectId = route.projectId,
                    dubbingRepository = container.dubbingRepository,
                    modelCatalogRepository = container.modelCatalogRepository,
                    settingsRepository = container.settingsRepository,
                )
            }
            DubbingStudioScreen(
                viewModel = studioViewModel,
                onBack = { navController.popBackStack() },
                onOpenModelsManager = { navController.navigate(ModelsRoute) },
                onOpenWorkflowSetup = {
                    navController.navigate(WorkflowSetupRoute(projectId = route.projectId))
                },
            )
        }

        composable<VideoEditorRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<VideoEditorRoute>()
            val editorViewModel: DubbingStudioViewModel = viewModel(
                key = "editor_${route.projectId}",
            ) {
                DubbingStudioViewModel(
                    projectId = route.projectId,
                    dubbingRepository = container.dubbingRepository,
                    modelCatalogRepository = container.modelCatalogRepository,
                    settingsRepository = container.settingsRepository,
                    initialMode = StudioMode.EDIT,
                )
            }
            DubbingStudioScreen(
                viewModel = editorViewModel,
                onBack = { navController.popBackStack() },
                onOpenModelsManager = { navController.navigate(ModelsRoute) },
                onOpenWorkflowSetup = {
                    navController.navigate(WorkflowSetupRoute(projectId = route.projectId))
                },
            )
        }

        composable<WorkflowSetupRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<WorkflowSetupRoute>()
            val workflowViewModel: WorkflowSetupViewModel = viewModel(
                key = "workflow_${route.projectId ?: "default"}",
            ) {
                WorkflowSetupViewModel(
                    projectId = route.projectId,
                    settingsRepository = container.settingsRepository,
                    modelCatalogRepository = container.modelCatalogRepository,
                    dubbingRepository = container.dubbingRepository,
                    kiloModelCatalogGateway = container.kiloModelCatalogGateway,
                    geminiModelCatalogGateway = container.geminiModelCatalogGateway,
                )
            }
            WorkflowSetupScreen(
                viewModel = workflowViewModel,
                onBack = { navController.popBackStack() },
                onOpenModelsManager = { navController.navigate(ModelsRoute) },
            )
        }

        composable<ModelsRoute> {
            val modelsViewModel: ModelsViewModel = viewModel {
                ModelsViewModel(repository = container.modelCatalogRepository)
            }
            ModelsScreen(
                viewModel = modelsViewModel,
                onBack = { navController.popBackStack() },
            )
        }

        composable<SettingsRoute> {
            val settingsViewModel: SettingsViewModel = viewModel {
                SettingsViewModel(
                    settingsRepository = container.settingsRepository,
                    aboutInfo = container.aboutInfo,
                    geminiModelCatalogGateway = container.geminiModelCatalogGateway,
                    kiloModelCatalogGateway = container.kiloModelCatalogGateway,
                )
            }
            val modelReadiness by container.modelCatalogRepository.readiness.collectAsStateWithLifecycle()
            SettingsScreen(
                viewModel = settingsViewModel,
                onBack = { navController.popBackStack() },
                modelReadiness = modelReadiness,
                onManageModels = { navController.navigate(ModelsRoute) },
                onOpenWorkflowSetup = { navController.navigate(WorkflowSetupRoute()) },
            )
        }
    }
}
