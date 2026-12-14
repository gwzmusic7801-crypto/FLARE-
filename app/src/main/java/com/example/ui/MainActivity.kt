package com.example.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.service.NotificationHelper
import com.example.ui.components.ApiConfigSheet
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.LogScreen
import com.example.ui.screens.SetupScreen
import com.example.ui.theme.PulseQueueTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
data object SetupRoute

@Serializable
data object DashboardRoute

@Serializable
data object LogsRoute

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val openApiSheetFromIntent = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openApiSheetFromIntent.value =
            intent?.getBooleanExtra(NotificationHelper.EXTRA_OPEN_API_CONFIG, false) == true

        setContent {
            PulseQueueTheme {
                PulseQueueRoot(
                    viewModel = viewModel,
                    openApiSheetTrigger = openApiSheetFromIntent.value,
                    onConsumeApiSheetTrigger = { openApiSheetFromIntent.value = false },
                    onOpenBrowser = {
                        startActivity(Intent(this, BrowserActivity::class.java))
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(NotificationHelper.EXTRA_OPEN_API_CONFIG, false)) {
            openApiSheetFromIntent.value = true
        }
    }
}

@Composable
private fun PulseQueueRoot(
    viewModel: MainViewModel,
    openApiSheetTrigger: Boolean,
    onConsumeApiSheetTrigger: () -> Unit,
    onOpenBrowser: () -> Unit,
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    val config by viewModel.configState.collectAsStateWithLifecycle()
    val engineState by viewModel.engineState.collectAsStateWithLifecycle()
    val igVerifyState by viewModel.igVerifyState.collectAsStateWithLifecycle()
    val setupPrTestState by viewModel.setupPrTestState.collectAsStateWithLifecycle()
    val sheetPrTestState by viewModel.sheetPrTestState.collectAsStateWithLifecycle()
    val recentLogs by viewModel.recentLogs.collectAsStateWithLifecycle()
    val allLogs by viewModel.allLogs.collectAsStateWithLifecycle()
    val followedCount by viewModel.followedCount.collectAsStateWithLifecycle()
    val unfollowedCount by viewModel.unfollowedCount.collectAsStateWithLifecycle()
    val failedCount by viewModel.failedCount.collectAsStateWithLifecycle()
    val queueSize by viewModel.queueSize.collectAsStateWithLifecycle()

    var showApiSheet by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val savedMessage = stringResource(R.string.api_sheet_saved)

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { /* granted or denied gracefully */ },
    )

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(openApiSheetTrigger) {
        if (openApiSheetTrigger) {
            viewModel.resetSheetTestState()
            showApiSheet = true
            onConsumeApiSheetTrigger()
        }
    }

    val navItems = listOf(
        Triple(SetupRoute, stringResource(R.string.nav_setup), Icons.Filled.Tune to Icons.Outlined.Tune),
        Triple(DashboardRoute, stringResource(R.string.nav_dashboard), Icons.Filled.Dashboard to Icons.Outlined.Dashboard),
        Triple(LogsRoute, stringResource(R.string.nav_logs), Icons.Filled.ReceiptLong to Icons.Outlined.ReceiptLong),
    )

    fun navigateTo(route: Any) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = {
                        viewModel.resetSheetTestState()
                        showApiSheet = true
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.testTag("fab_api_config"),
                ) {
                    Text(
                        text = stringResource(R.string.fab_api_label),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        navItems.forEach { (route, label, icons) ->
                            val selected = currentDestination?.hasRoute(route::class) == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) icons.first else icons.second,
                                        contentDescription = label,
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("nav_${label.lowercase()}"),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.padding(top = 8.dp),
                    ) {
                        navItems.forEach { (route, label, icons) ->
                            val selected = currentDestination?.hasRoute(route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) icons.first else icons.second,
                                        contentDescription = label,
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("rail_${label.lowercase()}"),
                            )
                        }
                    }
                }

            NavHost(
                navController = navController,
                startDestination = SetupRoute,
                modifier = Modifier.weight(1f),
            ) {
                composable<SetupRoute> {
                    SetupScreen(
                        config = config,
                        igVerifyState = igVerifyState,
                        prTestState = setupPrTestState,
                        onVerifyInstagram = { cookie -> viewModel.verifyInstagramCookie(cookie) },
                        onTestPrSocial = { url, tok -> viewModel.testPrSocialFromSetup(url, tok) },
                        onSaveAndContinue = { cookie, url, tok, threshold, fMin, fMax, uMin, uMax ->
                            viewModel.saveFullSetup(
                                cookieHeader = cookie,
                                baseUrl = url,
                                token = tok,
                                followThreshold = threshold,
                                followDelayMinMs = fMin,
                                followDelayMaxMs = fMax,
                                unfollowDelayMinMs = uMin,
                                unfollowDelayMaxMs = uMax,
                            ) {
                                navigateTo(DashboardRoute)
                            }
                        },
                    )
                }

                composable<DashboardRoute> {
                    DashboardScreen(
                        config = config,
                        engineState = engineState,
                        followedCount = followedCount,
                        unfollowedCount = unfollowedCount,
                        failedCount = failedCount,
                        queueSize = queueSize,
                        recentLogs = recentLogs,
                        onStart = { viewModel.startAutomation() },
                        onPause = { viewModel.pauseAutomation() },
                        onResume = { viewModel.resumeAutomation() },
                        onStop = { viewModel.stopAutomation() },
                        onOpenBrowser = onOpenBrowser,
                    )
                }

                composable<LogsRoute> {
                    LogScreen(
                        logs = allLogs,
                        onClearQueue = { viewModel.clearQueue() },
                    )
                }
            }
        }

        ApiConfigSheet(
            visible = showApiSheet,
            initialBaseUrl = config.prApiBaseUrl,
            initialToken = config.prApiToken,
            testState = sheetPrTestState,
            onTestConnection = { url, tok -> viewModel.testPrSocialFromSheet(url, tok) },
            onSave = { url, tok ->
                viewModel.saveApiConfig(url, tok) {
                    showApiSheet = false
                    scope.launch {
                        snackbarHostState.showSnackbar(savedMessage)
                    }
                }
            },
            onDismiss = { showApiSheet = false },
        )
        }
    }
}
