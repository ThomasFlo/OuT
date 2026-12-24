package com.homestock.ui

import android.widget.Toast
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.homestock.ui.components.LocalSyncStatus
import com.homestock.ui.components.SyncStatus
import com.homestock.ui.navigation.BottomTab
import com.homestock.ui.navigation.Routes
import com.homestock.ui.screens.add.AddObjetScreen
import com.homestock.ui.screens.categories.CategoriesScreen
import com.homestock.ui.screens.categories.CategoryDetailScreen
import com.homestock.ui.screens.detail.ObjetDetailScreen
import com.homestock.ui.screens.search.SearchScreen
import com.homestock.ui.screens.settings.SettingsScreen
import com.homestock.ui.screens.setup.SetupScreen
import com.homestock.ui.screens.wine.AddWineScreen
import com.homestock.ui.screens.wine.WineImportScreen
import com.homestock.ui.screens.wine.WineScreen
import com.homestock.ui.screens.zones.ZoneDetailScreen
import com.homestock.ui.screens.zones.ZonesScreen
import com.homestock.update.UpdateGate

/**
 * @param voiceSearchRequested set by MainActivity when it was launched from
 *   the "Où est… ?" app shortcut: we jump to the search tab and start the
 *   microphone right away. [onVoiceSearchHandled] clears the request.
 */
@Composable
fun HomeStockRoot(
    voiceSearchRequested: Boolean = false,
    onVoiceSearchHandled: () -> Unit = {},
    viewModel: MainViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val current = settings ?: return // brief loading flash before DataStore emits

    if (!current.setupCompleted) {
        // A pending shortcut request is kept and honoured once setup is done.
        SetupScreen()
        return
    }
    MainScaffold(viewModel, voiceSearchRequested, onVoiceSearchHandled)
    // Self-update prompt: silent if up to date, dialog otherwise. Placed
    // OUTSIDE the scaffold so the dialog overlays whatever route is active.
    UpdateGate()
}

/**
 * Pops [entry] only if it is still the top of the back stack. Guards against
 * double taps / double callbacks popping one screen too many (popping the
 * start destination leaves a blank NavHost).
 */
private fun NavController.popIfCurrent(entry: NavBackStackEntry) {
    if (currentBackStackEntry === entry) popBackStack()
}

@Composable
private fun MainScaffold(
    viewModel: MainViewModel,
    voiceSearchRequested: Boolean,
    onVoiceSearchHandled: () -> Unit,
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val connected by viewModel.connected.collectAsStateWithLifecycle()
    val pendingSync by viewModel.pendingSyncCount.collectAsStateWithLifecycle()
    val syncing by viewModel.syncing.collectAsStateWithLifecycle()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.hierarchy?.firstOrNull()?.route
    val currentOnVoiceSearchHandled by rememberUpdatedState(onVoiceSearchHandled)

    // Set when the shortcut asked for voice search; consumed by SearchScreen
    // once its mic button has started listening.
    var voiceStartPending by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.syncMessages.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(voiceSearchRequested) {
        if (voiceSearchRequested) {
            currentOnVoiceSearchHandled()
            runCatching {
                navController.navigate(Routes.SEARCH) {
                    popUpTo(navController.graph.findStartDestination().id) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }
            voiceStartPending = true
        }
    }

    val retrySync = remember(viewModel) { { viewModel.retrySync() } }
    val syncStatus = SyncStatus(
        connected = connected,
        pendingCount = pendingSync,
        syncing = syncing,
        onRetry = retrySync,
    )

    val showBottomBar = BottomTab.entries.any { it.route == currentRoute }

    CompositionLocalProvider(LocalSyncStatus provides syncStatus) {
        Scaffold(
            bottomBar = {
                if (showBottomBar) {
                    NavigationBar {
                        BottomTab.entries.forEach { tab ->
                            val selected = backStackEntry?.destination?.hierarchy
                                ?.any { it.route == tab.route } == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            NavHost(
                navController = navController,
                startDestination = Routes.SEARCH,
                modifier = Modifier.padding(padding),
            ) {
                composable(Routes.SEARCH) {
                    SearchScreen(
                        connected = connected,
                        onObjet = { navController.navigate(Routes.objetDetail(it)) },
                        onZone = { navController.navigate(Routes.zoneDetail(it)) },
                        onAdd = { navController.navigate(Routes.ADD) },
                        onAddVoice = { nom, zoneId, emp, qty ->
                            navController.navigate(Routes.addPrefill(nom, zoneId, emp, qty))
                        },
                        onRetrySync = retrySync,
                        startVoice = voiceStartPending,
                        onVoiceStartConsumed = { voiceStartPending = false },
                    )
                }
                composable(Routes.ZONES) {
                    ZonesScreen(
                        connected = connected,
                        onZone = { navController.navigate(Routes.zoneDetail(it)) },
                        onWine = { navController.navigate(Routes.WINE) },
                    )
                }
                composable(Routes.CATEGORIES) {
                    CategoriesScreen(
                        onCategory = { navController.navigate(Routes.categoryDetail(it)) },
                        onWine = { navController.navigate(Routes.WINE) },
                    )
                }
                composable(Routes.SETTINGS) { SettingsScreen() }

                composable(
                    route = Routes.ADD_PATTERN,
                    arguments = listOf(
                        navArgument("nom") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("zoneId") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("emp") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("qty") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("empId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    ),
                ) { entry ->
                    AddObjetScreen(onDone = { navController.popIfCurrent(entry) })
                }
                composable(Routes.ZONE_DETAIL) { entry ->
                    ZoneDetailScreen(
                        onBack = { navController.popIfCurrent(entry) },
                        onObjet = { navController.navigate(Routes.objetDetail(it)) },
                        onAddHere = { zoneId, emplacementId ->
                            navController.navigate(
                                Routes.addPrefill(zoneId = zoneId, emplacementId = emplacementId),
                            )
                        },
                        connected = connected,
                    )
                }
                composable(Routes.CATEGORY_DETAIL) { entry ->
                    CategoryDetailScreen(
                        onBack = { navController.popIfCurrent(entry) },
                        onObjet = { navController.navigate(Routes.objetDetail(it)) },
                        connected = connected,
                    )
                }
                composable(Routes.OBJET_DETAIL) { entry ->
                    ObjetDetailScreen(
                        onBack = { navController.popIfCurrent(entry) },
                        onEdit = { navController.navigate(Routes.editObjet(it)) },
                        onZone = { navController.navigate(Routes.zoneDetail(it)) },
                        onCategory = { navController.navigate(Routes.categoryDetail(it)) },
                        connected = connected,
                    )
                }
                composable(Routes.OBJET_EDIT) { entry ->
                    // Reuses the add stepper in edit mode (localId nav arg).
                    AddObjetScreen(
                        onDone = { navController.popIfCurrent(entry) },
                        onDeleted = {
                            // The fiche underneath shows a now-deleted object:
                            // pop it together with the editor, back to the list.
                            if (navController.currentBackStackEntry === entry) {
                                val popped = navController.popBackStack(
                                    Routes.OBJET_DETAIL,
                                    inclusive = true,
                                )
                                if (!popped) navController.popBackStack()
                            }
                        },
                    )
                }
                composable(Routes.WINE) { entry ->
                    // Left by the photo import: "4 bouteilles ajoutées".
                    val importMessage by entry.savedStateHandle
                        .getStateFlow<String?>(Routes.WINE_IMPORT_RESULT, null)
                        .collectAsStateWithLifecycle()
                    WineScreen(
                        onBack = { navController.popIfCurrent(entry) },
                        onObjet = { navController.navigate(Routes.objetDetail(it)) },
                        onAddBottle = { navController.navigate(Routes.ADD_WINE) },
                        onImportPhoto = { source -> navController.navigate(Routes.wineImport(source.arg)) },
                        importMessage = importMessage,
                        onImportMessageShown = {
                            entry.savedStateHandle.set<String?>(Routes.WINE_IMPORT_RESULT, null)
                        },
                        connected = connected,
                    )
                }
                composable(Routes.ADD_WINE) { entry ->
                    AddWineScreen(onDone = { navController.popIfCurrent(entry) })
                }
                composable(
                    Routes.WINE_IMPORT_PATTERN,
                    arguments = listOf(
                        navArgument("source") { type = NavType.StringType; nullable = true; defaultValue = null },
                    ),
                ) { entry ->
                    WineImportScreen(
                        onBack = { navController.popIfCurrent(entry) },
                        onDone = { message ->
                            if (navController.currentBackStackEntry === entry) {
                                navController.previousBackStackEntry?.savedStateHandle
                                    ?.set(Routes.WINE_IMPORT_RESULT, message)
                            }
                            navController.popIfCurrent(entry)
                        },
                    )
                }
            }
        }
    }
}
