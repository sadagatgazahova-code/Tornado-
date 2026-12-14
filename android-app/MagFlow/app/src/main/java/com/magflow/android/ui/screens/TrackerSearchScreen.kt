package com.magflow.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowUpward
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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import com.magflow.android.viewmodel.MagFlowUiState
import com.magflow.android.viewmodel.TorrentViewModel

private val SampleMovieQueries = listOf("Магическая битва", "Атака титанов", "Интерстеллар", "Дюна", "Наруто")

private data class CatalogCategory(
    val label: String,
    val query: String
)

private val CatalogCategories = listOf(
    CatalogCategory("Популярное", "2025"),
    CatalogCategory("Аниме", "Аниме"),
    CatalogCategory("AniLiberty", "AniLibria"),
    CatalogCategory("Сериалы", "Сезон"),
    CatalogCategory("Новинки", "2024"),
    CatalogCategory("Боевики", "Боевик"),
    CatalogCategory("Фантастика", "Фантастика"),
    CatalogCategory("Комедии", "Комедия"),
    CatalogCategory("Мультфильмы", "Мультфильм"),
    CatalogCategory("4K UHD", "2160p")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerSearchScreen(
    state: MagFlowUiState,
    viewModel: TorrentViewModel
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val colorScheme = MaterialTheme.colorScheme

    var query by remember { mutableStateOf(state.lastSearchQuery) }
    var activeCategory by remember { mutableStateOf("Популярное") }
    var qualityFilter by remember { mutableStateOf("Быстрые") }
    var sortBy by remember { mutableStateOf("Быстрый старт") }
    var showSortMenu by remember { mutableStateOf(false) }
    var showJsonSheet by remember { mutableStateOf(false) }
    var showSourcesSheet by remember { mutableStateOf(false) }
    var showErrorsDialog by remember { mutableStateOf(false) }

    val enabledCount = state.trackerSources.count { it.enabled }

    LaunchedEffect(enabledCount) {
        if (state.searchResults.isEmpty() && state.lastSearchQuery.isBlank() && !state.isSearchingTrackers && enabledCount > 0) {
            activeCategory = CatalogCategories.first().label
            viewModel.searchTrackers(CatalogCategories.first().query)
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
            "Быстрые" -> {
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
        containerColor = colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colorScheme.background,
                    titleContentColor = colorScheme.onSurface,
                    actionIconContentColor = colorScheme.onSurfaceVariant
                ),
                title = {
                    Column {
                        Text(
                            text = "Каталог",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "$enabledCount источн.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { showJsonSheet = true }) {
                        Icon(
                            Icons.Rounded.Code,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("JSON", maxLines = 1, softWrap = false)
                    }
                    IconButton(onClick = { showSourcesSheet = true }) {
                        Icon(
                            Icons.Rounded.Tune,
                            contentDescription = "Настройка трекеров"
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(colorScheme.background)
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Material 3 Pill Search Bar
            item {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = {
                            Text(
                                "Поиск фильмов и сериалов",
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                            focusedTextColor = colorScheme.onSurface,
                            unfocusedTextColor = colorScheme.onSurface,
                            cursorColor = colorScheme.primary
                        ),
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Search,
                                contentDescription = null,
                                tint = colorScheme.onSurfaceVariant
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
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Clear,
                                            contentDescription = "Очистить",
                                            tint = colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                if (query.isNotBlank() && !state.isSearchingTrackers) {
                                    FilledTonalIconButton(
                                        onClick = { triggerSearch(query) },
                                        modifier = Modifier.size(36.dp),
                                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                                            containerColor = colorScheme.primaryContainer,
                                            contentColor = colorScheme.onPrimaryContainer
                                        )
                                    ) {
                                        Icon(
                                            Icons.Rounded.Search,
                                            contentDescription = "Искать",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { triggerSearch(query) }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // 2. Category FilterChips (Material 3 tonal selection)
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CatalogCategories.forEach { cat ->
                        val selected = activeCategory == cat.label
                        FilterChip(
                            selected = selected,
                            onClick = { triggerSearch(cat.query, fromCategory = cat.label) },
                            label = {
                                Text(
                                    text = cat.label,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colorScheme.secondaryContainer,
                                selectedLabelColor = colorScheme.onSecondaryContainer
                            )
                        )
                    }
                }
            }

            // 3. Quality Filters & Sort Dropdown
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
                        listOf("Быстрые", "Все", "1080p", "720p", "4K", "HDR", "HEVC").forEach { tag ->
                            val selected = qualityFilter == tag
                            FilterChip(
                                selected = selected,
                                onClick = { qualityFilter = tag },
                                label = {
                                    Text(
                                        text = tag,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colorScheme.primaryContainer,
                                    selectedLabelColor = colorScheme.onPrimaryContainer
                                )
                            )
                        }
                    }

                    Box {
                        AssistChip(
                            onClick = { showSortMenu = true },
                            label = {
                                Text(
                                    text = if (sortBy == "Быстрый старт") "Быстрые" else sortBy,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    Icons.Rounded.ArrowDropDown,
                                    contentDescription = "Сортировка",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )

                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false }
                        ) {
                            listOf("Быстрый старт", "Сиды", "Размер ↑", "Размер ↓").forEach { mode ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = mode,
                                            color = if (sortBy == mode) colorScheme.primary else colorScheme.onSurface,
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

            // 4. Quiet Compact Result Summary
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
                            "Найдено ${filteredResults.size} · " + okStatuses.joinToString(", ") { it.sourceName }
                        } else {
                            "Найдено ${filteredResults.size} раздач"
                        }
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (failedStatuses.isNotEmpty()) {
                            TextButton(
                                onClick = { showErrorsDialog = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Info,
                                    contentDescription = null,
                                    tint = colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "${failedStatuses.size} недост.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }

            // 5. Stream Preparing Banner
            if (state.preparingInstantWatchTitle != null) {
                item {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = colorScheme.primaryContainer)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.5.dp,
                                color = colorScheme.onPrimaryContainer
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Подготовка потока",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colorScheme.onPrimaryContainer,
                                    maxLines = 1
                                )
                                Text(
                                    state.preparingInstantWatchTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // 6. Loading / Empty / Results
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
                                color = colorScheme.primary,
                                strokeWidth = 3.dp
                            )
                            Text(
                                "Поиск по трекерам ($enabledCount)...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colorScheme.onSurfaceVariant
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

            item { Spacer(Modifier.height(12.dp)) }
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

    // Quiet Source Error Details Dialog
    if (showErrorsDialog && failedStatuses.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showErrorsDialog = false },
            title = {
                Text(
                    "Недоступные трекеры",
                    style = MaterialTheme.typography.titleMedium
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    failedStatuses.forEach { st ->
                        Column {
                            Text(
                                st.sourceName,
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                st.error ?: "Таймаут или блокировка сети",
                                color = colorScheme.onSurfaceVariant,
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
                    Text("Настроить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showErrorsDialog = false }) {
                    Text("Закрыть")
                }
            }
        )
    }

    // Manage Installed Trackers Sheet
    if (showSourcesSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSourcesSheet = false },
            containerColor = colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Источники трекеров",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1
                    )
                    Row {
                        IconButton(onClick = {
                            val exported = TrackerPresets.exportToJson(state.trackerSources)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("MagFlow Trackers JSON", exported))
                            viewModel.showMessage("JSON трекеров скопирован в буфер")
                        }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Экспорт JSON")
                        }
                        IconButton(onClick = { viewModel.resetDefaultTrackers() }) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = "Сбросить")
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
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainer)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${src.name} · ${src.badge}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${src.kind.displayName} · ${src.url}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colorScheme.onSurfaceVariant,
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
                                        tint = colorScheme.onSurfaceVariant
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
    val colorScheme = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(26.dp)
                )
            }

            Text(
                text = when {
                    lastQuery.isBlank() -> "Поиск по трекерам"
                    hasAllFailed -> "Источники не ответили"
                    else -> "Ничего не найдено по «$lastQuery»"
                },
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )

            Text(
                text = when {
                    hasAllFailed -> "Проверьте сеть или подключите другой JSON-источник трекеров."
                    else -> "RuTracker, Rutor, NNM-Club, Kinozal и ваши JSON-источники."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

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
                                shape = RoundedCornerShape(14.dp),
                                color = colorScheme.surfaceContainerHigh,
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = sample,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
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
                color = colorScheme.outlineVariant.copy(alpha = 0.5f),
                modifier = Modifier.padding(vertical = 2.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = onOpenJson,
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Вставить JSON",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = onOpenSources,
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Трекеры ($enabledCount)",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Clean Material 3 Tonal Media Card:
 * - Zero fake 16:9 YouTube thumbnail boxes, zero oversized Play buttons, zero lightning bolts.
 * - Unboxed typographic kicker line + crisp title + quiet metadata + understated M3 actions.
 */
@Composable
private fun TrackerResultCard(
    item: TrackerSearchResult,
    onWatchNow: () -> Unit,
    onAddOnly: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val speedTier = item.streamSpeedTier
    val tierColor = when (speedTier) {
        StreamSpeedTier.INSTANT -> colorScheme.tertiary
        StreamSpeedTier.OPTIMAL -> colorScheme.primary
        StreamSpeedTier.HEAVY -> colorScheme.onSurfaceVariant
        StreamSpeedTier.LOW_SEEDS -> colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
    }

    val kicker = remember(item.id) {
        val parts = mutableListOf<String>()
        item.badges.take(3).forEach { parts.add(it) }
        if (item.trackerName.isNotBlank()) parts.add(item.trackerName)
        parts.joinToString(" · ")
    }

    val bitrateText = if (item.estimatedBitrateMbps >= 0.4) {
        "~%.1f Мбит/с".format(item.estimatedBitrateMbps)
    } else ""

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onWatchNow)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Line 1: Clean unboxed metadata kicker + calm speed tier indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = kicker.ifBlank { item.trackerName },
                    style = MaterialTheme.typography.labelMedium,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = speedTier.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = tierColor,
                    maxLines = 1,
                    softWrap = false
                )
            }

            // Line 2: Clear release title
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            // Line 3: Quiet tabular telemetry + understated M3 actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (bitrateText.isNotEmpty()) "${item.formattedSize} · $bitrateText" else item.formattedSize,
                        style = MaterialTheme.typography.labelMedium,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text("·", color = colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    Icon(
                        Icons.Rounded.ArrowUpward,
                        contentDescription = null,
                        tint = colorScheme.tertiary,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "${item.seeders}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colorScheme.tertiary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Spacer(Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilledTonalIconButton(
                        onClick = onAddOnly,
                        modifier = Modifier.size(36.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = colorScheme.surfaceContainerHigh,
                            contentColor = colorScheme.onSurfaceVariant
                        )
                    ) {
                        Icon(
                            Icons.Rounded.Download,
                            contentDescription = "В релей",
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    FilledTonalButton(
                        onClick = onWatchNow,
                        shape = RoundedCornerShape(18.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = colorScheme.primaryContainer,
                            contentColor = colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Смотреть",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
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
    val colorScheme = MaterialTheme.colorScheme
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
        containerColor = colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "Импорт JSON трекеров",
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                "Вставьте JSON (JacRed, Jackett/Prowlarr, Rutor/RuTracker, массив или свой API) или ссылку https://.../trackers.json.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TrackerPresets.templates.forEach { (title, snippet) ->
                    AssistChip(
                        onClick = {
                            inputText = snippet
                            errorMsg = null
                        },
                        label = { Text(title, maxLines = 1, softWrap = false) }
                    )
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
                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                },
                shape = RoundedCornerShape(16.dp),
                minLines = 5,
                maxLines = 9,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            if (isRemoteUrl) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        "Будет загружен удалённый JSON по ссылке",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.primary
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
                        tint = colorScheme.tertiary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        "Распознано трекеров: ${livePreview.size} (${livePreview.take(3).joinToString { it.name }})",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.tertiary,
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
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
                        color = colorScheme.onSurfaceVariant,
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
                    color = colorScheme.error,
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
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    "Применить JSON",
                    maxLines = 1,
                    softWrap = false
                )
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}
