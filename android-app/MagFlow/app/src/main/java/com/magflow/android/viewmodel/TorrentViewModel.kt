package com.magflow.android.viewmodel

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.magflow.android.data.ApiClient
import com.magflow.android.data.DirectDownloadManager
import com.magflow.android.data.TrackerSearchEngine
import com.magflow.android.model.CinemaPlaybackRequest
import com.magflow.android.model.CinemaPlaylistItem
import com.magflow.android.model.CinemaQualityVariant
import com.magflow.android.model.Formatters
import com.magflow.android.model.LocalTransfer
import com.magflow.android.model.MagnetBooster
import com.magflow.android.model.ServerHealth
import com.magflow.android.model.ServerProfile
import com.magflow.android.model.ServerSettings
import com.magflow.android.model.SharedFileItem
import com.magflow.android.model.TorrentDetail
import com.magflow.android.model.TorrentFileInfo
import com.magflow.android.model.TorrentSummary
import com.magflow.android.model.TrackerJsonParser
import com.magflow.android.model.TrackerPresets
import com.magflow.android.model.TrackerSearchResult
import com.magflow.android.model.TrackerSource
import com.magflow.android.model.TrackerSourceStatus
import com.magflow.android.model.TransferState
import com.magflow.android.model.buildQualityVariants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

data class MagFlowUiState(
    val profiles: List<ServerProfile> = emptyList(),
    val activeProfileId: String = "",
    val isConnected: Boolean = false,
    val connectionError: String? = null,
    val health: ServerHealth? = null,
    val serverSettings: ServerSettings? = null,
    val torrents: List<TorrentSummary> = emptyList(),
    val transfers: Map<String, LocalTransfer> = emptyMap(),
    val sharedFiles: List<SharedFileItem> = emptyList(),
    val autoDownloadToPhone: Boolean = false,
    val turboParallelTransfer: Boolean = true,
    val detectedClipboardMagnet: String? = null,
    val pendingMagnetForSheet: String = "",
    val showAddMagnetSheet: Boolean = false,
    val snackbarMessage: String? = null,
    val trackerSources: List<TrackerSource> = emptyList(),
    val searchResults: List<TrackerSearchResult> = emptyList(),
    val searchSourceStatuses: List<TrackerSourceStatus> = emptyList(),
    val isSearchingTrackers: Boolean = false,
    val lastSearchQuery: String = "",
    val activeCinemaRequest: CinemaPlaybackRequest? = null,
    val preparingInstantWatchTitle: String? = null
) {
    val activeProfile: ServerProfile?
        get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()

    val totalDownloadBps: Long
        get() = torrents.sumOf { it.downloadBps }

    val totalUploadBps: Long
        get() = torrents.sumOf { it.uploadBps }

    val totalRamCacheBytes: Long
        get() = torrents.sumOf { it.ramCacheUsedBytes }

    val totalActiveStreams: Int
        get() = torrents.sumOf { it.activeStreams }

    val activePhoneTransfers: List<LocalTransfer>
        get() = transfers.values.filter { it.state == TransferState.DOWNLOADING }
}

class TorrentViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("magflow_prefs", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val downloadManager = DirectDownloadManager(application)
    private val trackerEngine = TrackerSearchEngine()

    private val _uiState = MutableStateFlow(MagFlowUiState())
    val uiState: StateFlow<MagFlowUiState> = _uiState.asStateFlow()

    private var activeWebSocket: WebSocket? = null
    private var wsReconnectJob: Job? = null
    private val autoDownloadQueued = mutableSetOf<String>()
    private val autoDownloadedDone = mutableSetOf<String>()

    init {
        loadPreferences()
        refreshSharedFiles()
        connectAndStartWebSocket()
    }

    private fun currentApiClient(): ApiClient? {
        val profile = _uiState.value.activeProfile ?: return null
        return ApiClient(profile.baseUrl, profile.token)
    }

    private fun loadPreferences() {
        val profilesJson = prefs.getString("profiles", null)
        val loadedProfiles = if (profilesJson != null) {
            runCatching { json.decodeFromString<List<ServerProfile>>(profilesJson) }.getOrNull()
        } else null

        val profiles = if (!loadedProfiles.isNullOrEmpty()) {
            loadedProfiles
        } else {
            listOf(
                ServerProfile(
                    name = "Мой Rust-сервер",
                    baseUrl = "http://e1.aurorix.net:20323",
                    token = "my-secret-token"
                )
            )
        }
        val activeId = prefs.getString("active_profile_id", null)
            ?.takeIf { id -> profiles.any { it.id == id } }
            ?: profiles.first().id

        val trackersJson = prefs.getString("tracker_sources", null)
        val savedPresetsVersion = prefs.getInt("tracker_presets_version", 1)
        val loadedTrackers = if (trackersJson != null) {
            runCatching { json.decodeFromString<List<TrackerSource>>(trackersJson) }.getOrNull()
        } else null
        val trackers = if (!loadedTrackers.isNullOrEmpty()) {
            TrackerPresets.migrateLegacySources(loadedTrackers, savedPresetsVersion)
        } else {
            TrackerPresets.defaultSources()
        }

        _uiState.update {
            it.copy(
                profiles = profiles,
                activeProfileId = activeId,
                autoDownloadToPhone = prefs.getBoolean("pref_auto_dl", false),
                turboParallelTransfer = prefs.getBoolean("pref_turbo", true),
                trackerSources = trackers
            )
        }
        persistProfiles()
        persistTrackerSources()
    }

    private fun persistTrackerSources() {
        prefs.edit()
            .putString("tracker_sources", json.encodeToString(_uiState.value.trackerSources))
            .putInt("tracker_presets_version", TrackerPresets.CURRENT_PRESETS_VERSION)
            .apply()
    }

    private fun persistProfiles() {
        val st = _uiState.value
        prefs.edit()
            .putString("profiles", json.encodeToString(st.profiles))
            .putString("active_profile_id", st.activeProfileId)
            .putBoolean("pref_auto_dl", st.autoDownloadToPhone)
            .putBoolean("pref_turbo", st.turboParallelTransfer)
            .apply()
    }

    fun setAutoDownload(enabled: Boolean) {
        _uiState.update { it.copy(autoDownloadToPhone = enabled) }
        persistProfiles()
    }

    fun setTurboParallel(enabled: Boolean) {
        _uiState.update { it.copy(turboParallelTransfer = enabled) }
        persistProfiles()
    }

    fun upsertProfile(profile: ServerProfile) {
        _uiState.update { st ->
            val list = st.profiles.toMutableList()
            val idx = list.indexOfFirst { it.id == profile.id }
            if (idx >= 0) list[idx] = profile else list.add(profile)
            st.copy(profiles = list, activeProfileId = profile.id)
        }
        persistProfiles()
        connectAndStartWebSocket()
    }

    fun selectProfile(id: String) {
        _uiState.update { it.copy(activeProfileId = id) }
        persistProfiles()
        connectAndStartWebSocket()
    }

    fun deleteProfile(id: String) {
        _uiState.update { st ->
            if (st.profiles.size <= 1) return@update st
            val remaining = st.profiles.filterNot { it.id == id }
            val nextActive = if (st.activeProfileId == id) remaining.first().id else st.activeProfileId
            st.copy(profiles = remaining, activeProfileId = nextActive)
        }
        persistProfiles()
        connectAndStartWebSocket()
    }

    fun connectAndStartWebSocket() {
        wsReconnectJob?.cancel()
        activeWebSocket?.close(1000, "Reconnect")
        activeWebSocket = null

        viewModelScope.launch { refreshAll() }

        wsReconnectJob = viewModelScope.launch {
            var backoffMs = 1000L
            while (true) {
                val client = currentApiClient()
                if (client == null) {
                    delay(3000)
                    continue
                }
                val closedSignal = kotlinx.coroutines.CompletableDeferred<Unit>()
                activeWebSocket = client.openWebSocket(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        backoffMs = 1000L
                        _uiState.update { it.copy(isConnected = true, connectionError = null) }
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleWsMessage(text)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        _uiState.update { it.copy(isConnected = false, connectionError = t.localizedMessage) }
                        closedSignal.complete(Unit)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        _uiState.update { it.copy(isConnected = false) }
                        closedSignal.complete(Unit)
                    }
                })
                closedSignal.await()
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(12_000L)
            }
        }
    }

    private fun handleWsMessage(text: String) {
        runCatching {
            val obj = json.parseToJsonElement(text).jsonObject
            when (obj["type"]?.jsonPrimitive?.content) {
                "snapshot" -> {
                    val list = obj["torrents"]?.let { json.decodeFromJsonElement<List<TorrentSummary>>(it) } ?: emptyList()
                    _uiState.update { it.copy(torrents = list, isConnected = true) }
                }
                "progress" -> {
                    val t = obj["torrent"]?.let { json.decodeFromJsonElement<TorrentSummary>(it) } ?: return
                    _uiState.update { st ->
                        val next = st.torrents.toMutableList()
                        val idx = next.indexOfFirst { it.id == t.id }
                        if (idx >= 0) next[idx] = t else next.add(0, t)
                        st.copy(torrents = next, isConnected = true)
                    }
                }
                "metadata_ready" -> {
                    val id = obj["id"]?.jsonPrimitive?.content ?: return
                    val name = obj["name"]?.jsonPrimitive?.content ?: ""
                    showMessage("Готов к прямой загрузке: $name")
                    // In Zero-Disk Live Relay, we can start streaming straight to phone immediately!
                    if ((_uiState.value.autoDownloadToPhone || autoDownloadQueued.contains(id)) &&
                        autoDownloadedDone.add(id)
                    ) {
                        pullTorrentToPhone(id)
                    }
                }
                "completed" -> {
                    val name = obj["name"]?.jsonPrimitive?.content ?: ""
                    showMessage("В RAM-кэше: $name")
                }
                "removed" -> {
                    val id = obj["id"]?.jsonPrimitive?.content ?: return
                    _uiState.update { st -> st.copy(torrents = st.torrents.filterNot { it.id == id }) }
                }
                "error" -> {
                    val msg = obj["message"]?.jsonPrimitive?.content ?: "Ошибка"
                    showMessage(msg)
                }
            }
        }
    }

    suspend fun refreshAll() {
        val client = currentApiClient() ?: return
        try {
            val health = client.health()
            val list = client.listTorrents()
            val settings = client.getSettings()
            _uiState.update {
                it.copy(
                    health = health,
                    torrents = list,
                    serverSettings = settings,
                    isConnected = true,
                    connectionError = null
                )
            }
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    isConnected = false,
                    connectionError = e.localizedMessage ?: "Нет связи с сервером"
                )
            }
        }
    }

    suspend fun fetchDetail(id: String): TorrentDetail? {
        val client = currentApiClient() ?: return null
        return runCatching { client.getDetail(id) }.getOrNull()
    }

    fun addMagnet(uri: String, sequential: Boolean, autoPull: Boolean, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val client = currentApiClient()
            if (client == null) {
                onDone("Не настроен сервер")
                return@launch
            }
            try {
                val boostedMagnet = MagnetBooster.boost(uri)
                val created = client.addMagnet(boostedMagnet, sequential)
                if (autoPull) autoDownloadQueued.add(created.id)
                _uiState.update { st ->
                    val list = if (st.torrents.any { it.id == created.id }) st.torrents else listOf(created) + st.torrents
                    st.copy(torrents = list, detectedClipboardMagnet = null, showAddMagnetSheet = false)
                }
                showMessage("Подключено к рою: ${created.name}")
                if (autoPull && created.isReadyForPhone && autoDownloadedDone.add(created.id)) {
                    pullTorrentToPhone(created.id)
                }
                onDone(null)
            } catch (e: Exception) {
                onDone(e.localizedMessage ?: "Ошибка отправки")
            }
        }
    }

    fun addTorrentFile(uri: Uri, sequential: Boolean, autoPull: Boolean, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            val client = currentApiClient() ?: return@launch
            try {
                val bytes = withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Не удалось прочитать файл")
                }
                val created = client.uploadTorrentFile(bytes, "upload.torrent", sequential)
                if (autoPull) autoDownloadQueued.add(created.id)
                _uiState.update { st ->
                    val list = if (st.torrents.any { it.id == created.id }) st.torrents else listOf(created) + st.torrents
                    st.copy(torrents = list, showAddMagnetSheet = false)
                }
                showMessage("Торрент готов к передаче: ${created.name}")
                if (autoPull && autoDownloadedDone.add(created.id)) {
                    pullTorrentToPhone(created.id)
                }
                onDone(null)
            } catch (e: Exception) {
                onDone(e.localizedMessage ?: "Ошибка загрузки .torrent")
            }
        }
    }

    fun togglePause(torrent: TorrentSummary) {
        viewModelScope.launch {
            val client = currentApiClient() ?: return@launch
            runCatching {
                if (torrent.status == "paused") client.resume(torrent.id) else client.pause(torrent.id)
                refreshAll()
            }.onFailure { showMessage(it.localizedMessage ?: "Ошибка") }
        }
    }

    fun recheck(id: String) {
        viewModelScope.launch {
            val client = currentApiClient() ?: return@launch
            runCatching {
                client.recheck(id)
                showMessage("Статус обновлён")
            }
        }
    }

    fun reannounce(id: String) {
        viewModelScope.launch {
            val client = currentApiClient() ?: return@launch
            runCatching {
                client.reannounce(id)
                showMessage("Запрошены свежие пиры у трекеров и DHT")
            }.onFailure { showMessage(it.localizedMessage ?: "Ошибка обновления трекеров") }
        }
    }

    fun purgeCache(id: String) {
        viewModelScope.launch {
            val client = currentApiClient() ?: return@launch
            runCatching {
                val res = client.purgeCache(id)
                showMessage("RAM-кэш очищен: освобождено ${Formatters.bytes(res.freedBytes)}")
            }.onFailure { showMessage(it.localizedMessage ?: "Ошибка очистки RAM") }
        }
    }

    fun addTrackersOrPeers(id: String, rawText: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val client = currentApiClient() ?: return@launch
            val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val trackers = lines.filter { it.startsWith("udp://") || it.startsWith("http://") || it.startsWith("https://") }
            val peers = lines.filter { !it.contains("://") && it.contains(":") }
            runCatching {
                val res = client.addTrackersOrPeers(id, trackers, peers)
                showMessage("Добавлено трекеров: ${res.addedTrackers}, пиров: ${res.addedPeers}")
                onDone()
            }.onFailure { showMessage(it.localizedMessage ?: "Ошибка добавления") }
        }
    }

    fun updateTorrentSettings(
        id: String,
        sequential: Boolean? = null,
        selectedFiles: List<Int>? = null,
        onUpdated: (TorrentDetail) -> Unit = {}
    ) {
        viewModelScope.launch {
            val client = currentApiClient() ?: return@launch
            runCatching { client.updateTorrentSettings(id, sequential, selectedFiles) }
                .onSuccess(onUpdated)
                .onFailure { showMessage(it.localizedMessage ?: "Ошибка обновления") }
        }
    }

    fun deleteTorrent(id: String, deleteFilesOnServer: Boolean) {
        viewModelScope.launch {
            val client = currentApiClient() ?: return@launch
            runCatching {
                client.deleteTorrent(id, deleteFilesOnServer)
                _uiState.update { st -> st.copy(torrents = st.torrents.filterNot { it.id == id }) }
                showMessage("Торрент удалён из релея")
            }.onFailure { showMessage(it.localizedMessage ?: "Ошибка удаления") }
        }
    }

    fun saveServerSettings(settings: ServerSettings) {
        viewModelScope.launch {
            val client = currentApiClient() ?: return@launch
            runCatching { client.updateSettings(settings) }
                .onSuccess { updated ->
                    _uiState.update { it.copy(serverSettings = updated) }
                    showMessage("Настройки сервера применены")
                }
                .onFailure { showMessage(it.localizedMessage ?: "Ошибка сохранения") }
        }
    }

    fun streamUrlForFile(torrentId: String, fileIndex: Int): String? =
        currentApiClient()?.streamFileUrl(torrentId, fileIndex)

    fun playlistUrlForTorrent(torrentId: String): String? =
        currentApiClient()?.playlistM3uUrl(torrentId)

    fun downloadFileToPhone(torrentId: String, file: TorrentFileInfo) {
        val client = currentApiClient() ?: return
        val url = client.fileDownloadUrl(torrentId, file.index)
        val transferId = "$torrentId:${file.index}"
        downloadManager.startDownload(
            transferId = transferId,
            torrentId = torrentId,
            fileIndex = file.index,
            fileName = file.name,
            expectedSize = file.length,
            url = url,
            turboParallel = _uiState.value.turboParallelTransfer,
            onUpdate = { tr ->
                _uiState.update { st -> st.copy(transfers = st.transfers + (tr.id to tr)) }
            },
            onCompleted = {
                refreshSharedFiles()
                showMessage("Сохранено в Загрузки/MagFlow: ${file.name}")
            }
        )
        showMessage("Прямая загрузка на телефон: ${file.name}")
    }

    fun downloadSelectedFilesToPhone(torrentId: String, files: List<TorrentFileInfo>) {
        val selected = files.filter { it.selected && it.length > 0 }
        if (selected.isEmpty()) {
            showMessage("Нет выбранных файлов")
            return
        }
        selected.forEach { downloadFileToPhone(torrentId, it) }
    }

    fun downloadArchiveToPhone(torrentId: String, torrentName: String) {
        val client = currentApiClient() ?: return
        val url = client.archiveDownloadUrl(torrentId)
        val transferId = "$torrentId:zip"
        downloadManager.startDownload(
            transferId = transferId,
            torrentId = torrentId,
            fileIndex = null,
            fileName = "$torrentName.zip",
            expectedSize = 0L,
            url = url,
            turboParallel = false,
            onUpdate = { tr ->
                _uiState.update { st -> st.copy(transfers = st.transfers + (tr.id to tr)) }
            },
            onCompleted = {
                refreshSharedFiles()
                showMessage("ZIP-архив сохранён в Загрузки/MagFlow")
            }
        )
        showMessage("Потоковая сборка ZIP прямо на телефон...")
    }

    fun pullTorrentToPhone(torrentId: String) {
        viewModelScope.launch {
            val detail = fetchDetail(torrentId) ?: return@launch
            val ready = detail.files.filter { it.selected && it.length > 0 }
            when {
                ready.size == 1 -> downloadFileToPhone(torrentId, ready.first())
                ready.size in 2..5 -> ready.forEach { downloadFileToPhone(torrentId, it) }
                ready.isNotEmpty() -> downloadArchiveToPhone(torrentId, detail.name)
            }
        }
    }

    fun cancelTransfer(id: String) {
        downloadManager.cancel(id)
    }

    fun refreshSharedFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            val list = downloadManager.listSharedFiles()
            _uiState.update { it.copy(sharedFiles = list) }
        }
    }

    fun deleteSharedFile(item: SharedFileItem) {
        viewModelScope.launch(Dispatchers.IO) {
            downloadManager.deleteSharedFile(item)
            val list = downloadManager.listSharedFiles()
            _uiState.update { it.copy(sharedFiles = list) }
        }
    }

    fun checkClipboardForMagnet() {
        val cm = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(getApplication())?.toString()?.trim()
        if (text != null && text.lowercase().startsWith("magnet:?xt=urn:btih:")) {
            _uiState.update { it.copy(detectedClipboardMagnet = text) }
        }
    }

    fun openAddSheet(prefillMagnet: String = "") {
        _uiState.update { it.copy(pendingMagnetForSheet = prefillMagnet, showAddMagnetSheet = true) }
    }

    fun closeAddSheet() {
        _uiState.update { it.copy(showAddMagnetSheet = false) }
    }

    fun showMessage(msg: String) {
        _uiState.update { it.copy(snackbarMessage = msg) }
    }

    fun clearMessage() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    // MARK: - Tracker Search & JSON Import ("Paste JSON & Go")

    fun searchTrackers(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        val sources = _uiState.value.trackerSources
        if (sources.none { it.enabled }) {
            showMessage("Включите хотя бы один трекер или вставьте JSON")
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSearchingTrackers = true,
                    lastSearchQuery = clean,
                    searchSourceStatuses = emptyList()
                )
            }
            val batch = trackerEngine.searchAll(clean, sources)
            _uiState.update {
                it.copy(
                    isSearchingTrackers = false,
                    searchResults = batch.results,
                    searchSourceStatuses = batch.statuses
                )
            }
        }
    }

    fun importTrackersFromJson(rawJson: String, replaceExisting: Boolean, onDone: (String?) -> Unit) {
        val parsed = TrackerJsonParser.parseFlexibleJson(rawJson)
        parsed.onSuccess { incoming ->
            _uiState.update { st ->
                val merged = if (replaceExisting) {
                    incoming
                } else {
                    val existing = st.trackerSources.toMutableList()
                    for (item in incoming) {
                        val idx = existing.indexOfFirst {
                            it.name.equals(item.name, ignoreCase = true) && it.url.equals(item.url, ignoreCase = true)
                        }
                        if (idx >= 0) existing[idx] = item else existing.add(0, item)
                    }
                    existing
                }
                st.copy(trackerSources = merged)
            }
            persistTrackerSources()
            showMessage("Подключено трекеров из JSON: ${incoming.size}")
            onDone(null)
        }.onFailure { err ->
            onDone(err.localizedMessage ?: "Некорректный JSON")
        }
    }

    fun importTrackersFromUrl(url: String, replaceExisting: Boolean, onDone: (String?) -> Unit) {
        viewModelScope.launch {
            runCatching { trackerEngine.fetchRemoteJson(url) }
                .onSuccess { raw -> importTrackersFromJson(raw, replaceExisting, onDone) }
                .onFailure { err -> onDone("Не удалось загрузить JSON: ${err.localizedMessage ?: "ошибка"}") }
        }
    }

    fun toggleTrackerSource(id: String, enabled: Boolean) {
        _uiState.update { st ->
            st.copy(trackerSources = st.trackerSources.map { if (it.id == id) it.copy(enabled = enabled) else it })
        }
        persistTrackerSources()
    }

    fun deleteTrackerSource(id: String) {
        _uiState.update { st ->
            st.copy(trackerSources = st.trackerSources.filterNot { it.id == id })
        }
        persistTrackerSources()
    }

    fun resetDefaultTrackers() {
        _uiState.update { it.copy(trackerSources = TrackerPresets.defaultSources()) }
        persistTrackerSources()
        showMessage("Трекеры по умолчанию восстановлены")
    }

    // MARK: - Built-in Cinema Video Player & Resume Persistence

    fun openCinemaForTorrent(
        torrentId: String,
        torrentName: String,
        files: List<TorrentFileInfo>,
        clickedFileIndex: Int,
        qualityVariants: List<CinemaQualityVariant> = emptyList(),
        activeQualityId: String? = null,
        initialSeekMs: Long = 0L,
        relatedResults: List<TrackerSearchResult> = emptyList()
    ) {
        val client = currentApiClient() ?: return
        val mediaFiles = files.filter { it.isMedia || isVideoFileName(it.name) }
            .ifEmpty { files.filter { it.index == clickedFileIndex } }
        val playlist = mediaFiles.map { f ->
            CinemaPlaylistItem(
                id = "$torrentId:${f.index}",
                title = f.name,
                subtitle = torrentName,
                streamUrl = client.streamFileUrl(torrentId, f.index),
                torrentId = torrentId,
                fileIndex = f.index,
                sizeBytes = f.length
            )
        }
        if (playlist.isEmpty()) return
        val startIdx = playlist.indexOfFirst { it.fileIndex == clickedFileIndex }.coerceAtLeast(0)
        // Fire immediate backend head+tail RAM prewarm so piece 0 & moov/cues are ready as ExoPlayer opens
        viewModelScope.launch {
            runCatching { client.prewarm(torrentId, clickedFileIndex) }
        }
        _uiState.update {
            it.copy(
                activeCinemaRequest = CinemaPlaybackRequest(
                    playlist = playlist,
                    startIndex = startIdx,
                    qualityVariants = qualityVariants,
                    activeQualityId = activeQualityId,
                    initialSeekMs = initialSeekMs,
                    relatedResults = relatedResults
                )
            )
        }
    }

    fun prewarmFile(torrentId: String, fileIndex: Int) {
        val client = currentApiClient() ?: return
        viewModelScope.launch {
            runCatching { client.prewarm(torrentId, fileIndex) }
        }
    }

    fun openCinemaForLocalFile(item: SharedFileItem, allLocalFiles: List<SharedFileItem>) {
        val videos = allLocalFiles.filter { isVideoFileName(it.name) }
        val list = videos.ifEmpty { listOf(item) }
        val playlist = list.map { f ->
            CinemaPlaylistItem(
                id = "local:${f.name}",
                title = f.name,
                subtitle = "Загрузки / MagFlow",
                streamUrl = f.uri.toString(),
                sizeBytes = f.sizeBytes
            )
        }
        val startIdx = playlist.indexOfFirst { it.title == item.name }.coerceAtLeast(0)
        _uiState.update { it.copy(activeCinemaRequest = CinemaPlaybackRequest(playlist, startIdx)) }
    }

    fun instantWatchFromTracker(
        result: TrackerSearchResult,
        resumePositionMs: Long = 0L
    ) {
        val allResults = _uiState.value.searchResults
        val variants = buildQualityVariants(result, allResults)
        val related = allResults
            .filter { it.id != result.id }
            .sortedByDescending { it.streamabilityScore() }
            .take(16)
        launchMagnetInCinema(
            magnetUri = result.magnetUri,
            displayTitle = result.title,
            qualityVariants = variants,
            activeQualityId = result.id,
            resumePositionMs = resumePositionMs,
            relatedResults = related
        )
    }

    fun switchQualityVariant(variant: CinemaQualityVariant, currentPositionMs: Long) {
        val currentReq = _uiState.value.activeCinemaRequest
        val currentVariants = currentReq?.qualityVariants.orEmpty()
        val currentRelated = currentReq?.relatedResults.orEmpty()
        launchMagnetInCinema(
            magnetUri = variant.magnetUri,
            displayTitle = "${variant.qualityLabel} • ${variant.title}",
            qualityVariants = currentVariants,
            activeQualityId = variant.id,
            resumePositionMs = currentPositionMs,
            relatedResults = currentRelated
        )
    }

    private fun launchMagnetInCinema(
        magnetUri: String,
        displayTitle: String,
        qualityVariants: List<CinemaQualityVariant>,
        activeQualityId: String?,
        resumePositionMs: Long,
        relatedResults: List<TrackerSearchResult> = emptyList()
    ) {
        viewModelScope.launch {
            val client = currentApiClient()
            if (client == null) {
                showMessage("Сначала настройте подключение к серверу")
                return@launch
            }
            _uiState.update { it.copy(preparingInstantWatchTitle = displayTitle) }
            try {
                // Boost magnet with 10 fast public UDP/HTTP trackers so peers & metadata resolve in 1-3s
                val boostedMagnet = MagnetBooster.boost(magnetUri)
                val created = client.addMagnet(boostedMagnet, sequential = true)
                _uiState.update { st ->
                    val list = if (st.torrents.any { it.id == created.id }) st.torrents else listOf(created) + st.torrents
                    st.copy(torrents = list)
                }

                // Fast 250ms polling (up to 25s) + automatic reannounce boost at 3.5s & 10s if metadata stalls
                var resolved: TorrentDetail? = null
                for (attempt in 0 until 100) {
                    val d = runCatching { client.getDetail(created.id) }.getOrNull()
                    if (d != null && d.files.isNotEmpty()) {
                        resolved = d
                        break
                    }
                    if (attempt == 14 || attempt == 40) {
                        runCatching { client.reannounce(created.id) }
                    }
                    delay(250)
                }

                _uiState.update { it.copy(preparingInstantWatchTitle = null) }

                if (resolved == null) {
                    showMessage("Метаданные ещё загружаются — попробуйте вариант 1080p/720p с большим числом сидов")
                    return@launch
                }

                val mediaFiles = resolved.files
                    .filter { it.isMedia || isVideoFileName(it.name) }
                    .sortedByDescending { it.length }
                val target = mediaFiles.firstOrNull() ?: resolved.files.maxByOrNull { it.length }
                if (target != null) {
                    runCatching { client.prewarm(resolved.id, target.index) }
                    openCinemaForTorrent(
                        torrentId = resolved.id,
                        torrentName = resolved.name,
                        files = resolved.files,
                        clickedFileIndex = target.index,
                        qualityVariants = qualityVariants,
                        activeQualityId = activeQualityId,
                        initialSeekMs = resumePositionMs,
                        relatedResults = relatedResults
                    )
                } else {
                    showMessage("В раздаче не найдено видеофайлов")
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(preparingInstantWatchTitle = null) }
                showMessage(e.localizedMessage ?: "Не удалось запустить поток")
            }
        }
    }

    fun closeCinema() {
        _uiState.update { it.copy(activeCinemaRequest = null) }
    }

    fun savePlaybackPosition(mediaId: String, positionMs: Long) {
        prefs.edit().putLong("pos_$mediaId", positionMs).apply()
    }

    fun loadPlaybackPosition(mediaId: String): Long = prefs.getLong("pos_$mediaId", 0L)

    fun isVideoFileName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf(
            "mp4", "mkv", "mov", "avi", "webm", "m4v", "ts", "m2ts", "mts",
            "flv", "wmv", "mpg", "mpeg", "vob", "ogv", "3gp", "3g2", "f4v", "asf", "rmvb"
        )
    }

    override fun onCleared() {
        super.onCleared()
        wsReconnectJob?.cancel()
        activeWebSocket?.close(1000, "Cleared")
    }
}
