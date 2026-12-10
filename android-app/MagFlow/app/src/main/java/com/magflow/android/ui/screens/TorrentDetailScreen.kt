package com.magflow.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.magflow.android.model.Formatters
import com.magflow.android.model.LocalTransfer
import com.magflow.android.model.TorrentDetail
import com.magflow.android.model.TorrentFileInfo
import com.magflow.android.model.TorrentSummary
import com.magflow.android.model.TransferState
import com.magflow.android.viewmodel.MagFlowUiState
import com.magflow.android.viewmodel.TorrentViewModel
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TorrentDetailScreen(
    torrentId: String,
    initialSummary: TorrentSummary,
    state: MagFlowUiState,
    viewModel: TorrentViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var detail by remember { mutableStateOf<TorrentDetail?>(null) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showTrackersDialog by remember { mutableStateOf(false) }

    val liveSummary = state.torrents.firstOrNull { it.id == torrentId } ?: initialSummary

    LaunchedEffect(torrentId) {
        while (true) {
            detail = viewModel.fetchDetail(torrentId)
            delay(1500)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(liveSummary.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Назад")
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
            // Main Status & Quick Actions Card
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                liveSummary.statusTitleRu,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "RAM: ${Formatters.bytes(liveSummary.ramCacheUsedBytes)}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF16A34A)
                            )
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            MetricBox("Размер", Formatters.bytes(liveSummary.totalBytes))
                            MetricBox("Скорость", Formatters.speed(liveSummary.downloadBps))
                            MetricBox("Потоки", "${liveSummary.activeStreams}")
                            MetricBox("Пиры", "${liveSummary.activePeers}/${liveSummary.knownPeers}")
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { viewModel.togglePause(liveSummary) },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.weight(1f).height(42.dp)
                            ) {
                                Icon(if (liveSummary.status == "paused") Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (liveSummary.status == "paused") "Пуск" else "Пауза", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }

                            Button(
                                onClick = {
                                    val files = detail?.files ?: emptyList()
                                    if (files.isNotEmpty()) {
                                        viewModel.downloadSelectedFilesToPhone(torrentId, files)
                                    } else {
                                        viewModel.pullTorrentToPhone(torrentId)
                                    }
                                },
                                enabled = detail?.files?.isNotEmpty() == true,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.weight(1f).height(42.dp)
                            ) {
                                Icon(Icons.Rounded.Download, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Выбранные", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            FilledTonalButton(
                                onClick = { viewModel.downloadArchiveToPhone(torrentId, liveSummary.name) },
                                enabled = detail?.files?.isNotEmpty() == true,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.weight(1f).height(42.dp)
                            ) {
                                Icon(Icons.Rounded.Archive, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Поток .zip", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }

                            FilledTonalButton(
                                onClick = {
                                    val url = viewModel.playlistUrlForTorrent(torrentId)
                                    if (url != null) {
                                        openMediaStream(context, url, "audio/x-mpegurl") {
                                            copyToClipboard(context, "M3U", url)
                                            viewModel.showMessage("Ссылка M3U-плейлиста скопирована (откройте в VLC/MX)")
                                        }
                                    }
                                },
                                enabled = detail?.files?.isNotEmpty() == true,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.weight(1f).height(42.dp)
                            ) {
                                Icon(Icons.Rounded.PlaylistPlay, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Плейлист M3U", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            // Piece Map Canvas
            val d = detail
            if (d != null && d.pieceStates.isNotEmpty()) {
                item {
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                "Карта частей в RAM (${d.verifiedPieces}/${d.pieceCount})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(8.dp))
                            PieceMapCanvas(
                                states = d.pieceStates,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(6.dp))
                            )
                        }
                    }
                }
            }

            // Files List
            if (d != null && d.files.isNotEmpty()) {
                item {
                    Text(
                        "Файлы (${d.files.size}) — мгновенно без скачивания на сервер",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                items(d.files, key = { it.index }) { file ->
                    FileTransferCard(
                        file = file,
                        transfer = state.transfers["$torrentId:${file.index}"],
                        onToggleSelect = {
                            val current = d.files.filter { it.selected }.map { it.index }.toMutableList()
                            if (current.contains(file.index)) current.remove(file.index) else current.add(file.index)
                            if (current.isEmpty()) {
                                viewModel.showMessage("Должен остаться хотя бы один файл")
                            } else {
                                viewModel.updateTorrentSettings(torrentId, selectedFiles = current) { updated ->
                                    detail = updated
                                }
                            }
                        },
                        onDownload = { viewModel.downloadFileToPhone(torrentId, file) },
                        onStream = {
                            viewModel.openCinemaForTorrent(
                                torrentId = torrentId,
                                torrentName = liveSummary.name,
                                files = d.files,
                                clickedFileIndex = file.index
                            )
                        },
                        onCopyLink = {
                            val url = viewModel.streamUrlForFile(torrentId, file.index)
                            if (url != null) {
                                copyToClipboard(context, "Direct Stream URL", url)
                                viewModel.showMessage("Прямая ссылка скопирована (для VLC / браузера)")
                            }
                        }
                    )
                }
            }

            // Swarm Boosters, RAM Control & Diagnostics
            if (d != null) {
                item {
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Управление релеем и роем", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Последовательный режим", style = MaterialTheme.typography.bodyMedium)
                                Switch(
                                    checked = d.sequential,
                                    onCheckedChange = { seq ->
                                        viewModel.updateTorrentSettings(torrentId, sequential = seq) { updated ->
                                            detail = updated
                                        }
                                    }
                                )
                            }

                            Text(
                                "Пиры: ${d.peers.size} активных • Трекеры: ${d.trackers.size} • RAM: ${Formatters.bytes(d.ramCacheUsedBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = { viewModel.reannounce(torrentId) },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                    modifier = Modifier.weight(1f).height(40.dp)
                                ) {
                                    Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Трекеры", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                }

                                OutlinedButton(
                                    onClick = { showTrackersDialog = true },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                    modifier = Modifier.weight(1f).height(40.dp)
                                ) {
                                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Трекер/пир", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = {
                                        copyToClipboard(context, "Magnet", d.magnetUri)
                                        viewModel.showMessage("Magnet-ссылка скопирована")
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                    modifier = Modifier.weight(1f).height(40.dp)
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Magnet", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                }

                                OutlinedButton(
                                    onClick = { viewModel.purgeCache(torrentId) },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                    modifier = Modifier.weight(1f).height(40.dp)
                                ) {
                                    Icon(Icons.Rounded.CleaningServices, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Очистить RAM", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            TextButton(
                                onClick = { showDeleteDialog = true },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Delete, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Удалить из релея")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showTrackersDialog) {
        var inputText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showTrackersDialog = false },
            title = { Text("Добавить трекеры или пиры") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Вставьте по одному на строку URL трекера (udp://... или http://...) или адрес пира (IP:PORT):",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        placeholder = { Text("udp://tracker.opentrackr.org:1337/announce\n1.2.3.4:6881") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addTrackersOrPeers(torrentId, inputText) {
                            showTrackersDialog = false
                        }
                    },
                    enabled = inputText.isNotBlank()
                ) {
                    Text("Добавить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTrackersDialog = false }) { Text("Отмена") }
            }
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Удалить торрент?") },
            text = { Text("Торрент будет удалён из оперативной памяти релея (файлы на сервере не хранятся).") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteTorrent(torrentId, deleteFilesOnServer = false)
                        showDeleteDialog = false
                        onBack()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }
}

@Composable
private fun FileTransferCard(
    file: TorrentFileInfo,
    transfer: LocalTransfer?,
    onToggleSelect: () -> Unit,
    onDownload: () -> Unit,
    onStream: () -> Unit,
    onCopyLink: () -> Unit
) {
    Card(shape = RoundedCornerShape(14.dp)) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = file.selected, onCheckedChange = { onToggleSelect() })
                Column(modifier = Modifier.weight(1f)) {
                    Text(file.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        Formatters.bytes(file.length),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onCopyLink, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.Link, contentDescription = "Скопировать ссылку", modifier = Modifier.size(18.dp))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (file.isMedia) {
                    OutlinedButton(
                        onClick = onStream,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f).height(38.dp)
                    ) {
                        Icon(Icons.Rounded.LiveTv, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Смотреть", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }

                when (transfer?.state) {
                    TransferState.DOWNLOADING -> {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${(transfer.progress * 100).toInt()}% • ${Formatters.speed(transfer.speedBps)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFF10B981),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    TransferState.COMPLETED -> {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF10B981), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("В Загрузках", style = MaterialTheme.typography.labelSmall, color = Color(0xFF10B981), maxLines = 1, softWrap = false)
                        }
                    }
                    else -> {
                        FilledTonalButton(
                            onClick = onDownload,
                            enabled = file.length > 0,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f).height(38.dp)
                        ) {
                            Icon(Icons.Rounded.Download, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Скачать", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            if (transfer?.state == TransferState.DOWNLOADING) {
                LinearProgressIndicator(
                    progress = { transfer.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = Color(0xFF16A34A)
                )
            }
        }
    }
}

private fun openMediaStream(context: Context, url: String, mimeType: String, onFallback: () -> Unit) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(Uri.parse(url), mimeType)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(Intent.createChooser(intent, "Открыть поток в плеере").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        onFallback()
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun guessStreamMime(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "mp3", "m4a", "flac", "aac", "wav", "ogg", "opus" -> "audio/*"
        else -> "video/*"
    }
}

@Composable
private fun PieceMapCanvas(states: List<Int>, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val count = states.size.coerceAtLeast(1)
        val cols = count.coerceAtMost(160)
        val cellW = size.width / cols
        for (c in 0 until cols) {
            val start = c * count / cols
            val end = ((c + 1) * count / cols).coerceAtLeast(start + 1).coerceAtMost(count)
            val slice = states.subList(start, end)
            val color = when {
                slice.all { it == 2 } -> Color(0xFF16A34A)
                slice.any { it == 1 } -> Color(0xFF2563EB)
                slice.all { it == 3 } -> Color(0x28808080)
                else -> Color(0x55808080)
            }
            drawRect(
                color = color,
                topLeft = Offset(c * cellW, 0f),
                size = Size((cellW - 0.5f).coerceAtLeast(1f), size.height)
            )
        }
    }
}

@Composable
private fun MetricBox(title: String, value: String) {
    Column {
        Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}
