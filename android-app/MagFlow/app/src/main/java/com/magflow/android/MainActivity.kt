package com.magflow.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import com.magflow.android.model.TorrentSummary
import com.magflow.android.ui.screens.AddMagnetSheet
import com.magflow.android.ui.screens.CinemaPlayerScreen
import com.magflow.android.ui.screens.DownloadsScreen
import com.magflow.android.ui.screens.LocalFilesScreen
import com.magflow.android.ui.screens.ServerSettingsScreen
import com.magflow.android.ui.screens.TorrentDetailScreen
import com.magflow.android.ui.screens.TrackerSearchScreen
import com.magflow.android.ui.theme.MagFlowTheme
import com.magflow.android.viewmodel.TorrentViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: TorrentViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                        CinemaPlayerScreen(
                            request = state.activeCinemaRequest!!,
                            onLoadSavedPosition = { id -> viewModel.loadPlaybackPosition(id) },
                            onSavePosition = { id, pos -> viewModel.savePlaybackPosition(id, pos) },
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
                        Scaffold(
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            bottomBar = {
                                NavigationBar {
                                    NavigationBarItem(
                                        selected = selectedTab == 0,
                                        onClick = { selectedTab = 0 },
                                        icon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                                        label = { Text("Загрузки") }
                                    )
                                    NavigationBarItem(
                                        selected = selectedTab == 1,
                                        onClick = { selectedTab = 1 },
                                        icon = { Icon(Icons.Rounded.Movie, contentDescription = null) },
                                        label = { Text("Кино") }
                                    )
                                    NavigationBarItem(
                                        selected = selectedTab == 2,
                                        onClick = {
                                            selectedTab = 2
                                            viewModel.refreshSharedFiles()
                                        },
                                        icon = {
                                            BadgedBox(
                                                badge = {
                                                    if (state.sharedFiles.isNotEmpty()) {
                                                        Badge { Text("${state.sharedFiles.size}") }
                                                    }
                                                }
                                            ) {
                                                Icon(Icons.Rounded.Folder, contentDescription = null)
                                            }
                                        },
                                        label = { Text("Файлы") }
                                    )
                                    NavigationBarItem(
                                        selected = selectedTab == 3,
                                        onClick = { selectedTab = 3 },
                                        icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                                        label = { Text("Сервер") }
                                    )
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
