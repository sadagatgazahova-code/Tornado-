package com.magflow.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magflow.android.model.TrackerPresets
import com.magflow.android.model.TrackerSearchResult
import com.magflow.android.viewmodel.MagFlowUiState
import com.magflow.android.viewmodel.TorrentViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerSearchScreen(
    state: MagFlowUiState,
    viewModel: TorrentViewModel
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current

    var query by remember { mutableStateOf(state.lastSearchQuery) }
    var qualityFilter by remember { mutableStateOf("Все") }
    var sortBy by remember { mutableStateOf("Сиды") }
    var showJsonSheet by remember { mutableStateOf(false) }
    var showSourcesSheet by remember { mutableStateOf(false) }

    val enabledCount = state.trackerSources.count { it.enabled }

    val filteredResults = remember(state.searchResults, qualityFilter, sortBy) {
        val base = when (qualityFilter) {
            "4K" -> state.searchResults.filter { r -> r.badges.any { it == "4K" } || r.title.contains("2160", true) }
            "1080p" -> state.searchResults.filter { r -> r.badges.any { it == "1080p" } || r.title.contains("1080", true) }
            "HDR" -> state.searchResults.filter { r -> r.badges.any { it == "HDR" || it == "DV" } }
            else -> state.searchResults
        }
        when (sortBy) {
            "Размер ↓" -> base.sortedByDescending { it.sizeBytes }
            "Размер ↑" -> base.sortedBy { if (it.sizeBytes == 0L) Long.MAX_VALUE else it.sizeBytes }
            else -> base.sortedByDescending { it.seeders }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Кино и Трекеры", fontWeight = FontWeight.Bold)
                        Text(
                            "Активно трекеров: $enabledCount из ${state.trackerSources.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    FilledTonalButton(
                        onClick = { showJsonSheet = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        Icon(Icons.Rounded.Code, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("JSON", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = { showSourcesSheet = true }) {
                        Icon(Icons.Rounded.Tune, contentDescription = "Настройка трекеров")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Search Input Card
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Название фильма, сериала или аниме...") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Rounded.Clear, contentDescription = "Очистить")
                                }
                            }
                            IconButton(
                                onClick = {
                                    keyboard?.hide()
                                    viewModel.searchTrackers(query)
                                },
                                enabled = query.isNotBlank() && !state.isSearchingTrackers
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Искать", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        viewModel.searchTrackers(query)
                    }),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Quick Filter & Sort Chips
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Все", "4K", "1080p", "HDR").forEach { tag ->
                        FilterChip(
                            selected = qualityFilter == tag,
                            onClick = { qualityFilter = tag },
                            label = { Text(tag) }
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    listOf("Сиды", "Размер ↓", "Размер ↑").forEach { mode ->
                        FilterChip(
                            selected = sortBy == mode,
                            onClick = { sortBy = mode },
                            label = { Text(mode) }
                        )
                    }
                }
            }

            // Per-tracker live status badges after search
            if (state.searchSourceStatuses.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        state.searchSourceStatuses.forEach { st ->
                            val isErr = st.error != null
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isErr) MaterialTheme.colorScheme.errorContainer
                                else MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    text = if (isErr) "${st.sourceName}: ошибка" else "${st.sourceName}: ${st.count}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isErr) MaterialTheme.colorScheme.onErrorContainer
                                    else MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Preparing instant watch indicator
            if (state.preparingInstantWatchTitle != null) {
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Запускаем кинотеатр...",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    state.preparingInstantWatchTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            if (state.isSearchingTrackers) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 44.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator()
                            Text("Ищем по трекерам ($enabledCount)...", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            } else if (filteredResults.isEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Movie,
                                null,
                                modifier = Modifier.size(44.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                if (state.lastSearchQuery.isBlank()) "RuTracker, Rutor, NNM-Club и свои JSON"
                                else "Ничего не найдено по «${state.lastSearchQuery}»",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "Введи название фильма или вставь свой JSON трекеров (JacRed, Jackett, Prowlarr, RuTracker/Rutor) — и сразу запускай видео в кинотеатре без скачивания на сервер.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { showJsonSheet = true }) {
                                    Icon(Icons.Rounded.Code, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Вставить JSON")
                                }
                                OutlinedButton(onClick = { showSourcesSheet = true }) {
                                    Text("Трекеры ($enabledCount)")
                                }
                            }
                        }
                    }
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

    // Manage Installed Trackers Sheet
    if (showSourcesSheet) {
        ModalBottomSheet(onDismissRequest = { showSourcesSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Подключённые трекеры", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
                            Icon(Icons.Rounded.RestartAlt, contentDescription = "Сбросить по умолчанию")
                        }
                    }
                }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.height(380.dp)
                ) {
                    items(state.trackerSources, key = { it.id }) { src ->
                        Card(shape = RoundedCornerShape(14.dp)) {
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
                                        Text(src.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer
                                        ) {
                                            Text(
                                                src.badge,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        "${src.kind.displayName} • ${src.url}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = src.enabled,
                                    onCheckedChange = { viewModel.toggleTrackerSource(src.id, it) }
                                )
                                IconButton(onClick = { viewModel.deleteTrackerSource(src.id) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Удалить", tint = MaterialTheme.colorScheme.error)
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
private fun TrackerResultCard(
    item: TrackerSearchResult,
    onWatchNow: () -> Unit,
    onAddOnly: () -> Unit
) {
    Card(shape = RoundedCornerShape(18.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )

            // Tracker + Quality Badges row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF2563EB).copy(alpha = 0.16f)
                ) {
                    Text(
                        item.trackerName,
                        color = Color(0xFF2563EB),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }

                item.badges.forEach { badge ->
                    val badgeColor = when (badge) {
                        "4K", "DV", "HDR" -> Color(0xFFD97706)
                        "1080p", "HEVC" -> Color(0xFF7C3AED)
                        else -> Color(0xFF475569)
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badgeColor.copy(alpha = 0.15f)
                    ) {
                        Text(
                            badge,
                            color = badgeColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            // Size & Seeders row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.formattedSize,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.ArrowUpward, null, tint = Color(0xFF16A34A), modifier = Modifier.size(14.dp))
                        Text(
                            "${item.seeders}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFF16A34A),
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (item.leechers > 0) {
                        Text(
                            "Пиры: ${item.leechers}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Watch Cinema / Add to Relay Actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onWatchNow,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1.25f)
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Смотреть", fontWeight = FontWeight.SemiBold)
                }

                FilledTonalButton(
                    onClick = onAddOnly,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.Download, null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("В релей")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JsonTrackerImportSheet(
    context: Context,
    currentSources: List<com.magflow.android.model.TrackerSource>,
    onImportJson: (raw: String, replace: Boolean, onError: (String) -> Unit) -> Unit,
    onImportUrl: (url: String, replace: Boolean, onError: (String) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    var inputText by remember { mutableStateOf("") }
    var replaceMode by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "Вставить JSON трекеров",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                "Вставь готовый JSON (один трекер, массив, JacRed, Jackett/Prowlarr, RuTracker/Rutor) или прямую ссылку https://.../trackers.json — и сразу ищи кино.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // 1-Tap Ready Templates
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
                        label = { Text(title, fontSize = 12.sp) }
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
                        """{"host":"https://jacred.xyz","trackers":["rutracker","rutor","nnmclub"]}""",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp
                    )
                },
                minLines = 6,
                maxLines = 10,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        Text("Вставить")
                    }

                    TextButton(onClick = {
                        inputText = TrackerPresets.exportToJson(currentSources)
                    }) {
                        Text("Текущий JSON")
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Заменить", style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.width(6.dp))
                    Switch(checked = replaceMode, onCheckedChange = { replaceMode = it })
                }
            }

            if (errorMsg != null) {
                Text(
                    errorMsg.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Button(
                onClick = {
                    val trimmed = inputText.trim()
                    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                        onImportUrl(trimmed, replaceMode) { errorMsg = it }
                    } else {
                        onImportJson(trimmed, replaceMode) { errorMsg = it }
                    }
                },
                enabled = inputText.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(Icons.Rounded.Add, null)
                Spacer(Modifier.width(6.dp))
                Text("Применить JSON и перейти к поиску", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}
