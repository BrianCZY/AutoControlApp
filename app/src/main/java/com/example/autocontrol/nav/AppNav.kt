package com.example.autocontrol.nav

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.autocontrol.ui.components.BottomTabBar
import com.example.autocontrol.ui.components.TabItem
import com.example.autocontrol.ui.home.HomeScreen
import com.example.autocontrol.ui.settings.SettingsScreen
import com.example.autocontrol.ui.task.TaskDetailScreen
import com.example.autocontrol.ui.task.TaskDetailViewModel
import com.example.autocontrol.ui.theme.BgRoot

object Routes {
    const val Home = "home"
    const val Settings = "settings"

    /** 灰度任务详情页，携带任务 id */
    const val TaskDetail = "task/{taskId}"

    fun taskDetail(taskId: Int): String = "task/$taskId"

    /**
     * 新建任务：复用同一个详情页，taskId 传非正数表示「还没有这条记录」。
     *
     * 这样「新建」与「编辑」共用一套 UI 和校验逻辑，只在保存时分支
     * （新建 → 创建，编辑 → 更新）。若另建一个页面，两边迟早会走偏。
     */
    fun newTask(): String = taskDetail(TaskDetailViewModel.NEW_TASK_ID)
}

/** 二级页面转场时长（毫秒）。260ms 接近系统默认，感知上「快但不突兀」。 */
private const val PAGE_TRANSITION_MS = 260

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

    // 详情页是二级页面，隐藏底部 Tab：避免同时出现「返回」与「切页」两种导航语义
    val showBottomBar = currentRoute != Routes.TaskDetail

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = BgRoot,
        bottomBar = {
            if (showBottomBar) {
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
            }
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
                    // 新建不写库：只打开一张空白草稿页，保存时才真正创建
                    onOpenNewTask = {
                        navController.navigate(Routes.newTask())
                    },
                )
            }
            composable(Routes.Settings) {
                SettingsScreen(
                    contentPadding = PaddingValues(bottom = padding.calculateBottomPadding())
                )
            }
            // 详情页是全屏覆盖式的二级页面，不显示底部 Tab。
            // 转场用「从右侧滑入 / 向右滑出」，与返回手势方向一致，
            // 让「进入新页面」这件事有明确的视觉反馈，而不是内容原地替换。
            composable(
                route = Routes.TaskDetail,
                arguments = listOf(navArgument("taskId") { type = NavType.IntType }),
                enterTransition = {
                    slideInHorizontally(
                        initialOffsetX = { it },
                        animationSpec = tween(PAGE_TRANSITION_MS),
                    ) + fadeIn(tween(PAGE_TRANSITION_MS / 3))
                },
                exitTransition = {
                    // 下层页面轻微左移并变暗，制造景深
                    slideOutHorizontally(
                        targetOffsetX = { -it / 6 },
                        animationSpec = tween(PAGE_TRANSITION_MS),
                    ) + fadeOut(tween(PAGE_TRANSITION_MS))
                },
                popEnterTransition = {
                    slideInHorizontally(
                        initialOffsetX = { -it / 6 },
                        animationSpec = tween(PAGE_TRANSITION_MS),
                    ) + fadeIn(tween(PAGE_TRANSITION_MS))
                },
                popExitTransition = {
                    slideOutHorizontally(
                        targetOffsetX = { it },
                        animationSpec = tween(PAGE_TRANSITION_MS),
                    ) + fadeOut(tween(PAGE_TRANSITION_MS / 3))
                },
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
