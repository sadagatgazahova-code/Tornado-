package com.magflow.android.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.magflow.android.model.Formatters
import com.magflow.android.model.ServerProfile
import com.magflow.android.viewmodel.MagFlowUiState
import com.magflow.android.viewmodel.TorrentViewModel
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerSettingsScreen(
    state: MagFlowUiState,
    viewModel: TorrentViewModel
) {
    var editingProfile by remember { mutableStateOf<ServerProfile?>(null) }
    var showProfileDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Сервер", fontWeight = FontWeight.SemiBold) })
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Live Zero-Disk Server Health Card
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val health = state.health
                        if (health != null && state.isConnected) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF16A34A))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "Подключено (v${health.version})",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Color(0xFF16A34A),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            InfoRow("Режим", if (health.zeroDiskMode) "Zero-Disk RAM Relay (0 Б на диске)" else health.downloadDir)
                            InfoRow("RAM-буфер", "${Formatters.bytes(health.ramCacheUsedBytes)} / ${Formatters.bytes(health.ramCacheLimitBytes)}")
                            InfoRow("Активных потоков", "${health.activeStreams}")
                            InfoRow("Узлов DHT (BEP 5)", "${health.dhtNodes}")
                            InfoRow("Торрентов в релее", "${health.activeTorrents}")
                            InfoRow("Аптайм", Formatters.uptime(health.uptimeSecs))
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Warning, null, tint = Color(0xFFEA580C))
                                Spacer(Modifier.width(8.dp))
                                Text("Сервер недоступен", style = MaterialTheme.typography.titleSmall, color = Color(0xFFEA580C))
                            }
                            if (state.connectionError != null) {
                                Text(state.connectionError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.height(4.dp))
                            Button(onClick = { viewModel.connectAndStartWebSocket() }) {
                                Text("Проверить подключение")
                            }
                        }
                    }
                }
            }

            // Server Profiles
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Профили серверов", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        state.profiles.forEach { profile ->
                            val selected = profile.id == state.activeProfileId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.selectProfile(profile.id) }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                    null,
                                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(profile.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(profile.baseUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = {
                                    editingProfile = profile
                                    showProfileDialog = true
                                }) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Редактировать")
                                }
                                if (state.profiles.size > 1) {
                                    IconButton(onClick = { viewModel.deleteProfile(profile.id) }) {
                                        Icon(Icons.Rounded.Delete, contentDescription = "Удалить", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                editingProfile = null
                                showProfileDialog = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Add, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Добавить сервер")
                        }
                    }
                }
            }

            // Direct Transfer Preferences
            item {
                Card(shape = RoundedCornerShape(18.dp)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Передача на Android", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                        SettingSwitchRow(
                            title = "Авто-скачивание сразу после метаданных",
                            subtitle = "Начинать прямую загрузку в Загрузки/MagFlow сразу после добавления Magnet",
                            checked = state.autoDownloadToPhone,
                            onCheckedChange = { viewModel.setAutoDownload(it) }
                        )

                        SettingSwitchRow(
                            title = "Турбо-загрузка (4 потока HTTP Range)",
                            subtitle = "Параллельное скачивание фрагментов напрямую через релей",
                            checked = state.turboParallelTransfer,
                            onCheckedChange = { viewModel.setTurboParallel(it) }
                        )
                    }
                }
            }

            // Remote Rust Zero-Disk Engine Settings
            val remote = state.serverSettings
            if (remote != null) {
                item {
                    var peersSlider by remember(remote.maxPeersPerTorrent) {
                        mutableFloatStateOf(remote.maxPeersPerTorrent.toFloat())
                    }
                    var ramSlider by remember(remote.ramCacheMb) {
                        mutableFloatStateOf(remote.ramCacheMb.coerceIn(16, 512).toFloat())
                    }
                    var speedMbSlider by remember(remote.maxDownloadBps) {
                        mutableFloatStateOf((remote.maxDownloadBps / (1024L * 1024L)).coerceIn(0L, 50L).toFloat())
                    }

                    Card(shape = RoundedCornerShape(18.dp)) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Движок Zero-Disk на сервере", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

                            SettingSwitchRow(
                                title = "Только по запросу (Zero-Disk)",
                                subtitle = "Сервер не качает заранее и не расходует трафик без активного клиента",
                                checked = remote.onDemandOnly,
                                onCheckedChange = { viewModel.saveServerSettings(remote.copy(onDemandOnly = it)) }
                            )

                            SettingSwitchRow(
                                title = "Последовательная загрузка",
                                subtitle = "Приоритет начала и конца медиафайлов для мгновенного старта",
                                checked = remote.sequentialDefault,
                                onCheckedChange = { viewModel.saveServerSettings(remote.copy(sequentialDefault = it)) }
                            )

                            SettingSwitchRow(
                                title = "Mainline DHT (BEP 5)",
                                subtitle = "Поиск пиров без трекеров",
                                checked = remote.dhtEnabled,
                                onCheckedChange = { viewModel.saveServerSettings(remote.copy(dhtEnabled = it)) }
                            )

                            Column {
                                Text("RAM-буфер на торрент: ${ramSlider.toInt()} МБ", style = MaterialTheme.typography.bodyMedium)
                                Slider(
                                    value = ramSlider,
                                    onValueChange = { ramSlider = it },
                                    onValueChangeFinished = {
                                        viewModel.saveServerSettings(remote.copy(ramCacheMb = ramSlider.toInt()))
                                    },
                                    valueRange = 16f..512f,
                                    steps = 30
                                )
                            }

                            Column {
                                val speedLabel = if (speedMbSlider.toInt() == 0) "Без лимита" else "${speedMbSlider.toInt()} МБ/с"
                                Text("Лимит скорости: $speedLabel", style = MaterialTheme.typography.bodyMedium)
                                Slider(
                                    value = speedMbSlider,
                                    onValueChange = { speedMbSlider = it },
                                    onValueChangeFinished = {
                                        val bps = speedMbSlider.toInt().toLong() * 1024L * 1024L
                                        viewModel.saveServerSettings(remote.copy(maxDownloadBps = bps))
                                    },
                                    valueRange = 0f..50f,
                                    steps = 49
                                )
                            }

                            Column {
                                Text("Макс. пиров на торрент: ${peersSlider.toInt()}", style = MaterialTheme.typography.bodyMedium)
                                Slider(
                                    value = peersSlider,
                                    onValueChange = { peersSlider = it },
                                    onValueChangeFinished = {
                                        viewModel.saveServerSettings(remote.copy(maxPeersPerTorrent = peersSlider.toInt()))
                                    },
                                    valueRange = 10f..200f,
                                    steps = 18
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showProfileDialog) {
        ProfileEditorDialog(
            initial = editingProfile,
            onDismiss = { showProfileDialog = false },
            onSave = { profile ->
                viewModel.upsertProfile(profile)
                showProfileDialog = false
            }
        )
    }
}

@Composable
private fun ProfileEditorDialog(
    initial: ServerProfile?,
    onDismiss: () -> Unit,
    onSave: (ServerProfile) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "Rust-сервер") }
    var url by remember { mutableStateOf(initial?.baseUrl ?: "http://e1.aurorix.net:20323") }
    var token by remember { mutableStateOf(initial?.token ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Новый сервер" else "Настройка сервера") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("URL сервера") },
                    placeholder = { Text("http://e1.aurorix.net:20323") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("Bearer API-токен") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        ServerProfile(
                            id = initial?.id ?: UUID.randomUUID().toString(),
                            name = name.ifBlank { "Rust-сервер" },
                            baseUrl = url.trim().trimEnd('/'),
                            token = token.trim()
                        )
                    )
                },
                enabled = url.isNotBlank()
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
    }
}
