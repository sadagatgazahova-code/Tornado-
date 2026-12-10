package com.magflow.android.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.magflow.android.viewmodel.TorrentViewModel
import java.net.URLDecoder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddMagnetSheet(
    initialMagnet: String,
    viewModel: TorrentViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var magnetText by remember(initialMagnet) { mutableStateOf(initialMagnet) }
    var sequential by remember { mutableStateOf(true) }
    var autoPull by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            submitting = true
            errorMsg = null
            viewModel.addTorrentFile(uri, sequential, autoPull) { err ->
                submitting = false
                errorMsg = err
            }
        }
    }

    val previewName = remember(magnetText) {
        runCatching {
            val trimmed = magnetText.trim()
            if (!trimmed.lowercase().startsWith("magnet:?")) return@runCatching null
            val dn = Uri.parse(trimmed).getQueryParameter("dn")
            if (dn.isNullOrBlank()) null else URLDecoder.decode(dn.replace("+", " "), "UTF-8")
        }.getOrNull()
    }

    val isValid = magnetText.trim().lowercase().startsWith("magnet:?xt=urn:btih:")

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Добавить в Zero-Disk релей", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)

            OutlinedTextField(
                value = magnetText,
                onValueChange = { magnetText = it; errorMsg = null },
                label = { Text("Magnet-ссылка") },
                placeholder = { Text("magnet:?xt=urn:btih:...") },
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )

            if (previewName != null) {
                Text(
                    "Имя: $previewName",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF16A34A),
                    fontWeight = FontWeight.Medium
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                        if (!clip.isNullOrEmpty()) magnetText = clip
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.ContentPaste, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Из буфера")
                }

                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("application/x-bittorrent", "*/*")) },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.UploadFile, null)
                    Spacer(Modifier.width(6.dp))
                    Text(".torrent")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Сразу скачать на телефон", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "Начать прямую загрузку в Downloads/MagFlow сразу после получения метаданных",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = autoPull, onCheckedChange = { autoPull = it })
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Последовательный режим", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "Оптимально для онлайн-просмотра видео и быстрой перемотки",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = sequential, onCheckedChange = { sequential = it })
            }

            if (errorMsg != null) {
                Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            Spacer(Modifier.height(4.dp))
            Button(
                onClick = {
                    submitting = true
                    errorMsg = null
                    viewModel.addMagnet(magnetText, sequential, autoPull) { err ->
                        submitting = false
                        errorMsg = err
                    }
                },
                enabled = isValid && !submitting,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                if (submitting) {
                    CircularProgressIndicator(strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text("Добавить в релей (0 Б на сервере)", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
