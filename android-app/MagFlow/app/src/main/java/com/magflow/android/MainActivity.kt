package com.magflow.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.magflow.android.model.TorrentSummary
import com.magflow.android.ui.screens.AddMagnetSheet
import com.magflow.android.ui.screens.CinemaPlayerScreen
import com.magflow.android.ui.screens.DownloadsScreen
import com.magflow.android.ui.screens.LocalFilesScreen
import com.magflow.android.ui.screens.ServerSettingsScreen
import com.magflow.android.ui.screens.TorrentDetailScreen
import com.magflow.android.ui.screens.TrackerSearchScreen
import com.magflow.android.ui.theme.CinemaPalette
import com.magflow.android.ui.theme.MagFlowTheme
import com.magflow.android.viewmodel.TorrentViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: TorrentViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(0xFF0A0C10.toInt()),
            navigationBarStyle = SystemBarStyle.dark(0xFF12161F.toInt())
        )
        handleIncomingIntent(intent)

        setContent {
            MagFlowTheme {
                val state by viewModel.uiState.collectAsState()
                var selectedTab by remember { mutableIntStateOf(0) }
                var selectedDetail by remember { mutableStateOf<TorrentSummary?>(null) }
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(state.snackbarMessage) {
                    val msg = state.snackbarMessage
                    if (msg != null) {
                        snackbarHostState.showSnackbar(msg)
                        viewModel.clearMessage()
                    }
                }

                when {
                    state.activeCinemaRequest != null -> {
                        val req = state.activeCinemaRequest!!
                        val activeTorrentId = req.playlist.getOrNull(req.startIndex)?.torrentId
                        val liveTorrent = activeTorrentId?.let { tid -> state.torrents.firstOrNull { it.id == tid } }
                        CinemaPlayerScreen(
                            request = req,
                            liveTorrent = liveTorrent,
                            isSwitchingQuality = state.preparingInstantWatchTitle != null,
                            onLoadSavedPosition = { id -> viewModel.loadPlaybackPosition(id) },
                            onSavePosition = { id, pos -> viewModel.savePlaybackPosition(id, pos) },
                            onSwitchQuality = { variant, posMs -> viewModel.switchQualityVariant(variant, posMs) },
                            onPlayRelatedResult = { res -> viewModel.instantWatchFromTracker(res) },
                            onReannounce = { tid -> viewModel.reannounce(tid) },
                            onPrewarmFile = { tid, fIdx -> viewModel.prewarmFile(tid, fIdx) },
                            onClose = { viewModel.closeCinema() }
                        )
                    }
                    selectedDetail != null -> {
                        TorrentDetailScreen(
                            torrentId = selectedDetail!!.id,
                            initialSummary = selectedDetail!!,
                            state = state,
                            viewModel = viewModel,
                            onBack = { selectedDetail = null }
                        )
                    }
                    else -> {
                        val navColors = NavigationBarItemDefaults.colors(
                            selectedIconColor = CinemaPalette.AccentBlue,
                            selectedTextColor = CinemaPalette.TextPrimary,
                            indicatorColor = CinemaPalette.AccentBlue.copy(alpha = 0.16f),
                            unselectedIconColor = CinemaPalette.TextSecondary,
                            unselectedTextColor = CinemaPalette.TextSecondary
                        )

                        Scaffold(
                            containerColor = CinemaPalette.Background,
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            bottomBar = {
                                Column {
                                    HorizontalDivider(thickness = 1.dp, color = CinemaPalette.Border)
                                    NavigationBar(
                                        containerColor = CinemaPalette.Surface,
                                        tonalElevation = 0.dp
                                    ) {
                                        NavigationBarItem(
                                            selected = selectedTab == 0,
                                            onClick = { selectedTab = 0 },
                                            colors = navColors,
                                            icon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                                            label = { Text("Загрузки", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                                        )
                                        NavigationBarItem(
                                            selected = selectedTab == 1,
                                            onClick = { selectedTab = 1 },
                                            colors = navColors,
                                            icon = { Icon(Icons.Rounded.Movie, contentDescription = null) },
                                            label = { Text("Кино", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                                        )
                                        NavigationBarItem(
                                            selected = selectedTab == 2,
                                            onClick = {
                                                selectedTab = 2
                                                viewModel.refreshSharedFiles()
                                            },
                                            colors = navColors,
                                            icon = {
                                                BadgedBox(
                                                    badge = {
                                                        if (state.sharedFiles.isNotEmpty()) {
                                                            Badge(containerColor = CinemaPalette.AccentBlue) {
                                                                Text("${state.sharedFiles.size}")
                                                            }
                                                        }
                                                    }
                                                ) {
                                                    Icon(Icons.Rounded.Folder, contentDescription = null)
                                                }
                                            },
                                            label = { Text("Файлы", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                                        )
                                        NavigationBarItem(
                                            selected = selectedTab == 3,
                                            onClick = { selectedTab = 3 },
                                            colors = navColors,
                                            icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                                            label = { Text("Сервер", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                                        )
                                    }
                                }
                            }
                        ) { innerPadding ->
                            Box(modifier = Modifier.padding(innerPadding)) {
                                when (selectedTab) {
                                    0 -> DownloadsScreen(
                                        state = state,
                                        viewModel = viewModel,
                                        onOpenDetail = { selectedDetail = it }
                                    )
                                    1 -> TrackerSearchScreen(state = state, viewModel = viewModel)
                                    2 -> LocalFilesScreen(state = state, viewModel = viewModel)
                                    3 -> ServerSettingsScreen(state = state, viewModel = viewModel)
                                }
                            }
                        }
                    }
                }

                if (state.showAddMagnetSheet) {
                    AddMagnetSheet(
                        initialMagnet = state.pendingMagnetForSheet,
                        viewModel = viewModel,
                        onDismiss = { viewModel.closeAddSheet() }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.checkClipboardForMagnet()
        viewModel.refreshSharedFiles()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.data?.toString() ?: return
        if (data.lowercase().startsWith("magnet:")) {
            viewModel.openAddSheet(data)
        }
    }
}
