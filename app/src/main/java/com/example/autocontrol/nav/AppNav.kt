package com.example.autocontrol.nav

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.autocontrol.ui.components.BottomTabBar
import com.example.autocontrol.ui.components.TabItem
import com.example.autocontrol.ui.home.HomeScreen
import com.example.autocontrol.ui.settings.SettingsScreen
import com.example.autocontrol.ui.task.TaskDetailScreen
import com.example.autocontrol.ui.theme.BgRoot
import androidx.navigation.NavType
import androidx.navigation.navArgument

object Routes {
    const val Home = "home"
    const val Settings = "settings"

    /** 灰度任务详情页，携带任务 id */
    const val TaskDetail = "task/{taskId}"

    fun taskDetail(taskId: Int): String = "task/$taskId"
}

private val Tabs = listOf(
    TabItem(Routes.Home, "首页", "🏠"),
    TabItem(Routes.Settings, "设置", "⚙️"),
)

@Composable
fun AppNav(
    navController: NavHostController = rememberNavController(),
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: Routes.Home

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = BgRoot,
        bottomBar = {
            BottomTabBar(
                currentRoute = currentRoute,
                tabs = Tabs,
                onTabSelected = { tab ->
                    if (tab.route != currentRoute) {
                        navController.navigate(tab.route) {
                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                },
            )
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.Home,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
        ) {
            composable(Routes.Home) {
                HomeScreen(
                    contentPadding = PaddingValues(bottom = padding.calculateBottomPadding()),
                    // 首页不承载权限授权：缺权限时跳到设置页，由设置页给出指引
                    onGoToSettings = {
                        navController.navigate(Routes.Settings) {
                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onOpenTaskDetail = { taskId ->
                        navController.navigate(Routes.taskDetail(taskId))
                    },
                )
            }
            composable(Routes.Settings) {
                SettingsScreen(
                    contentPadding = PaddingValues(bottom = padding.calculateBottomPadding())
                )
            }
            // 详情页是全屏覆盖式的二级页面，不显示底部 Tab
            composable(
                route = Routes.TaskDetail,
                arguments = listOf(navArgument("taskId") { type = NavType.IntType }),
            ) { entry ->
                TaskDetailScreen(
                    taskId = entry.arguments?.getInt("taskId") ?: 0,
                    contentPadding = PaddingValues(bottom = padding.calculateBottomPadding()),
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}
