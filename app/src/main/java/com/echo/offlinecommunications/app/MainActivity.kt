package com.echo.offlinecommunications.app

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.echo.offlinecommunications.feature.devices.DevicesScreen
import com.echo.offlinecommunications.feature.mesh.MeshScreen
import com.echo.offlinecommunications.feature.messages.MessagesScreen
import com.echo.offlinecommunications.feature.radio.RadioScreen
import com.echo.offlinecommunications.feature.settings.SettingsScreen
import com.echo.offlinecommunications.ui.components.PermissionRationaleDialog
import com.echo.offlinecommunications.ui.theme.EchoColors
import com.echo.offlinecommunications.ui.theme.EchoTheme

private enum class EchoRoute(val route: String, val label: String, val icon: ImageVector) {
    RADIO("radio", "Radio", Icons.Default.Radio),
    DEVICES("devices", "Devices", Icons.Default.Devices),
    MESSAGES("messages", "Messages", Icons.AutoMirrored.Filled.Chat),
    MESH("mesh", "Mesh", Icons.Default.Hub),
    SETTINGS("settings", "Settings", Icons.Default.Settings)
}

class MainActivity : ComponentActivity() {
    private var attachedViewModel: EchoMainViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as EchoApplication
        val factory = EchoMainViewModel.Factory(app.container, applicationContext)

        setContent {
            EchoTheme {
                val viewModel: EchoMainViewModel = viewModel(factory = factory)
                attachedViewModel = viewModel
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    viewModel.refreshPermissions()
                }
                EchoRootApp(viewModel = viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        attachedViewModel?.refreshPermissions()
    }
}

@Composable
private fun EchoRootApp(viewModel: EchoMainViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: EchoRoute.RADIO.route

    var showPermissionDialog by remember { mutableStateOf(false) }
    var pendingStartSession by remember { mutableStateOf(false) }

    val corePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
        if (pendingStartSession && viewModel.getRequiredRuntimePermissions().isEmpty()) {
            pendingStartSession = false
            viewModel.toggleSession()
        }
    }

    val sosLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
    }

    fun navigateTo(route: EchoRoute) {
        navController.navigate(route.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        containerColor = EchoColors.BgMain,
        bottomBar = {
            NavigationBar(
                containerColor = EchoColors.BgSecondary,
                contentColor = EchoColors.TextPrimary
            ) {
                EchoRoute.entries.forEach { tab ->
                    val selected = currentRoute == tab.route
                    NavigationBarItem(
                        selected = selected,
                        onClick = { navigateTo(tab) },
                        icon = {
                            when {
                                tab == EchoRoute.MESSAGES && state.totalUnreadMessages > 0 -> {
                                    BadgedBox(badge = { Badge { Text("${state.totalUnreadMessages}") } }) {
                                        Icon(tab.icon, contentDescription = tab.label)
                                    }
                                }
                                tab == EchoRoute.DEVICES && state.pendingVerificationPeers.isNotEmpty() -> {
                                    BadgedBox(badge = { Badge { Text("${state.pendingVerificationPeers.size}") } }) {
                                        Icon(tab.icon, contentDescription = tab.label)
                                    }
                                }
                                else -> Icon(tab.icon, contentDescription = tab.label)
                            }
                        },
                        label = {
                            Text(
                                text = tab.label.uppercase(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = EchoColors.Accent,
                            selectedTextColor = EchoColors.Accent,
                            unselectedIconColor = EchoColors.TextSecondary,
                            unselectedTextColor = EchoColors.TextSecondary,
                            indicatorColor = EchoColors.AccentDim
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .background(EchoColors.BgMain)
        ) {
            NavHost(
                navController = navController,
                startDestination = EchoRoute.RADIO.route
            ) {
                composable(EchoRoute.RADIO.route) {
                    RadioScreen(
                        state = state,
                        onToggleSession = {
                            val missing = viewModel.getRequiredRuntimePermissions()
                            if (!state.sessionActive && missing.isNotEmpty()) {
                                pendingStartSession = true
                                showPermissionDialog = true
                            } else {
                                viewModel.toggleSession()
                            }
                        },
                        onPttPress = {
                            if (state.permissionAudit?.microphoneGranted != true) {
                                showPermissionDialog = true
                            } else {
                                viewModel.onPttPressed()
                            }
                        },
                        onPttRelease = viewModel::onPttReleased,
                        onSelectChannel = viewModel::selectChannel,
                        onStepChannel = viewModel::stepChannel,
                        onSelectPresetNumber = viewModel::selectPresetChannelNumber,
                        onRequestJoinChannel = viewModel::requestJoinChannel,
                        onApproveJoinRequest = viewModel::approveChannelJoinRequest,
                        onRejectJoinRequest = viewModel::rejectChannelJoinRequest,
                        onConfirmVerification = viewModel::confirmPeerVerification,
                        onRejectVerification = viewModel::rejectPeerVerification,
                        onConnectAndJoinBeacon = viewModel::connectAndJoinBeaconChannel,
                        onTriggerSos = viewModel::triggerSosAlert,
                        onAckSos = viewModel::acknowledgeSosAlert,
                        onCancelSos = viewModel::cancelSosAlert,
                        onOpenSettings = { navigateTo(EchoRoute.SETTINGS) },
                        onOpenDevices = { navigateTo(EchoRoute.DEVICES) }
                    )
                }
                composable(EchoRoute.DEVICES.route) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    DevicesScreen(
                        state = state,
                        onScanClick = viewModel::triggerDiscoveryScan,
                        onOpenLocationSettings = {
                            context.startActivity(
                                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        },
                        onConnectPeer = viewModel::connectToPeer,
                        onCancelConnection = viewModel::cancelPeerConnection,
                        onConnectAndJoinBeacon = viewModel::connectAndJoinBeaconChannel,
                        onConfirmVerification = viewModel::confirmPeerVerification,
                        onRejectVerification = viewModel::rejectPeerVerification,
                        onDisconnectPeer = viewModel::disconnectPeer,
                        onBlockPeer = viewModel::blockPeer,
                        onRequestPermissions = { showPermissionDialog = true },
                        onOpenPrivateDm = { peerId ->
                            viewModel.openPrivateChannel(peerId)
                            navigateTo(EchoRoute.MESSAGES)
                        },
                        onHostHotspot = viewModel::startLocalHotspotHost,
                        onConnectHotspot = viewModel::connectLocalHotspot,
                        onConnectHotspotGateway = viewModel::connectHotspotGateway,
                        onDetectHotspotGatewayIp = viewModel::detectLocalHotspotGatewayIp
                    )
                }
                composable(EchoRoute.MESSAGES.route) {
                    MessagesScreen(
                        state = state,
                        onSelectChannel = viewModel::selectChannel,
                        onCreateChannel = viewModel::createGroupChannel,
                        onRenameChannel = viewModel::renameOwnedChannel,
                        onTransferOwnership = viewModel::transferChannelOwnership,
                        onRemoveMember = viewModel::removeMemberFromOwnedChannel,
                        onLeaveChannel = viewModel::leaveChannel,
                        onInvitePeerToChannel = viewModel::invitePeerToProtectedChannel,
                        onRequestJoinChannel = viewModel::requestJoinChannel,
                        onApproveJoinRequest = viewModel::approveChannelJoinRequest,
                        onRejectJoinRequest = viewModel::rejectChannelJoinRequest,
                        onConnectAndJoinBeacon = viewModel::connectAndJoinBeaconChannel,
                        onCreateInviteUri = viewModel::createChannelInviteUri,
                        onJoinFromInviteUri = viewModel::joinChannelFromInviteUri,
                        onSendMessage = viewModel::sendTextMessage,
                        onRetryMessage = viewModel::retryMessage,
                        onClearMessages = viewModel::clearChannelMessages
                    )
                }
                composable(EchoRoute.MESH.route) {
                    MeshScreen(state = state)
                }
                composable(EchoRoute.SETTINGS.route) {
                    SettingsScreen(
                        state = state,
                        onUpdateAlias = viewModel::updateAlias,
                        onSelectTransportMode = viewModel::setTransportMode,
                        onSelectAudioQuality = viewModel::setAudioQuality,
                        onSelectOutputRoute = viewModel::setOutputRoute,
                        onToggleNotificationSounds = viewModel::setNotificationSounds,
                        onToggleHaptics = viewModel::setHapticFeedback,
                        onToggleMeshRelay = viewModel::setMeshRelayEnabled,
                        onChangeMeshHops = viewModel::setMeshMaxHops,
                        onToggleExperimentalMeshVoice = viewModel::setExperimentalMeshVoice,
                        onToggleBatterySaving = viewModel::setBatterySavingMode,
                        onToggleSosLocation = viewModel::setSosIncludeLocation,
                        onToggleAutoTrustKnownPeers = viewModel::setAutoTrustKnownPeers,
                        onClearTrustedPeers = viewModel::clearTrustedPeers,
                        onRequestPermissions = { showPermissionDialog = true },
                        onRequestSosLocationPermission = {
                            sosLocationLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        },
                        onUnblockDevice = viewModel::unblockPeer,
                        onClearDiagnostics = viewModel::clearDiagnostics,
                        onResetLocalData = viewModel::resetLocalData
                    )
                }
            }
        }
    }

    if (showPermissionDialog) {
        val missing = (state.permissionAudit?.missingCorePermissions.orEmpty() +
            state.permissionAudit?.missingOptionalPermissions.orEmpty())
            .filter { it.permission != Manifest.permission.ACCESS_FINE_LOCATION || it.isRequiredForCore }
        if (missing.isNotEmpty()) {
            PermissionRationaleDialog(
                missingPermissions = missing,
                onGrantClick = {
                    showPermissionDialog = false
                    corePermissionLauncher.launch(missing.map { it.permission }.distinct().toTypedArray())
                },
                onDismiss = { showPermissionDialog = false }
            )
        } else {
            showPermissionDialog = false
            viewModel.toggleSession()
        }
    }
}
