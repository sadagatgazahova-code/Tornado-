package com.magflow.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magflow.android.model.StreamSpeedTier
import com.magflow.android.model.TrackerJsonParser
import com.magflow.android.model.TrackerPresets
import com.magflow.android.model.TrackerSearchResult
import com.magflow.android.model.TrackerSource
import com.magflow.android.ui.theme.CinemaPalette
import com.magflow.android.viewmodel.MagFlowUiState
import com.magflow.android.viewmodel.TorrentViewModel
import kotlin.math.abs

private val YouTubeAccentRed = Color(0xFFFF0033)
private val SampleMovieQueries = listOf("Интерстеллар", "Дюна", "Матрица", "Оппенгеймер")

private data class CinemaFeedCategory(
    val label: String,
    val query: String
)

private val YouTubeCinemaCategories = listOf(
    CinemaFeedCategory("В тренде", "2025 1080p"),
    CinemaFeedCategory("Новинки", "2024 WEB-DL"),
    CinemaFeedCategory("Боевики", "Боевик 1080p"),
    CinemaFeedCategory("Фантастика", "Фантастика 1080p"),
    CinemaFeedCategory("Комедии", "Комедия 1080p"),
    CinemaFeedCategory("Аниме", "Аниме 1080p"),
    CinemaFeedCategory("Сериалы", "Сезон 1080p"),
    CinemaFeedCategory("Мультфильмы", "Мультфильм 1080p"),
    CinemaFeedCategory("4K UHD", "2160p HDR")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerSearchScreen(
    state: MagFlowUiState,
    viewModel: TorrentViewModel
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current

    var query by remember { mutableStateOf(state.lastSearchQuery) }
    var activeCategory by remember { mutableStateOf("В тренде") }
    var qualityFilter by remember { mutableStateOf("Быстрый") }
    var sortBy by remember { mutableStateOf("Быстрый старт") }
    var showSortMenu by remember { mutableStateOf(false) }
    var showJsonSheet by remember { mutableStateOf(false) }
    var showSourcesSheet by remember { mutableStateOf(false) }
    var showErrorsDialog by remember { mutableStateOf(false) }

    val enabledCount = state.trackerSources.count { it.enabled }

    // Auto-populate YouTube-style Home Feed on first open so users immediately see fast streamable movies
    LaunchedEffect(enabledCount) {
        if (state.searchResults.isEmpty() && state.lastSearchQuery.isBlank() && !state.isSearchingTrackers && enabledCount > 0) {
            activeCategory = YouTubeCinemaCategories.first().label
            viewModel.searchTrackers(YouTubeCinemaCategories.first().query)
        }
    }

    val failedStatuses = remember(state.searchSourceStatuses) {
        state.searchSourceStatuses.filter { it.error != null }
    }
    val okStatuses = remember(state.searchSourceStatuses) {
        state.searchSourceStatuses.filter { it.error == null && it.count > 0 }
    }

    val filteredResults = remember(state.searchResults, qualityFilter, sortBy) {
        val base = when (qualityFilter) {
            "Быстрый" -> {
                val fast = state.searchResults.filter {
                    it.streamSpeedTier == StreamSpeedTier.INSTANT || it.streamSpeedTier == StreamSpeedTier.OPTIMAL
                }
                fast.ifEmpty { state.searchResults }
            }
            "4K" -> state.searchResults.filter { r ->
                r.badges.any { it == "4K" || it == "8K" } || r.title.contains("2160", true)
            }
            "1440p" -> state.searchResults.filter { r ->
                r.badges.any { it == "1440p" } || r.title.contains("1440", true) || r.title.contains("2K", true)
            }
            "1080p" -> state.searchResults.filter { r ->
                r.badges.any { it == "1080p" } || r.title.contains("1080", true)
            }
            "720p" -> state.searchResults.filter { r ->
                r.badges.any { it == "720p" } || r.title.contains("720", true)
            }
            "480p" -> state.searchResults.filter { r ->
                r.badges.any { it == "480p" || it == "360p" } || r.title.contains("480", true) || r.title.contains("DVDRip", true)
            }
            "HDR" -> state.searchResults.filter { r ->
                r.badges.any { it == "HDR" || it == "DV" }
            }
            "HEVC" -> state.searchResults.filter { r ->
                r.badges.any { it == "HEVC" || it == "AV1" } || r.title.contains("HEVC", true) || r.title.contains("x265", true)
            }
            else -> state.searchResults
        }
        when (sortBy) {
            "Быстрый старт" -> base.sortedByDescending { it.streamabilityScore() }
            "Размер ↓" -> base.sortedByDescending { it.sizeBytes }
            "Размер ↑" -> base.sortedBy { if (it.sizeBytes == 0L) Long.MAX_VALUE else it.sizeBytes }
            else -> base.sortedByDescending { it.seeders }
        }
    }

    fun triggerSearch(text: String, fromCategory: String? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (fromCategory != null) {
            activeCategory = fromCategory
            query = ""
        } else {
            activeCategory = ""
            query = clean
        }
        keyboard?.hide()
        viewModel.searchTrackers(clean)
    }

    Scaffold(
        containerColor = CinemaPalette.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = CinemaPalette.Background,
                    titleContentColor = CinemaPalette.TextPrimary,
                    actionIconContentColor = CinemaPalette.TextSecondary
                ),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 32.dp, height = 23.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(YouTubeAccentRed),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "КиноTube",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = CinemaPalette.TextPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Онлайн-поток • $enabledCount трек.",
                                style = MaterialTheme.typography.labelSmall,
                                color = CinemaPalette.TextSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                },
                actions = {
                    Surface(
                        onClick = { showJsonSheet = true },
                        shape = RoundedCornerShape(10.dp),
                        color = CinemaPalette.SurfaceElevated,
                        border = BorderStroke(1.dp, CinemaPalette.Border),
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Code,
                                contentDescription = null,
                                tint = CinemaPalette.AccentBlue,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "JSON",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = CinemaPalette.TextPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    IconButton(onClick = { showSourcesSheet = true }) {
                        Icon(
                            Icons.Rounded.Tune,
                            contentDescription = "Настройка трекеров",
                            tint = CinemaPalette.TextSecondary
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(CinemaPalette.Background)
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Sleek Search Field
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            "Название фильма, сериала или аниме...",
                            color = CinemaPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = CinemaPalette.Surface,
                        unfocusedContainerColor = CinemaPalette.Surface,
                        focusedBorderColor = CinemaPalette.AccentBlue,
                        unfocusedBorderColor = CinemaPalette.Border,
                        focusedTextColor = CinemaPalette.TextPrimary,
                        unfocusedTextColor = CinemaPalette.TextPrimary,
                        cursorColor = CinemaPalette.AccentBlue
                    ),
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = null,
                            tint = CinemaPalette.TextSecondary
                        )
                    },
                    trailingIcon = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 6.dp)
                        ) {
                            if (query.isNotEmpty()) {
                                IconButton(
                                    onClick = { query = "" },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Clear,
                                        contentDescription = "Очистить",
                                        tint = CinemaPalette.TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(2.dp))
                            val canSearch = query.isNotBlank() && !state.isSearchingTrackers
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (canSearch) CinemaPalette.AccentBlue
                                        else CinemaPalette.SurfaceElevated
                                    )
                                    .clickable(enabled = canSearch) { triggerSearch(query) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Rounded.Search,
                                    contentDescription = "Искать",
                                    tint = if (canSearch) Color.White else CinemaPalette.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { triggerSearch(query) }),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 1.5 YouTube Home Feed Category Chips (1-tap live movie discovery)
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    YouTubeCinemaCategories.forEach { cat ->
                        val selected = activeCategory == cat.label
                        Surface(
                            onClick = { triggerSearch(cat.query, fromCategory = cat.label) },
                            shape = RoundedCornerShape(9.dp),
                            color = if (selected) Color.White else CinemaPalette.SurfaceElevated,
                            border = BorderStroke(
                                1.dp,
                                if (selected) Color.White else CinemaPalette.Border
                            )
                        ) {
                            Text(
                                text = cat.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) Color(0xFF0A0C10) else CinemaPalette.TextPrimary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }

            // 2. Single-Row Quality Filters + Compact Sort Dropdown (zero right-edge clipping)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf("Быстрый", "Все", "1080p", "720p", "4K", "1440p", "480p", "HDR", "HEVC").forEach { tag ->
                            val selected = qualityFilter == tag
                            Surface(
                                onClick = { qualityFilter = tag },
                                shape = RoundedCornerShape(9.dp),
                                color = if (selected) YouTubeAccentRed else CinemaPalette.Surface,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) YouTubeAccentRed else CinemaPalette.Border
                                )
                            ) {
                                Text(
                                    text = tag,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) Color.White else CinemaPalette.TextSecondary,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    Box {
                        Surface(
                            onClick = { showSortMenu = true },
                            shape = RoundedCornerShape(9.dp),
                            color = CinemaPalette.SurfaceElevated,
                            border = BorderStroke(1.dp, CinemaPalette.Border)
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (sortBy == "Быстрый старт") "Быстро" else sortBy,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = CinemaPalette.TextPrimary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Icon(
                                    Icons.Rounded.ArrowDropDown,
                                    contentDescription = "Сортировка",
                                    tint = CinemaPalette.TextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false },
                            containerColor = CinemaPalette.SurfaceElevated
                        ) {
                            listOf("Быстрый старт", "Сиды", "Размер ↑", "Размер ↓").forEach { mode ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = mode,
                                            color = if (sortBy == mode) YouTubeAccentRed else CinemaPalette.TextPrimary,
                                            fontWeight = if (sortBy == mode) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    },
                                    onClick = {
                                        sortBy = mode
                                        showSortMenu = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 3. Quiet Compact Result Summary (no loud red error pill wall)
            if (state.searchSourceStatuses.isNotEmpty() && !state.isSearchingTrackers) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val summaryText = if (okStatuses.isNotEmpty()) {
                            "Найдено ${filteredResults.size} • " + okStatuses.joinToString(", ") { it.sourceName }
                        } else {
                            "Найдено ${filteredResults.size} раздач"
                        }
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.labelSmall,
                            color = CinemaPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (failedStatuses.isNotEmpty()) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                onClick = { showErrorsDialog = true },
                                shape = RoundedCornerShape(8.dp),
                                color = CinemaPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, CinemaPalette.Border)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Info,
                                        contentDescription = null,
                                        tint = CinemaPalette.AccentAmber,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "${failedStatuses.size} недост.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CinemaPalette.TextSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. Instant Watch Preparing Banner
            if (state.preparingInstantWatchTitle != null) {
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = CinemaPalette.AccentBlueSoft),
                        border = BorderStroke(1.dp, CinemaPalette.AccentBlue.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp,
                                color = CinemaPalette.AccentBlue
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Запускаем кинотеатр...",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = CinemaPalette.TextPrimary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    state.preparingInstantWatchTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CinemaPalette.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // 5. Loading / Empty / Results
            if (state.isSearchingTrackers) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 56.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = CinemaPalette.AccentBlue,
                                strokeWidth = 3.dp
                            )
                            Text(
                                "Ищем по трекерам ($enabledCount)...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CinemaPalette.TextSecondary
                            )
                        }
                    }
                }
            } else if (filteredResults.isEmpty()) {
                item {
                    EmptyTrackersCard(
                        lastQuery = state.lastSearchQuery,
                        enabledCount = enabledCount,
                        hasAllFailed = failedStatuses.size == state.searchSourceStatuses.size && failedStatuses.isNotEmpty(),
                        onPickSample = { sample -> triggerSearch(sample) },
                        onOpenJson = { showJsonSheet = true },
                        onOpenSources = { showSourcesSheet = true }
                    )
                }
            } else {
                items(filteredResults, key = { it.id }) { item ->
                    TrackerResultCard(
                        item = item,
                        onWatchNow = { viewModel.instantWatchFromTracker(item) },
                        onAddOnly = {
                            viewModel.addMagnet(item.magnetUri, sequential = true, autoPull = false) { err ->
                                if (err != null) viewModel.showMessage(err)
                            }
                        }
                    )
                }
            }
        }
    }

    // Paste JSON & Go Modal Sheet
    if (showJsonSheet) {
        JsonTrackerImportSheet(
            context = context,
            currentSources = state.trackerSources,
            onImportJson = { rawJson, replaceExisting, onError ->
                viewModel.importTrackersFromJson(rawJson, replaceExisting) { err ->
                    if (err == null) showJsonSheet = false else onError(err)
                }
            },
            onImportUrl = { url, replaceExisting, onError ->
                viewModel.importTrackersFromUrl(url, replaceExisting) { err ->
                    if (err == null) showJsonSheet = false else onError(err)
                }
            },
            onDismiss = { showJsonSheet = false }
        )
    }

    // Quiet Source Error Details Dialog (opened only on user tap)
    if (showErrorsDialog && failedStatuses.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showErrorsDialog = false },
            containerColor = CinemaPalette.Surface,
            title = {
                Text(
                    "Недоступные трекеры",
                    color = CinemaPalette.TextPrimary,
                    style = MaterialTheme.typography.titleMedium
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    failedStatuses.forEach { st ->
                        Column {
                            Text(
                                st.sourceName,
                                color = CinemaPalette.TextPrimary,
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                st.error ?: "Таймаут или блокировка сети",
                                color = CinemaPalette.TextSecondary,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showErrorsDialog = false
                    showSourcesSheet = true
                }) {
                    Text("Настроить", color = CinemaPalette.AccentBlue)
                }
            },
            dismissButton = {
                TextButton(onClick = { showErrorsDialog = false }) {
                    Text("Закрыть", color = CinemaPalette.TextSecondary)
                }
            }
        )
    }

    // Manage Installed Trackers Sheet
    if (showSourcesSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSourcesSheet = false },
            containerColor = CinemaPalette.Surface,
            contentColor = CinemaPalette.TextPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Подключённые трекеры",
                        style = MaterialTheme.typography.titleMedium,
                        color = CinemaPalette.TextPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Row {
                        IconButton(onClick = {
                            val exported = TrackerPresets.exportToJson(state.trackerSources)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("MagFlow Trackers JSON", exported))
                            viewModel.showMessage("JSON трекеров скопирован в буфер")
                        }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Экспорт JSON", tint = CinemaPalette.TextSecondary)
                        }
                        IconButton(onClick = { viewModel.resetDefaultTrackers() }) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = "Сбросить", tint = CinemaPalette.TextSecondary)
                        }
                    }
                }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 28.dp),
                    modifier = Modifier.height(380.dp)
                ) {
                    items(state.trackerSources, key = { it.id }) { src ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = CinemaPalette.SurfaceElevated),
                            border = BorderStroke(1.dp, CinemaPalette.Border)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            src.name,
                                            fontWeight = FontWeight.SemiBold,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = CinemaPalette.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = CinemaPalette.AccentBlue.copy(alpha = 0.16f)
                                        ) {
                                            Text(
                                                src.badge,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = CinemaPalette.AccentBlue,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        "${src.kind.displayName} • ${src.url}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CinemaPalette.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = src.enabled,
                                    onCheckedChange = { viewModel.toggleTrackerSource(src.id, it) }
                                )
                                IconButton(onClick = { viewModel.deleteTrackerSource(src.id) }) {
                                    Icon(
                                        Icons.Rounded.Delete,
                                        contentDescription = "Удалить",
                                        tint = CinemaPalette.TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyTrackersCard(
    lastQuery: String,
    enabledCount: Int,
    hasAllFailed: Boolean,
    onPickSample: (String) -> Unit,
    onOpenJson: () -> Unit,
    onOpenSources: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = CinemaPalette.Surface),
        border = BorderStroke(1.dp, CinemaPalette.Border)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(CinemaPalette.AccentBlue.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = CinemaPalette.AccentBlue,
                    modifier = Modifier.size(28.dp)
                )
            }

            Text(
                text = when {
                    lastQuery.isBlank() -> "Поиск кино по трекерам"
                    hasAllFailed -> "Трекеры не ответили"
                    else -> "Ничего не найдено по «$lastQuery»"
                },
                style = MaterialTheme.typography.titleMedium,
                color = CinemaPalette.TextPrimary,
                textAlign = TextAlign.Center
            )

            Text(
                text = when {
                    hasAllFailed -> "Проверьте сеть/VPN или подключите другой JSON-источник трекеров."
                    else -> "RuTracker, Rutor, NNM-Club, Kinozal и свои JSON — запускайте видео сразу в плеере без загрузки на сервер."
                },
                style = MaterialTheme.typography.bodySmall,
                color = CinemaPalette.TextSecondary,
                textAlign = TextAlign.Center
            )

            // Quick 1-tap sample searches (2x2 clean grid so nothing overflows)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SampleMovieQueries.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        pair.forEach { sample ->
                            Surface(
                                onClick = { onPickSample(sample) },
                                shape = RoundedCornerShape(10.dp),
                                color = CinemaPalette.SurfaceElevated,
                                border = BorderStroke(1.dp, CinemaPalette.Border),
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = CinemaPalette.TextSecondary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = sample,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = CinemaPalette.TextPrimary,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = CinemaPalette.Border.copy(alpha = 0.7f),
                modifier = Modifier.padding(vertical = 2.dp)
            )

            // Balanced 50/50 Action Row — strictly single-line, fixed 46.dp height
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onOpenJson,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CinemaPalette.AccentBlue,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                ) {
                    Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Вставить JSON",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = onOpenSources,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CinemaPalette.Border),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = CinemaPalette.SurfaceElevated,
                        contentColor = CinemaPalette.TextPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                ) {
                    Icon(
                        Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = CinemaPalette.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Трекеры ($enabledCount)",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackerResultCard(
    item: TrackerSearchResult,
    onWatchNow: () -> Unit,
    onAddOnly: () -> Unit
) {
    val speedTier = item.streamSpeedTier
    val tierColor = when (speedTier) {
        StreamSpeedTier.INSTANT -> CinemaPalette.AccentEmerald
        StreamSpeedTier.OPTIMAL -> CinemaPalette.AccentBlue
        StreamSpeedTier.HEAVY -> CinemaPalette.AccentAmber
        StreamSpeedTier.LOW_SEEDS -> CinemaPalette.TextSecondary
    }
    val primaryRes = item.badges.firstOrNull { it in setOf("8K", "4K", "1440p", "1080p", "720p", "480p", "360p") } ?: "HD"
    val bitrateText = if (item.estimatedBitrateMbps >= 0.4) {
        "~%.1f Мбит/с".format(item.estimatedBitrateMbps)
    } else ""

    // Deterministic atmospheric cinema palette per movie title for the 16:9 YouTube thumbnail
    val paletteIndex = abs(item.title.hashCode()) % 5
    val thumbColors = when (paletteIndex) {
        0 -> listOf(Color(0xFF1A1F2E), Color(0xFF2B1321), Color(0xFF0E1118))
        1 -> listOf(Color(0xFF122334), Color(0xFF161D2E), Color(0xFF0C1018))
        2 -> listOf(Color(0xFF23182E), Color(0xFF161926), Color(0xFF0C0F16))
        3 -> listOf(Color(0xFF132620), Color(0xFF131B26), Color(0xFF0B0E14))
        else -> listOf(Color(0xFF281D14), Color(0xFF191622), Color(0xFF0C0E14))
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CinemaPalette.Surface),
        border = BorderStroke(1.dp, CinemaPalette.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 16:9 YouTube-style Interactive Cinema Thumbnail (1 tap opens Watch Page)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Brush.linearGradient(thumbColors))
                    .clickable(onClick = onWatchNow)
            ) {
                // Subtle cinematic vignette & play button
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.15f), Color.Transparent, Color.Black.copy(alpha = 0.72f))
                            )
                        )
                )

                // Top-left Speed Tier Pill (Instant Start vs Heavy Stream)
                Surface(
                    shape = RoundedCornerShape(7.dp),
                    color = Color.Black.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, tierColor.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (speedTier == StreamSpeedTier.INSTANT) {
                            Icon(
                                Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = CinemaPalette.AccentEmerald,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Text(
                            text = if (bitrateText.isNotEmpty()) "${speedTier.label} • $bitrateText" else speedTier.label,
                            color = tierColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                // Top-right Resolution Pill
                Surface(
                    shape = RoundedCornerShape(7.dp),
                    color = if (primaryRes == "4K" || primaryRes == "8K") CinemaPalette.AccentAmber.copy(alpha = 0.9f)
                    else Color.Black.copy(alpha = 0.72f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                ) {
                    Text(
                        text = primaryRes,
                        color = if (primaryRes == "4K" || primaryRes == "8K") Color.Black else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                // Center YouTube Play Button
                Surface(
                    shape = CircleShape,
                    color = YouTubeAccentRed.copy(alpha = 0.92f),
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(54.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = "Смотреть",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }

                // Bottom-left extra badges (HDR, HEVC, Дубляж)
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    item.badges.filterNot { it == primaryRes }.take(3).forEach { b ->
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = Color.Black.copy(alpha = 0.68f)
                        ) {
                            Text(
                                text = b,
                                color = Color.White.copy(alpha = 0.9f),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                // Bottom-right YouTube Duration/Size Stamp
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.82f),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp)
                ) {
                    Text(
                        text = item.formattedSize,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
            }

            // YouTube Video Meta Row (Channel Avatar + Title + Seeders/Tracker + Relay Action)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onWatchNow)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Tracker Channel Avatar
                Surface(
                    shape = CircleShape,
                    color = CinemaPalette.SurfaceElevated,
                    border = BorderStroke(1.dp, CinemaPalette.Border),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = item.trackerName.take(2).uppercase(),
                            color = CinemaPalette.AccentBlue,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = CinemaPalette.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = item.trackerName,
                            style = MaterialTheme.typography.labelSmall,
                            color = CinemaPalette.TextSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text("•", color = CinemaPalette.TextSecondary, fontSize = 11.sp)
                        Icon(
                            Icons.Rounded.ArrowUpward,
                            contentDescription = null,
                            tint = CinemaPalette.AccentEmerald,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "${item.seeders} сид.",
                            style = MaterialTheme.typography.labelSmall,
                            color = CinemaPalette.AccentEmerald,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                        if (item.leechers > 0) {
                            Text(
                                text = "• ${item.leechers} пир.",
                                style = MaterialTheme.typography.labelSmall,
                                color = CinemaPalette.TextSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // Compact "Add to Relay" icon button (doesn't clutter the YouTube look)
                Surface(
                    onClick = onAddOnly,
                    shape = RoundedCornerShape(10.dp),
                    color = CinemaPalette.SurfaceElevated,
                    border = BorderStroke(1.dp, CinemaPalette.Border),
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Download,
                            contentDescription = "В релей",
                            tint = CinemaPalette.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JsonTrackerImportSheet(
    context: Context,
    currentSources: List<TrackerSource>,
    onImportJson: (raw: String, replace: Boolean, onError: (String) -> Unit) -> Unit,
    onImportUrl: (url: String, replace: Boolean, onError: (String) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    var inputText by remember { mutableStateOf("") }
    var replaceMode by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val trimmedInput = inputText.trim()
    val isRemoteUrl = trimmedInput.startsWith("http://") || trimmedInput.startsWith("https://")
    val livePreview = remember(trimmedInput) {
        if (trimmedInput.isEmpty() || isRemoteUrl) null
        else TrackerJsonParser.parseFlexibleJson(trimmedInput).getOrNull()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = CinemaPalette.Surface,
        contentColor = CinemaPalette.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "Вставить JSON трекеров",
                style = MaterialTheme.typography.titleLarge,
                color = CinemaPalette.TextPrimary
            )
            Text(
                "Вставьте JSON (JacRed, Jackett/Prowlarr, Rutor/RuTracker, массив или свой API) или ссылку https://.../trackers.json.",
                style = MaterialTheme.typography.bodySmall,
                color = CinemaPalette.TextSecondary
            )

            // 1-Tap Ready Templates
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TrackerPresets.templates.forEach { (title, snippet) ->
                    Surface(
                        onClick = {
                            inputText = snippet
                            errorMsg = null
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = CinemaPalette.SurfaceElevated,
                        border = BorderStroke(1.dp, CinemaPalette.Border)
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelSmall,
                            color = CinemaPalette.TextPrimary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            OutlinedTextField(
                value = inputText,
                onValueChange = {
                    inputText = it
                    errorMsg = null
                },
                placeholder = {
                    Text(
                        """{"host":"https://jr.maxvol.pro","trackers":["rutracker","rutor","nnmclub"]}""",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = CinemaPalette.TextSecondary.copy(alpha = 0.7f)
                    )
                },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = CinemaPalette.Background,
                    unfocusedContainerColor = CinemaPalette.Background,
                    focusedBorderColor = CinemaPalette.AccentBlue,
                    unfocusedBorderColor = CinemaPalette.Border,
                    focusedTextColor = CinemaPalette.TextPrimary,
                    unfocusedTextColor = CinemaPalette.TextPrimary
                ),
                minLines = 5,
                maxLines = 9,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            // Live JSON Recognition Preview
            if (isRemoteUrl) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = CinemaPalette.AccentBlue,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        "Будет загружен удалённый JSON по ссылке",
                        style = MaterialTheme.typography.labelSmall,
                        color = CinemaPalette.AccentBlue
                    )
                }
            } else if (!livePreview.isNullOrEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = CinemaPalette.AccentEmerald,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        "Распознано трекеров: ${livePreview.size} (${livePreview.take(3).joinToString { it.name }})",
                        style = MaterialTheme.typography.labelSmall,
                        color = CinemaPalette.AccentEmerald,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (clip.isNotBlank()) {
                            inputText = clip
                            errorMsg = null
                        }
                    }) {
                        Icon(Icons.Rounded.ContentPaste, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Вставить", maxLines = 1, softWrap = false)
                    }

                    TextButton(onClick = {
                        inputText = TrackerPresets.exportToJson(currentSources)
                        errorMsg = null
                    }) {
                        Text("Текущий JSON", maxLines = 1, softWrap = false)
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Заменить",
                        style = MaterialTheme.typography.labelMedium,
                        color = CinemaPalette.TextSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Spacer(Modifier.width(6.dp))
                    Switch(checked = replaceMode, onCheckedChange = { replaceMode = it })
                }
            }

            if (errorMsg != null) {
                Text(
                    errorMsg.orEmpty(),
                    color = CinemaPalette.Danger,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Button(
                onClick = {
                    if (isRemoteUrl) {
                        onImportUrl(trimmedInput, replaceMode) { errorMsg = it }
                    } else {
                        onImportJson(trimmedInput, replaceMode) { errorMsg = it }
                    }
                },
                enabled = trimmedInput.isNotEmpty(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CinemaPalette.AccentBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    "Применить JSON и перейти к поиску",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}
