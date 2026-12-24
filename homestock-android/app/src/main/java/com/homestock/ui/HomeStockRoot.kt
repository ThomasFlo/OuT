package com.homestock.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import com.homestock.ui.components.SyncBanner
import com.homestock.ui.components.SyncStatus
import com.homestock.ui.components.rememberSyncBannerDue
import com.homestock.ui.feedback.LocalUiMessages
import com.homestock.ui.feedback.UiMessagesEffect
import com.homestock.ui.navigation.BottomTab
import com.homestock.ui.navigation.Routes
import com.homestock.ui.screens.add.AddObjetScreen
import com.homestock.ui.screens.categories.CategoriesScreen
import com.homestock.ui.screens.categories.CategoryDetailScreen
import com.homestock.ui.screens.detail.ObjetDetailScreen
import com.homestock.ui.screens.onboarding.OnboardingScreen
import com.homestock.ui.screens.search.SearchScreen
import com.homestock.ui.screens.settings.SettingsScreen
import com.homestock.ui.screens.setup.SetupScreen
import com.homestock.ui.screens.wine.AddWineScreen
import com.homestock.ui.screens.wine.WineImportScreen
import com.homestock.ui.screens.wine.WineScreen
import com.homestock.ui.screens.zones.EmplacementScreen
import com.homestock.ui.screens.zones.ZoneDetailScreen
import com.homestock.ui.screens.zones.ZonesScreen
import com.homestock.update.UpdateViewModel
import com.homestock.update.pendingVersion

/**
 * @param voiceSearchRequested set by MainActivity when it was launched from
 *   the "Où est… ?" app shortcut: we jump to Accueil and open the « Où
 *   est… ? » panel, already listening. [onVoiceSearchHandled] clears the
 *   request.
 */
@Composable
fun HomeStockRoot(
    voiceSearchRequested: Boolean = false,
    onVoiceSearchHandled: () -> Unit = {},
    viewModel: MainViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    // One snackbar bus for the whole app (see UiMessages).
    CompositionLocalProvider(LocalUiMessages provides viewModel.uiMessages) {
        // The theme's background behind everything (Setup has no Scaffold).
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val current = settings
            when {
                current == null -> Unit // brief blank frame before DataStore emits
                // A pending shortcut request is kept and honoured once setup is done.
                !current.setupCompleted -> SetupScreen()
                else -> MainScaffold(
                    viewModel = viewModel,
                    showOnboarding = !current.onboardingDone,
                    voiceSearchRequested = voiceSearchRequested,
                    onVoiceSearchHandled = onVoiceSearchHandled,
                )
            }
        }
    }
}

/**
 * Pops [entry] only if it is still the top of the back stack. Guards against
 * double taps / double callbacks popping one screen too many (popping the
 * start destination leaves a blank NavHost).
 */
private fun NavController.popIfCurrent(entry: NavBackStackEntry) {
    if (currentBackStackEntry === entry) popBackStack()
}

/**
 * Opens a bottom tab: one saved back stack per tab, Accueil (the start
 * destination) at the bottom, so back from any tab root goes to Accueil,
 * then leaves the app.
 */
private fun NavController.navigateToTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * Height kept free under the app snackbar on screens with floating buttons,
 * so « « Tournevis » supprimé · Annuler » never covers them.
 */
private fun snackbarClearance(route: String?): Dp = when (route) {
    Routes.SEARCH -> 88.dp // « Où est… ? »
    Routes.ZONES -> 72.dp // « Nouvelle zone »
    Routes.WINE -> 72.dp // « Ajouter »
    Routes.ZONE_DETAIL -> 72.dp // « Ajouter ici »
    Routes.EMPLACEMENT_DETAIL -> 72.dp // « Ajouter ici »
    Routes.ADD_PATTERN -> 144.dp // « Enregistrer » + « Enregistrer et ajouter un autre »
    Routes.OBJET_EDIT -> 96.dp // « Enregistrer »
    Routes.ADD_WINE -> 72.dp // « Enregistrer la bouteille »
    else -> 0.dp
}

@Composable
private fun MainScaffold(
    viewModel: MainViewModel,
    showOnboarding: Boolean,
    voiceSearchRequested: Boolean,
    onVoiceSearchHandled: () -> Unit,
) {
    val navController = rememberNavController()
    // Activity-scoped (this composable is outside the NavHost): one update
    // state for the Réglages tab badge and the Réglages card. It checks the
    // NAS once, silently: no dialog at launch.
    val updateViewModel: UpdateViewModel = hiltViewModel()
    val updateState by updateViewModel.state.collectAsStateWithLifecycle()
    val updatePending = updateState.pendingVersion != null
    val connected by viewModel.connected.collectAsStateWithLifecycle()
    val pendingSync by viewModel.pendingSyncCount.collectAsStateWithLifecycle()
    val syncing by viewModel.syncing.collectAsStateWithLifecycle()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val currentOnVoiceSearchHandled by rememberUpdatedState(onVoiceSearchHandled)
    val snackbarHostState = remember { SnackbarHostState() }

    // Set when the shortcut asked for voice search; consumed by SearchScreen
    // once its « Où est… ? » panel is open.
    var voiceStartPending by remember { mutableStateOf(false) }

    UiMessagesEffect(viewModel.uiMessages, snackbarHostState)

    LaunchedEffect(voiceSearchRequested) {
        if (voiceSearchRequested) {
            currentOnVoiceSearchHandled()
            runCatching { navController.navigateToTab(Routes.SEARCH) }
            voiceStartPending = true
        }
    }

    // First run after the NAS setup: the 3 intro screens, once.
    LaunchedEffect(showOnboarding) {
        if (showOnboarding) {
            runCatching {
                navController.navigate(Routes.ONBOARDING) { launchSingleTop = true }
            }
        }
    }

    val retrySync = remember(viewModel) { { viewModel.retrySync() } }
    val refresh: suspend () -> Unit = remember(viewModel) { { viewModel.refresh() } }
    val problem = !connected || pendingSync > 0
    val syncStatus = SyncStatus(
        connected = connected,
        pendingCount = pendingSync,
        syncing = syncing,
        onRetry = retrySync,
        bannerDue = rememberSyncBannerDue(problem),
        refresh = refresh,
    )

    val onTabRoot = BottomTab.isTabRoute(currentRoute)
    // A fiche opened from anywhere goes on top of « Consultés récemment ».
    val openObjet: (Long) -> Unit = { localId ->
        viewModel.recordViewed(localId)
        navController.navigate(Routes.objetDetail(localId))
    }

    CompositionLocalProvider(LocalSyncStatus provides syncStatus) {
        Scaffold(
            snackbarHost = {
                SnackbarHost(
                    snackbarHostState,
                    Modifier
                        .padding(bottom = snackbarClearance(currentRoute))
                        // Above the keyboard (e.g. « Tournevis ajouté » while
                        // typing the next one); the navigation bar is already
                        // accounted for by the Scaffold.
                        .windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets.navigationBars)),
                )
            },
            bottomBar = {
                if (onTabRoot) {
                    NavigationBar {
                        BottomTab.entries.forEach { tab ->
                            val selected = backStackEntry?.destination?.hierarchy
                                ?.any { it.route == tab.route } == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navController.navigateToTab(tab.route) },
                                // The label is always shown: the icon itself
                                // stays silent for TalkBack (no "Vins, Vins").
                                icon = {
                                    if (tab == BottomTab.SETTINGS && updatePending) {
                                        BadgedBox(
                                            badge = {
                                                Badge(
                                                    Modifier.semantics {
                                                        contentDescription = "Mise à jour disponible"
                                                    },
                                                )
                                            },
                                        ) { Icon(tab.icon, contentDescription = null) }
                                    } else {
                                        Icon(tab.icon, contentDescription = null)
                                    }
                                },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            // consumeWindowInsets: the screens' own top bars must not add the
            // status bar height a second time.
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding),
            ) {
                // The tab roots show the offline / pending strip under their
                // own header; the other screens get it here, above theirs.
                if (!onTabRoot && currentRoute != Routes.ONBOARDING) {
                    SyncBanner(syncStatus)
                }
                NavHost(
                    navController = navController,
                    startDestination = Routes.SEARCH,
                    modifier = Modifier.weight(1f),
                ) {
                    // ----- Tabs -----
                    composable(Routes.SEARCH) {
                        SearchScreen(
                            onObjet = openObjet,
                            onZone = { navController.navigate(Routes.zoneDetail(it)) },
                            onAdd = { navController.navigate(Routes.ADD) },
                            onAddNamed = { nom -> navController.navigate(Routes.addPrefill(nom = nom)) },
                            onAddVoice = { nom, zoneId, emp, qty ->
                                navController.navigate(Routes.addPrefill(nom, zoneId, emp, qty))
                            },
                            onAllZones = { navController.navigateToTab(Routes.ZONES) },
                            // Held while the intro screens are on top: the panel
                            // opens on Accueil once they are closed.
                            startVoice = voiceStartPending && !showOnboarding,
                            onVoiceStartConsumed = { voiceStartPending = false },
                        )
                    }
                    composable(Routes.ZONES) {
                        ZonesScreen(
                            onZone = { navController.navigate(Routes.zoneDetail(it)) },
                            onCategories = { navController.navigate(Routes.CATEGORIES) },
                        )
                    }
                    composable(Routes.WINE) { entry ->
                        // Left by the photo import: "4 bouteilles ajoutées".
                        val importMessage by entry.savedStateHandle
                            .getStateFlow<String?>(Routes.WINE_IMPORT_RESULT, null)
                            .collectAsStateWithLifecycle()
                        WineScreen(
                            onBack = null, // tab root: no back arrow
                            onObjet = openObjet,
                            onAddBottle = { navController.navigate(Routes.ADD_WINE) },
                            onImportPhoto = { source -> navController.navigate(Routes.wineImport(source.arg)) },
                            importMessage = importMessage,
                            onImportMessageShown = {
                                entry.savedStateHandle.set<String?>(Routes.WINE_IMPORT_RESULT, null)
                            },
                            connected = connected,
                        )
                    }
                    composable(Routes.SETTINGS) {
                        SettingsScreen(
                            updateViewModel = updateViewModel,
                            onManageZones = { navController.navigateToTab(Routes.ZONES) },
                            onReplayOnboarding = {
                                navController.navigate(Routes.ONBOARDING) { launchSingleTop = true }
                            },
                        )
                    }

                    // ----- Other screens -----
                    composable(Routes.ONBOARDING) { entry ->
                        OnboardingScreen(
                            onFinish = {
                                viewModel.setOnboardingDone()
                                navController.popIfCurrent(entry)
                            },
                        )
                    }
                    composable(Routes.CATEGORIES) { entry ->
                        CategoriesScreen(
                            onCategory = { navController.navigate(Routes.categoryDetail(it)) },
                            onWine = { navController.navigateToTab(Routes.WINE) },
                            onBack = { navController.popIfCurrent(entry) },
                        )
                    }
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
                            onObjet = openObjet,
                            onEmplacement = { navController.navigate(Routes.emplacementDetail(it)) },
                            onAddHere = { zoneId, emplacementId ->
                                navController.navigate(
                                    Routes.addPrefill(zoneId = zoneId, emplacementId = emplacementId),
                                )
                            },
                            connected = connected,
                        )
                    }
                    composable(Routes.EMPLACEMENT_DETAIL) { entry ->
                        EmplacementScreen(
                            onBack = { navController.popIfCurrent(entry) },
                            onObjet = openObjet,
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
                            onObjet = openObjet,
                            onAdd = { navController.navigate(Routes.ADD) },
                        )
                    }
                    composable(Routes.OBJET_DETAIL) { entry ->
                        ObjetDetailScreen(
                            onBack = { navController.popIfCurrent(entry) },
                            onEdit = { navController.navigate(Routes.editObjet(it)) },
                            onZone = { navController.navigate(Routes.zoneDetail(it)) },
                            onCategory = { navController.navigate(Routes.categoryDetail(it)) },
                            // « Aussi dans cet emplacement »: another fiche on top.
                            onObjet = openObjet,
                            connected = connected,
                        )
                    }
                    composable(Routes.OBJET_EDIT) { entry ->
                        // Reuses the add form in edit mode (localId nav arg).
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
}
