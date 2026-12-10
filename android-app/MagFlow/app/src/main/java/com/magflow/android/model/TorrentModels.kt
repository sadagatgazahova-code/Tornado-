package com.magflow.android.model

import android.net.Uri
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID

@Serializable
data class TorrentSummary(
    val id: String,
    val name: String,
    val status: String,
    val progress: Double = 0.0,
    @SerialName("total_bytes") val totalBytes: Long = 0,
    @SerialName("downloaded_bytes") val downloadedBytes: Long = 0,
    @SerialName("uploaded_bytes") val uploadedBytes: Long = 0,
    @SerialName("download_bps") val downloadBps: Long = 0,
    @SerialName("upload_bps") val uploadBps: Long = 0,
    @SerialName("eta_secs") val etaSecs: Long? = null,
    @SerialName("active_peers") val activePeers: Int = 0,
    @SerialName("known_peers") val knownPeers: Int = 0,
    val seeders: Long = 0,
    val leechers: Long = 0,
    val sequential: Boolean = false,
    @SerialName("file_count") val fileCount: Int = 0,
    @SerialName("added_at") val addedAt: Long = 0,
    val error: String? = null,
    @SerialName("ram_cache_used_bytes") val ramCacheUsedBytes: Long = 0,
    @SerialName("active_streams") val activeStreams: Int = 0
) {
    /**
     * In Zero-Disk Live Stream Relay mode, any torrent with resolved metadata is immediately
     * downloadable or streamable straight to the phone without pre-downloading to server disk!
     */
    val isReadyForPhone: Boolean
        get() = fileCount > 0 && status in listOf("ready", "streaming", "seeding", "downloading")

    val statusTitleRu: String
        get() = when (status) {
            "fetching_metadata" -> "Поиск метаданных"
            "ready" -> "Готов к прямой передаче"
            "streaming" -> "Прямой поток (RAM)"
            "checking" -> "Проверка хэша"
            "downloading" -> "Кэширование в RAM"
            "seeding" -> "В RAM-кэше"
            "paused" -> "Пауза"
            "error" -> "Ошибка"
            else -> status
        }
}

@Serializable
data class TorrentFileInfo(
    val index: Int,
    val path: String,
    val name: String,
    val length: Long,
    @SerialName("downloaded_bytes") val downloadedBytes: Long = 0,
    val progress: Double = 0.0,
    val selected: Boolean = true,
    @SerialName("ready_for_iphone") val readyForPhone: Boolean = true,
    @SerialName("is_media") val isMedia: Boolean = false
)

@Serializable
data class PeerSnapshot(
    val addr: String,
    val client: String,
    @SerialName("downloaded_bytes") val downloadedBytes: Long = 0,
    @SerialName("uploaded_bytes") val uploadedBytes: Long = 0
)

@Serializable
data class TrackerStatus(
    val url: String,
    val status: String,
    @SerialName("peers_found") val peersFound: Int = 0,
    val seeders: Long = 0,
    val leechers: Long = 0
)

@Serializable
data class TorrentDetail(
    val id: String,
    val name: String,
    val status: String,
    val progress: Double = 0.0,
    @SerialName("total_bytes") val totalBytes: Long = 0,
    @SerialName("downloaded_bytes") val downloadedBytes: Long = 0,
    @SerialName("uploaded_bytes") val uploadedBytes: Long = 0,
    @SerialName("download_bps") val downloadBps: Long = 0,
    @SerialName("upload_bps") val uploadBps: Long = 0,
    @SerialName("eta_secs") val etaSecs: Long? = null,
    @SerialName("active_peers") val activePeers: Int = 0,
    @SerialName("known_peers") val knownPeers: Int = 0,
    val seeders: Long = 0,
    val leechers: Long = 0,
    val sequential: Boolean = false,
    @SerialName("file_count") val fileCount: Int = 0,
    @SerialName("added_at") val addedAt: Long = 0,
    val error: String? = null,
    @SerialName("ram_cache_used_bytes") val ramCacheUsedBytes: Long = 0,
    @SerialName("active_streams") val activeStreams: Int = 0,
    @SerialName("magnet_uri") val magnetUri: String = "",
    @SerialName("piece_count") val pieceCount: Int = 0,
    @SerialName("piece_length") val pieceLength: Long = 0,
    @SerialName("verified_pieces") val verifiedPieces: Int = 0,
    @SerialName("piece_states") val pieceStates: List<Int> = emptyList(),
    val files: List<TorrentFileInfo> = emptyList(),
    val peers: List<PeerSnapshot> = emptyList(),
    val trackers: List<TrackerStatus> = emptyList()
)

@Serializable
data class ServerHealth(
    val status: String,
    val version: String,
    @SerialName("uptime_secs") val uptimeSecs: Long = 0,
    @SerialName("dht_nodes") val dhtNodes: Int = 0,
    @SerialName("active_torrents") val activeTorrents: Int = 0,
    @SerialName("total_download_bps") val totalDownloadBps: Long = 0,
    @SerialName("total_upload_bps") val totalUploadBps: Long = 0,
    @SerialName("download_dir") val downloadDir: String = "",
    @SerialName("free_disk_bytes") val freeDiskBytes: Long = 0,
    @SerialName("zero_disk_mode") val zeroDiskMode: Boolean = true,
    @SerialName("ram_cache_used_bytes") val ramCacheUsedBytes: Long = 0,
    @SerialName("ram_cache_limit_bytes") val ramCacheLimitBytes: Long = 67_108_864,
    @SerialName("active_streams") val activeStreams: Int = 0
)

@Serializable
data class ServerSettings(
    @SerialName("max_download_bps") val maxDownloadBps: Long = 0,
    @SerialName("max_upload_bps") val maxUploadBps: Long = 0,
    @SerialName("max_peers_per_torrent") val maxPeersPerTorrent: Int = 60,
    @SerialName("sequential_default") val sequentialDefault: Boolean = true,
    @SerialName("dht_enabled") val dhtEnabled: Boolean = true,
    @SerialName("pex_enabled") val pexEnabled: Boolean = true,
    @SerialName("ram_cache_mb") val ramCacheMb: Int = 64,
    @SerialName("on_demand_only") val onDemandOnly: Boolean = true
)

@Serializable
data class TorrentCreatedResponse(val torrent: TorrentSummary)

@Serializable
data class UpdateTorrentResponse(val torrent: TorrentDetail)

@Serializable
data class AddMagnetRequest(
    @SerialName("magnet_uri") val magnetUri: String,
    val sequential: Boolean = true,
    @SerialName("auto_start") val autoStart: Boolean = true
)

@Serializable
data class UpdateTorrentRequest(
    val sequential: Boolean? = null,
    @SerialName("selected_files") val selectedFiles: List<Int>? = null
)

@Serializable
data class AddTrackersRequest(
    val trackers: List<String> = emptyList(),
    val peers: List<String> = emptyList()
)

@Serializable
data class AddTrackersResponse(
    val ok: Boolean = true,
    @SerialName("added_trackers") val addedTrackers: Int = 0,
    @SerialName("added_peers") val addedPeers: Int = 0
)

@Serializable
data class PurgeCacheResponse(
    val ok: Boolean = true,
    @SerialName("freed_bytes") val freedBytes: Long = 0
)

@Serializable
data class ServerProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val baseUrl: String,
    val token: String = ""
)

enum class TransferState {
    DOWNLOADING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class LocalTransfer(
    val id: String,
    val torrentId: String,
    val fileIndex: Int?,
    val fileName: String,
    val totalBytes: Long,
    val receivedBytes: Long = 0,
    val speedBps: Double = 0.0,
    val state: TransferState = TransferState.DOWNLOADING,
    val savedUri: Uri? = null,
    val errorMessage: String? = null
) {
    val progress: Float
        get() = when {
            state == TransferState.COMPLETED -> 1f
            totalBytes <= 0L -> 0f
            else -> (receivedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        }
}

data class SharedFileItem(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val modifiedMillis: Long,
    val uri: Uri,
    val mimeType: String
)

object Formatters {
    fun bytes(bytes: Long): String {
        if (bytes <= 0) return "0 Б"
        val units = arrayOf("Б", "КБ", "МБ", "ГБ", "ТБ")
        var value = bytes.toDouble()
        var idx = 0
        while (value >= 1024.0 && idx < units.lastIndex) {
            value /= 1024.0
            idx++
        }
        return if (idx == 0) {
            "$bytes Б"
        } else {
            String.format(Locale.US, "%.1f %s", value, units[idx])
        }
    }

    fun speed(bps: Long): String {
        if (bps <= 0) return "0 КБ/с"
        return "${bytes(bps)}/с"
    }

    fun speed(bps: Double): String = speed(bps.toLong().coerceAtLeast(0L))

    fun eta(seconds: Long?): String {
        if (seconds == null || seconds <= 0) return "—"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h > 0 -> "${h}ч ${m}м"
            m > 0 -> "${m}м ${s}с"
            else -> "${s}с"
        }
    }

    fun uptime(seconds: Long): String {
        val d = seconds / 86400
        val h = (seconds % 86400) / 3600
        val m = (seconds % 3600) / 60
        return when {
            d > 0 -> "${d}д ${h}ч"
            h > 0 -> "${h}ч ${m}м"
            else -> "${m}м"
        }
    }
}
