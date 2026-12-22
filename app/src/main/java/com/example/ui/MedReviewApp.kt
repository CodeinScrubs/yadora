package com.example.ui

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Today
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.data.repository.MedReviewRepository
import com.example.ui.add.AddUnitScreen
import com.example.ui.components.oneTapPerStep
import com.example.ui.library.LibraryScreen
import com.example.ui.navigation.Screen
import com.example.ui.progress.ProgressScreen
import com.example.ui.review.ReviewSessionScreen
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.ThemeSettingsScreen
import com.example.ui.today.TodayScreen

/** A tap on one topic's notification ([com.example.notifications.TopicNotifications]); [seq] tells two taps apart. */
data class OpenTopic(val unitId: Long, val seq: Int)

@Composable
fun MedReviewApp(
    repository: MedReviewRepository,
    onLanguageChange: (String) -> Unit = {},
    onThemeChange: (String, String) -> Unit = { _, _ -> },
    openReviewSignal: Int = 0,
    openTopic: OpenTopic? = null,
) {
    val navController = rememberNavController()

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    // Determine if we should show the bottom bar
    val showBottomBar = currentDestination?.route?.let { route ->
        route.contains("Today") || route.contains("Library") || route.contains("Progress")
    } ?: true

    // Only the screen on top may open or close another. One that is fading out still takes taps, so a double tap on Back or
    // Done left twice, and the second time closed the screen underneath: from Settings or a saved review that was Today,
    // the last one, and the app stood empty. A save that finished just after the learner had left the form did the same
    // (a production review, 2026-12-22). Two quick taps on two topics open the first one only.
    fun NavBackStackEntry.ifOnTop(action: () -> Unit) {
        if (navController.currentBackStackEntry?.id == id) action()
    }

    // A "Review now" notification/alarm opens Today, where the learner picks a topic: there is no session to start
    // (the owner's decision, 2026-10-09). It used to open today's plan as a session.
    androidx.compose.runtime.LaunchedEffect(openReviewSignal) {
        if (openReviewSignal > 0) {
            val top = navController.currentBackStackEntry?.destination
            when {
                top?.hasRoute<Screen.Today>() == true -> Unit
                // From another tab, Today as the tab bar opens it.
                top == null || top.hasRoute<Screen.Library>() || top.hasRoute<Screen.Progress>() -> navController.navigate(Screen.Today) {
                    popUpTo(navController.graph.findStartDestination().id) { inclusive = false }
                    launchSingleTop = true
                }
                // A form, a review or Settings is open: Today goes on top of it, so Back returns to it with what was typed
                // or chosen there. Popping back to Today threw an unsaved Add or Edit form away (a production review,
                // 2026-10-10), which the session this replaced, opened on top, never did.
                else -> navController.navigate(Screen.Today) { launchSingleTop = true }
            }
        }
    }

    // A topic's own notification opens that topic to rate. It is in today's share, so its log says PLAN.
    androidx.compose.runtime.LaunchedEffect(openTopic) {
        if (openTopic != null) {
            val top = navController.currentBackStackEntry
            val reviewOnTop = top?.destination?.hasRoute<Screen.ReviewSession>() == true
            // Already rating this very topic: nothing to open, and the answers chosen so far stay.
            if (reviewOnTop && top.toRoute<Screen.ReviewSession>().unitId == openTopic.unitId) return@LaunchedEffect
            // A review of ANOTHER topic gives way. A single-top launch kept its back-stack entry (only the arguments
            // change), so its ViewModel went on showing the old topic.
            if (reviewOnTop) navController.popBackStack()
            navController.navigate(Screen.ReviewSession(openTopic.unitId, kind = "PLAN"))
        }
    }

    Scaffold(
        // The second half of a double tap does nothing on the screen the first half opened or uncovered.
        modifier = Modifier.oneTapPerStep { navController.currentBackStackEntry?.id },
        bottomBar = {
            if (showBottomBar) {
// Keep the same imports but ensure we have everything
                NavigationBar(
                    containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surface,
                    contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
                    tonalElevation = 0.dp
                ) {
                    val strings = com.example.ui.i18n.LocalStrings.current
                    val items = listOf(
                        Triple(Screen.Today, strings.navToday.uppercase(), Icons.Default.Today),
                        Triple(Screen.Library, strings.navLibrary.uppercase(), Icons.AutoMirrored.Filled.List),
                        Triple(Screen.Progress, strings.navProgress.uppercase(), Icons.Default.Timeline)
                    )
                    items.forEach { (screen, label, icon) ->
                        val selected = currentDestination?.hierarchy?.any { it.route?.contains(screen::class.simpleName ?: "") == true } == true
                        NavigationBarItem(
                            icon = { Icon(icon, contentDescription = label) },
                            label = { Text(label, style = androidx.compose.material3.MaterialTheme.typography.labelSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, maxLines = 1) },
                            selected = selected,
                            colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                                selectedIconColor = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                                selectedTextColor = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                                indicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                unselectedIconColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            onClick = {
                                navController.navigate(screen) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Screen.Today,
            // Consumed as well as applied: every screen has its own Scaffold, and its top bar and content insets counted
            // the status and navigation bars a second time. Every screen opened with a status bar's height of empty
            // space above its title, and the + button and the keyboard sat a navigation bar too high (2026-10-03).
            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding),
            // Calm cross-fade between screens — direction-agnostic, so it reads the same in RTL and
            // never fights the bottom-tab siblings. Momentum, not fireworks.
            enterTransition = { androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(com.example.ui.theme.AppMotion.StandardMs, easing = com.example.ui.theme.AppMotion.Standard)) },
            exitTransition = { androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(com.example.ui.theme.AppMotion.FastMs)) },
            popEnterTransition = { androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(com.example.ui.theme.AppMotion.StandardMs, easing = com.example.ui.theme.AppMotion.Standard)) },
            popExitTransition = { androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(com.example.ui.theme.AppMotion.FastMs)) },
        ) {
            composable<Screen.Today> { entry ->
                TodayScreen(
                    repository = repository,
                    onNavigateToAdd = { entry.ifOnTop { navController.navigate(Screen.AddUnit) { launchSingleTop = true } } },
                    onNavigateToReview = { unitId -> entry.ifOnTop { navController.navigate(Screen.ReviewSession(unitId)) { launchSingleTop = true } } },
                    // One topic from Today's list, with where it was (PLAN / EXTRA / AHEAD), for the logs.
                    onReviewFromToday = { unitId, kind -> entry.ifOnTop { navController.navigate(Screen.ReviewSession(unitId, kind = kind)) { launchSingleTop = true } } },
                    onNavigateToEdit = { unitId -> entry.ifOnTop { navController.navigate(Screen.EditUnit(unitId)) { launchSingleTop = true } } },
                    onNavigateToSettings = { entry.ifOnTop { navController.navigate(Screen.Settings) { launchSingleTop = true } } }
                )
            }
            composable<Screen.Library> { entry ->
                LibraryScreen(
                    repository = repository,
                    onNavigateToEdit = { unitId -> entry.ifOnTop { navController.navigate(Screen.EditUnit(unitId)) { launchSingleTop = true } } },
                    onNavigateToAdd = { entry.ifOnTop { navController.navigate(Screen.AddUnit) { launchSingleTop = true } } },
                    onNavigateToSettings = { entry.ifOnTop { navController.navigate(Screen.Settings) { launchSingleTop = true } } },
                    // On-demand review of one topic, due or not (a self-test before an exam).
                    onNavigateToReview = { unitId -> entry.ifOnTop { navController.navigate(Screen.ReviewSession(unitId)) { launchSingleTop = true } } }
                )
            }
            composable<Screen.Progress> { entry ->
                ProgressScreen(
                    repository = repository,
                    onNavigateToSettings = { entry.ifOnTop { navController.navigate(Screen.Settings) { launchSingleTop = true } } }
                )
            }
            composable<Screen.AddUnit> { entry ->
                AddUnitScreen(
                    repository = repository,
                    unitId = null,
                    onBack = { entry.ifOnTop { navController.popBackStack() } },
                    // "Save and rate now": the study just happened, so its first rating is logged at once
                    // instead of waiting in Today. The Add screen is replaced, so Back returns to where
                    // the learner came from.
                    onRateNow = { newId ->
                        entry.ifOnTop {
                            navController.popBackStack()
                            navController.navigate(Screen.ReviewSession(newId)) { launchSingleTop = true }
                        }
                    },
                    onOpenRelatedTopic = { id, archived ->
                        // Keep the Add draft in the back stack: viewing a match never creates a duplicate,
                        // overwrites the existing topic or silently restores an archived topic.
                        entry.ifOnTop {
                            if (archived) navController.navigate(Screen.EditUnit(id)) { launchSingleTop = true }
                            else navController.navigate(Screen.ReviewSession(id)) { launchSingleTop = true }
                        }
                    },
                )
            }
            composable<Screen.EditUnit> { entry ->
                val editUnit = entry.toRoute<Screen.EditUnit>()
                AddUnitScreen(
                    repository = repository,
                    unitId = editUnit.unitId,
                    onBack = { entry.ifOnTop { navController.popBackStack() } },
                    // "Save and review now": the review replaces this page, so Back returns to where the topic was
                    // opened (the Library, Today), exactly like "Save and rate now" for a new topic.
                    onReviewNow = { id ->
                        entry.ifOnTop {
                            navController.popBackStack()
                            navController.navigate(Screen.ReviewSession(id)) { launchSingleTop = true }
                        }
                    },
                    showReviewNow = !editUnit.fromReview,
                )
            }
            composable<Screen.ReviewSession> { entry ->
                val reviewSession = entry.toRoute<Screen.ReviewSession>()
                ReviewSessionScreen(
                    repository = repository,
                    unitId = reviewSession.unitId,
                    ignoreLimit = reviewSession.ignoreLimit,
                    ahead = reviewSession.ahead,
                    kind = reviewSession.kind,
                    onNavigateToEdit = { id -> entry.ifOnTop { navController.navigate(Screen.EditUnit(id, fromReview = true)) { launchSingleTop = true } } },
                    onFinish = { entry.ifOnTop { navController.popBackStack() } }
                )
            }
            composable<Screen.Settings> { entry ->
                SettingsScreen(
                    onBack = { entry.ifOnTop { navController.popBackStack() } },
                    onLanguageChange = onLanguageChange,
                    onOpenThemeSettings = { entry.ifOnTop { navController.navigate(Screen.ThemeSettings) { launchSingleTop = true } } }
                )
            }
            composable<Screen.ThemeSettings> { entry ->
                ThemeSettingsScreen(
                    onBack = { entry.ifOnTop { navController.popBackStack() } },
                    onThemeChange = onThemeChange
                )
            }
        }
    }
}
