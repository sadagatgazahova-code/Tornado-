package com.magflow.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VerifiedUser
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
            // Main Status & Action Card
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
                                "${(liveSummary.progress * 100).toInt()}%",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        LinearProgressIndicator(
                            progress = { liveSummary.progress.toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = if (liveSummary.isReadyForPhone) Color(0xFF16A34A) else MaterialTheme.colorScheme.primary
                        )

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            MetricBox("Скачано", Formatters.bytes(liveSummary.downloadedBytes))
                            MetricBox("Размер", Formatters.bytes(liveSummary.totalBytes))
                            MetricBox("Скорость", Formatters.speed(liveSummary.downloadBps))
                            MetricBox("Осталось", Formatters.eta(liveSummary.etaSecs))
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { viewModel.togglePause(liveSummary) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(if (liveSummary.status == "paused") Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null)
                                Spacer(Modifier.width(6.dp))
                                Text(if (liveSummary.status == "paused") "Продолжить" else "Пауза")
                            }

                            Button(
                                onClick = { viewModel.downloadArchiveToPhone(torrentId, liveSummary.name) },
                                enabled = detail?.files?.any { it.readyForPhone } == true,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Archive, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Всё (.zip)")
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
                                "Карта частей (${d.verifiedPieces}/${d.pieceCount})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(8.dp))
                            PieceMapCanvas(
                                states = d.pieceStates,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(26.dp)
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
                        "Файлы (${d.files.size})",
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
                        onDownload = { viewModel.downloadFileToPhone(torrentId, file) }
                    )
                }
            }

            // Controls & Diagnostics
            if (d != null) {
                item {
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Последовательная загрузка", style = MaterialTheme.typography.bodyMedium)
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
                                "Пиры: ${d.peers.size} активных • Трекеры: ${d.trackers.size}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("Magnet", d.magnetUri))
                                        viewModel.showMessage("Magnet-ссылка скопирована")
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Magnet")
                                }

                                OutlinedButton(
                                    onClick = { viewModel.recheck(torrentId) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Rounded.VerifiedUser, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("SHA-1")
                                }
                            }

                            TextButton(
                                onClick = { showDeleteDialog = true },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Delete, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Удалить торрент с сервера")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Удалить торрент?") },
            text = { Text("Вы можете удалить торрент вместе со скачанными файлами на сервере или оставить файлы на диске.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteTorrent(torrentId, deleteFilesOnServer = true)
                        showDeleteDialog = false
                        onBack()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Удалить с файлами")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        viewModel.deleteTorrent(torrentId, deleteFilesOnServer = false)
                        showDeleteDialog = false
                        onBack()
                    }) {
                        Text("Только из списка")
                    }
                    TextButton(onClick = { showDeleteDialog = false }) {
                        Text("Отмена")
                    }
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
    onDownload: () -> Unit
) {
    Card(shape = RoundedCornerShape(14.dp)) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = file.selected, onCheckedChange = { onToggleSelect() })
                Column(modifier = Modifier.weight(1f)) {
                    Text(file.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${Formatters.bytes(file.length)} • ${(file.progress * 100).toInt()}% на сервере",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                when (transfer?.state) {
                    TransferState.DOWNLOADING -> {
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                "${(transfer.progress * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFF16A34A),
                                fontWeight = FontWeight.Bold
                            )
                            Text(Formatters.speed(transfer.speedBps), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    TransferState.COMPLETED -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF16A34A), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("В Загрузках", style = MaterialTheme.typography.labelSmall, color = Color(0xFF16A34A))
                        }
                    }
                    else -> {
                        FilledTonalButton(
                            onClick = onDownload,
                            enabled = file.readyForPhone,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Rounded.Download, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Скачать", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            if (transfer?.state == TransferState.DOWNLOADING) {
                Spacer(Modifier.height(6.dp))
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
