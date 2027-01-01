package com.autopilot.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.launch

private enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    RUN("run", "Run", Icons.Rounded.Flight),
    WORKFLOWS("workflows", "Workflows", Icons.Rounded.AccountTree),
    LOGS("logs", "Logs", Icons.Rounded.History),
    SETTINGS("settings", "Settings", Icons.Rounded.Settings),
}

@Composable
fun AutoPilotRoot() {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val say: (String) -> Unit = { text -> scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(text) } }
    val start = rememberStarter(say)

    fun openTab(route: String) = nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            AnimatedVisibility(
                Tab.entries.any { it.route == route }, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically(),
            ) {
                NavigationBar(containerColor = Cockpit.Panel) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = route == t.route,
                            onClick = { openTab(t.route) },
                            icon = { Icon(t.icon, contentDescription = null) },
                            label = { Text(t.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Cockpit.Amber, selectedTextColor = Cockpit.Amber, indicatorColor = Cockpit.PanelHigh,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            nav, startDestination = Tab.RUN.route,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            enterTransition = { fadeIn() }, exitTransition = { fadeOut() },
        ) {
            composable(Tab.RUN.route) {
                DashboardScreen(onStart = start, onOpenWorkflows = { openTab(Tab.WORKFLOWS.route) }, onOpenLogs = { openTab(Tab.LOGS.route) })
            }
            composable(Tab.WORKFLOWS.route) { WorkflowsScreen(onEdit = { nav.navigate("edit/$it") }, onStart = start, say = say) }
            composable(
                "edit/{id}",
                enterTransition = { slideInHorizontally { it / 4 } + fadeIn() },
                popExitTransition = { slideOutHorizontally { it / 4 } + fadeOut() },
            ) { e ->
                EditorScreen(e.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() }, onStart = start, say = say)
            }
            composable(Tab.LOGS.route) { LogsScreen(onOpen = { nav.navigate("log/$it") }) }
            composable("log/{id}") { e -> LogDetailScreen(e.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() }) }
            composable(Tab.SETTINGS.route) { SettingsScreen() }
        }
    }
}
