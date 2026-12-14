import Foundation
import Observation
import UIKit

@Observable
@MainActor
final class TorrentStore {
    // MARK: - Server Connection State
    var profiles: [ServerProfile] = []
    var activeProfileID: UUID?
    var health: ServerHealth?
    var serverSettings: ServerSettings?
    var isConnected: Bool = false
    var connectionError: String?

    // MARK: - Torrents & Local iPhone Transfers
    var torrents: [TorrentSummary] = []
    var transfers: [String: LocalTransfer] = [:]
    var sharedFiles: [SharedFileItem] = []

    // MARK: - User Preferences
    var autoDownloadToPhone: Bool {
        didSet { UserDefaults.standard.set(autoDownloadToPhone, forKey: "pref.autoDownload") }
    }
    var turboParallelTransfer: Bool {
        didSet { UserDefaults.standard.set(turboParallelTransfer, forKey: "pref.turboParallel") }
    }
    var allowCellularTransfer: Bool {
        didSet { UserDefaults.standard.set(allowCellularTransfer, forKey: "pref.allowCellular") }
    }

    // MARK: - Clipboard & Sheet State
    var detectedClipboardMagnet: String?
    var pendingMagnetForSheet: String = ""
    var showAddMagnetSheet: Bool = false
    var toastMessage: String?

    // MARK: - Trackers Search & Cinema Player State
    var trackerSources: [TrackerSource] = []
    var searchResults: [TrackerSearchResult] = []
    var searchSourceStatuses: [TrackerSourceStatus] = []
    var isSearchingTrackers: Bool = false
    var lastSearchQuery: String = ""
    var activeCinemaRequest: CinemaPlaybackRequest?
    var preparingInstantWatchTitle: String?

    private var autoDownloadQueuedIDs: Set<String> = []
    private var autoDownloadedCompletedIDs: Set<String> = []
    private var wsTask: Task<Void, Never>?

    var activeProfile: ServerProfile? {
        profiles.first(where: { $0.id == activeProfileID }) ?? profiles.first
    }

    var apiClient: APIClient? {
        guard let profile = activeProfile else { return nil }
        let token = KeychainService.loadToken(for: profile.id)
        return APIClient(baseURLString: profile.baseURL, apiToken: token)
    }

    var totalServerDownloadBps: UInt64 {
        torrents.reduce(0) { $0 + $1.downloadBps }
    }

    var totalServerUploadBps: UInt64 {
        torrents.reduce(0) { $0 + $1.uploadBps }
    }

    var totalRamCacheBytes: UInt64 {
        torrents.reduce(0) { $0 + $1.ramCacheUsedBytes }
    }

    var totalActiveStreams: Int {
        torrents.reduce(0) { $0 + $1.activeStreams }
    }

    var activePhoneTransfers: [LocalTransfer] {
        transfers.values
            .filter { $0.state == .downloading || $0.state == .queued }
            .sorted { $0.fileName < $1.fileName }
    }

    init() {
        self.autoDownloadToPhone = UserDefaults.standard.object(forKey: "pref.autoDownload") as? Bool ?? false
        self.turboParallelTransfer = UserDefaults.standard.object(forKey: "pref.turboParallel") as? Bool ?? true
        self.allowCellularTransfer = UserDefaults.standard.object(forKey: "pref.allowCellular") as? Bool ?? true

        loadProfiles()
        loadTrackerSources()
        refreshSharedFiles()
        wireDownloadCallbacks()
        connectAndStartWebSocket()
    }

    // MARK: - Profile Persistence

    private func loadProfiles() {
        if let data = UserDefaults.standard.data(forKey: "server.profiles"),
           let decoded = try? JSONDecoder().decode([ServerProfile].self, from: data),
           !decoded.isEmpty {
            profiles = decoded
        } else {
            let defaultProfile = ServerProfile(
                name: "Мой Rust-сервер",
                baseURL: "http://e1.aurorix.net:20323",
                isDefault: true
            )
            profiles = [defaultProfile]
            KeychainService.saveToken("my-secret-token", for: defaultProfile.id)
            saveProfiles()
        }
        if let savedID = UserDefaults.standard.string(forKey: "server.activeID"),
           let uuid = UUID(uuidString: savedID),
           profiles.contains(where: { $0.id == uuid }) {
            activeProfileID = uuid
        } else {
            activeProfileID = profiles.first?.id
        }
    }

    func saveProfiles() {
        if let data = try? JSONEncoder().encode(profiles) {
            UserDefaults.standard.set(data, forKey: "server.profiles")
        }
        if let activeProfileID {
            UserDefaults.standard.set(activeProfileID.uuidString, forKey: "server.activeID")
        }
    }

    func upsertProfile(_ profile: ServerProfile, token: String) {
        if let idx = profiles.firstIndex(where: { $0.id == profile.id }) {
            profiles[idx] = profile
        } else {
            profiles.append(profile)
        }
        KeychainService.saveToken(token, for: profile.id)
        activeProfileID = profile.id
        saveProfiles()
        connectAndStartWebSocket()
    }

    func selectProfile(_ profile: ServerProfile) {
        activeProfileID = profile.id
        saveProfiles()
        connectAndStartWebSocket()
    }

    func deleteProfile(_ profile: ServerProfile) {
        KeychainService.deleteToken(for: profile.id)
        profiles.removeAll { $0.id == profile.id }
        if activeProfileID == profile.id {
            activeProfileID = profiles.first?.id
        }
        saveProfiles()
        connectAndStartWebSocket()
    }

    // MARK: - Connection & Live WebSocket Stream

    func connectAndStartWebSocket() {
        wsTask?.cancel()
        Task { await refreshAll() }

        wsTask = Task { [weak self] in
            var backoffSeconds: UInt64 = 1
            while !Task.isCancelled {
                guard let self, let wsURL = self.apiClient?.webSocketURL() else {
                    try? await Task.sleep(nanoseconds: 3_000_000_000)
                    continue
                }
                let session = URLSession(configuration: .default)
                let socket = session.webSocketTask(with: wsURL)
                socket.resume()

                do {
                    backoffSeconds = 1
                    while !Task.isCancelled {
                        let msg = try await socket.receive()
                        self.isConnected = true
                        self.connectionError = nil
                        if case .string(let text) = msg, let data = text.data(using: .utf8) {
                            if let event = try? JSONDecoder().decode(ServerWSEvent.self, from: data) {
                                self.handleWSEvent(event)
                            }
                        }
                    }
                } catch {
                    self.isConnected = false
                    socket.cancel(with: .goingAway, reason: nil)
                    try? await Task.sleep(nanoseconds: backoffSeconds * 1_000_000_000)
                    backoffSeconds = min(backoffSeconds * 2, 15)
                }
            }
        }
    }

    func refreshAll() async {
        guard let client = apiClient else { return }
        do {
            async let h = client.health()
            async let list = client.listTorrents()
            async let s = client.getSettings()
            let (healthRes, listRes, settingsRes) = try await (h, list, s)
            health = healthRes
            torrents = listRes
            serverSettings = settingsRes
            isConnected = true
            connectionError = nil
        } catch {
            isConnected = false
            connectionError = error.localizedDescription
        }
    }

    private func handleWSEvent(_ event: ServerWSEvent) {
        switch event {
        case .snapshot(let list):
            torrents = list
        case .progress(let updated):
            if let idx = torrents.firstIndex(where: { $0.id == updated.id }) {
                torrents[idx] = updated
            } else {
                torrents.insert(updated, at: 0)
            }
        case .metadataReady(let id, let name, let count):
            showToast("Готов к передаче: \(name) (\(count) ф.)")
            if (autoDownloadToPhone || autoDownloadQueuedIDs.contains(id)),
               !autoDownloadedCompletedIDs.contains(id) {
                autoDownloadedCompletedIDs.insert(id)
                Task { await pullTorrentToPhone(torrentId: id) }
            }
        case .completed(_, let name):
            showToast("В RAM-кэше: \(name)")
        case .removed(let id):
            torrents.removeAll { $0.id == id }
        case .error(_, let message):
            showToast("Ошибка: \(message)")
        case .unknown:
            break
        }
    }

    // MARK: - Torrent Actions

    func addMagnet(uri: String, sequential: Bool, autoPullToPhone: Bool) async throws {
        guard let client = apiClient else { throw APIError.invalidURL }
        let boosted = MagnetBooster.boost(uri)
        let created = try await client.addMagnet(uri: boosted, sequential: sequential)
        if !torrents.contains(where: { $0.id == created.id }) {
            torrents.insert(created, at: 0)
        }
        if autoPullToPhone {
            autoDownloadQueuedIDs.insert(created.id)
        }
        detectedClipboardMagnet = nil
        showToast("Подключено к рою: \(created.name)")
        if autoPullToPhone && created.isReadyForPhone && !autoDownloadedCompletedIDs.contains(created.id) {
            autoDownloadedCompletedIDs.insert(created.id)
            await pullTorrentToPhone(torrentId: created.id)
        }
    }

    func addTorrentFile(url: URL, sequential: Bool, autoPullToPhone: Bool) async throws {
        guard let client = apiClient else { throw APIError.invalidURL }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let data = try Data(contentsOf: url)
        let created = try await client.uploadTorrentFile(data: data, fileName: url.lastPathComponent, sequential: sequential)
        if !torrents.contains(where: { $0.id == created.id }) {
            torrents.insert(created, at: 0)
        }
        if autoPullToPhone {
            autoDownloadQueuedIDs.insert(created.id)
        }
        showToast("Готов к прямой передаче: \(created.name)")
        if autoPullToPhone && !autoDownloadedCompletedIDs.contains(created.id) {
            autoDownloadedCompletedIDs.insert(created.id)
            await pullTorrentToPhone(torrentId: created.id)
        }
    }

    func togglePause(torrent: TorrentSummary) async {
        guard let client = apiClient else { return }
        do {
            if torrent.status == .paused {
                try await client.resume(id: torrent.id)
            } else {
                try await client.pause(id: torrent.id)
            }
            await refreshAll()
        } catch {
            showToast(error.localizedDescription)
        }
    }

    func reannounce(id: String) async {
        guard let client = apiClient else { return }
        do {
            try await client.reannounce(id: id)
            showToast("Запрошены свежие пиры у трекеров и DHT")
        } catch {
            showToast(error.localizedDescription)
        }
    }

    func purgeCache(id: String) async {
        guard let client = apiClient else { return }
        do {
            let res = try await client.purgeCache(id: id)
            showToast("RAM очищен: освобождено \(Formatters.bytes(res.freedBytes))")
        } catch {
            showToast(error.localizedDescription)
        }
    }

    func addTrackersOrPeers(id: String, rawText: String) async {
        guard let client = apiClient else { return }
        let lines = rawText
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        let trackers = lines.filter { $0.hasPrefix("udp://") || $0.hasPrefix("http://") || $0.hasPrefix("https://") }
        let peers = lines.filter { !$0.contains("://") && $0.contains(":") }
        do {
            let res = try await client.addTrackersOrPeers(id: id, trackers: trackers, peers: peers)
            showToast("Добавлено трекеров: \(res.addedTrackers), пиров: \(res.addedPeers)")
        } catch {
            showToast(error.localizedDescription)
        }
    }

    func deleteTorrent(id: String, deleteFilesOnServer: Bool) async {
        guard let client = apiClient else { return }
        do {
            try await client.deleteTorrent(id: id, deleteFiles: deleteFilesOnServer)
            torrents.removeAll { $0.id == id }
        } catch {
            showToast(error.localizedDescription)
        }
    }

    func saveServerSettings(_ updated: ServerSettings) async {
        guard let client = apiClient else { return }
        do {
            serverSettings = try await client.updateSettings(updated)
            showToast("Настройки сервера применены")
        } catch {
            showToast(error.localizedDescription)
        }
    }

    // MARK: - Direct High-Speed Transfer & Live Streaming to iPhone

    func streamURL(torrentId: String, fileIndex: Int) -> URL? {
        apiClient?.streamFileURL(torrentId: torrentId, fileIndex: fileIndex)
    }

    func playlistURL(torrentId: String) -> URL? {
        apiClient?.playlistM3uURL(torrentId: torrentId)
    }

    func downloadFileToPhone(torrentId: String, file: TorrentFileInfo) {
        guard let url = apiClient?.fileDownloadURL(torrentId: torrentId, fileIndex: file.index) else { return }
        let transferID = "\(torrentId):\(file.index)"
        BackgroundDownloadManager.shared.startDownload(
            id: transferID,
            torrentId: torrentId,
            fileIndex: file.index,
            fileName: file.name,
            expectedSize: Int64(file.length),
            url: url,
            turboParallel: turboParallelTransfer,
            allowCellular: allowCellularTransfer
        )
        showToast("Прямая загрузка в «Файлы»: \(file.name)")
    }

    func downloadSelectedFilesToPhone(torrentId: String, files: [TorrentFileInfo]) {
        let selected = files.filter { $0.selected && $0.length > 0 }
        guard !selected.isEmpty else {
            showToast("Нет выбранных файлов")
            return
        }
        for f in selected {
            downloadFileToPhone(torrentId: torrentId, file: f)
        }
    }

    func downloadArchiveToPhone(torrentId: String, torrentName: String) {
        guard let url = apiClient?.archiveDownloadURL(torrentId: torrentId) else { return }
        let transferID = "\(torrentId):zip"
        BackgroundDownloadManager.shared.startDownload(
            id: transferID,
            torrentId: torrentId,
            fileIndex: nil,
            fileName: "\(torrentName).zip",
            expectedSize: 0,
            url: url,
            turboParallel: false,
            allowCellular: allowCellularTransfer
        )
        showToast("Потоковый ZIP прямо в «Файлы»...")
    }

    func pullTorrentToPhone(torrentId: String) async {
        guard let client = apiClient else { return }
        guard let detail = try? await client.getDetail(id: torrentId) else { return }
        let readyFiles = detail.files.filter { $0.selected && $0.length > 0 }
        if readyFiles.count == 1, let single = readyFiles.first {
            downloadFileToPhone(torrentId: torrentId, file: single)
        } else if readyFiles.count > 1 && readyFiles.count <= 5 {
            for f in readyFiles {
                downloadFileToPhone(torrentId: torrentId, file: f)
            }
        } else if !readyFiles.isEmpty {
            downloadArchiveToPhone(torrentId: torrentId, torrentName: detail.name)
        }
    }

    func cancelPhoneTransfer(id: String) {
        BackgroundDownloadManager.shared.cancelDownload(id: id)
    }

    // MARK: - Shared Local Files & Clipboard

    func refreshSharedFiles() {
        sharedFiles = SharedFilesManager.shared.listFiles()
    }

    func checkClipboardForMagnet() {
        guard UIPasteboard.general.hasStrings,
              let str = UIPasteboard.general.string?.trimmingCharacters(in: .whitespacesAndNewlines),
              str.lowercased().hasPrefix("magnet:?xt=urn:btih:") else {
            return
        }
        detectedClipboardMagnet = str
    }

    func handleIncomingMagnetURL(_ url: URL) {
        if url.scheme?.lowercased() == "magnet" {
            pendingMagnetForSheet = url.absoluteString
            showAddMagnetSheet = true
        }
    }

    func showToast(_ message: String) {
        toastMessage = message
        Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            if toastMessage == message {
                toastMessage = nil
            }
        }
    }

    // MARK: - Tracker Search & JSON Import ("Paste JSON & Go")

    private func loadTrackerSources() {
        let savedVersion = UserDefaults.standard.integer(forKey: "tracker.presets.version")
        if let data = UserDefaults.standard.data(forKey: "tracker.sources"),
           let decoded = try? JSONDecoder().decode([TrackerSource].self, from: data),
           !decoded.isEmpty {
            let effectiveVersion = savedVersion > 0 ? savedVersion : 1
            let migrated = TrackerPresets.migrateLegacySources(decoded, savedVersion: effectiveVersion)
            trackerSources = migrated
            if migrated != decoded || effectiveVersion < TrackerPresets.currentPresetsVersion {
                saveTrackerSources()
            }
        } else {
            trackerSources = TrackerPresets.defaultSources()
            saveTrackerSources()
        }
    }

    private func saveTrackerSources() {
        if let data = try? JSONEncoder().encode(trackerSources) {
            UserDefaults.standard.set(data, forKey: "tracker.sources")
            UserDefaults.standard.set(TrackerPresets.currentPresetsVersion, forKey: "tracker.presets.version")
        }
    }

    func searchTrackers(query: String) async {
        let clean = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        guard trackerSources.contains(where: \.enabled) else {
            showToast("Включите хотя бы один трекер или вставьте JSON")
            return
        }
        isSearchingTrackers = true
        lastSearchQuery = clean
        searchSourceStatuses = []
        let batch = await TrackerSearchService.shared.searchAll(query: clean, sources: trackerSources)
        searchResults = batch.results
        searchSourceStatuses = batch.statuses
        isSearchingTrackers = false
    }

    func importTrackersFromJSON(_ raw: String, replaceExisting: Bool) -> String? {
        do {
            let incoming = try TrackerJsonParser.parseFlexibleJSON(raw)
            if replaceExisting {
                trackerSources = incoming
            } else {
                var merged = trackerSources
                for item in incoming {
                    if let idx = merged.firstIndex(where: {
                        $0.name.caseInsensitiveCompare(item.name) == .orderedSame &&
                        $0.url.caseInsensitiveCompare(item.url) == .orderedSame
                    }) {
                        merged[idx] = item
                    } else {
                        merged.insert(item, at: 0)
                    }
                }
                trackerSources = merged
            }
            saveTrackerSources()
            showToast("Подключено трекеров из JSON: \(incoming.count)")
            return nil
        } catch {
            return error.localizedDescription
        }
    }

    func importTrackersFromURL(_ urlString: String, replaceExisting: Bool) async -> String? {
        do {
            let raw = try await TrackerSearchService.shared.fetchRemoteJSON(urlString: urlString)
            return importTrackersFromJSON(raw, replaceExisting: replaceExisting)
        } catch {
            return "Не удалось загрузить JSON: \(error.localizedDescription)"
        }
    }

    func toggleTrackerSource(id: String, enabled: Bool) {
        if let idx = trackerSources.firstIndex(where: { $0.id == id }) {
            trackerSources[idx].enabled = enabled
            saveTrackerSources()
        }
    }

    func deleteTrackerSource(id: String) {
        trackerSources.removeAll { $0.id == id }
        saveTrackerSources()
    }

    func resetDefaultTrackers() {
        trackerSources = TrackerPresets.defaultSources()
        saveTrackerSources()
        showToast("Трекеры по умолчанию восстановлены")
    }

    // MARK: - Built-in Cinema Video Player & Resume Persistence

    func openCinemaForTorrent(
        torrentId: String,
        torrentName: String,
        files: [TorrentFileInfo],
        clickedFileIndex: Int,
        qualityVariants: [CinemaQualityVariant] = [],
        activeQualityId: String? = nil,
        initialSeekSeconds: Double = 0
    ) {
        let media = files.filter { $0.isMedia || isVideoFileName($0.name) }
        let targetList = media.isEmpty ? files.filter { $0.index == clickedFileIndex } : media
        let playlist: [CinemaPlaylistItem] = targetList.compactMap { f in
            guard let url = streamURL(torrentId: torrentId, fileIndex: f.index) else { return nil }
            return CinemaPlaylistItem(
                id: "\(torrentId):\(f.index)",
                title: f.name,
                subtitle: torrentName,
                streamURL: url,
                torrentId: torrentId,
                fileIndex: f.index,
                sizeBytes: f.length
            )
        }
        guard !playlist.isEmpty else { return }
        let startIdx = playlist.firstIndex(where: { $0.fileIndex == clickedFileIndex }) ?? 0
        activeCinemaRequest = CinemaPlaybackRequest(
            playlist: playlist,
            startIndex: startIdx,
            qualityVariants: qualityVariants,
            activeQualityId: activeQualityId,
            initialSeekSeconds: initialSeekSeconds
        )
    }

    func openCinemaForLocalFile(_ item: SharedFileItem) {
        let videos = sharedFiles.filter { isVideoFileName($0.name) }
        let list = videos.isEmpty ? [item] : videos
        let playlist = list.map { f in
            CinemaPlaylistItem(
                id: "local:\(f.name)",
                title: f.name,
                subtitle: "Файлы / MagFlow",
                streamURL: f.url,
                torrentId: nil,
                fileIndex: nil,
                sizeBytes: UInt64(max(0, f.sizeBytes))
            )
        }
        let startIdx = playlist.firstIndex(where: { $0.title == item.name }) ?? 0
        activeCinemaRequest = CinemaPlaybackRequest(playlist: playlist, startIndex: startIdx)
    }

    func instantWatchFromTracker(_ result: TrackerSearchResult, resumeSeconds: Double = 0) async {
        let variants = buildQualityVariants(selected: result, allResults: searchResults)
        await launchMagnetInCinema(
            magnetUri: result.magnetUri,
            displayTitle: result.title,
            qualityVariants: variants,
            activeQualityId: result.id,
            resumeSeconds: resumeSeconds
        )
    }

    func switchQualityVariant(_ variant: CinemaQualityVariant, resumeSeconds: Double) async {
        let currentVariants = activeCinemaRequest?.qualityVariants ?? []
        await launchMagnetInCinema(
            magnetUri: variant.magnetUri,
            displayTitle: "\(variant.qualityLabel) • \(variant.title)",
            qualityVariants: currentVariants,
            activeQualityId: variant.id,
            resumeSeconds: resumeSeconds
        )
    }

    private func launchMagnetInCinema(
        magnetUri: String,
        displayTitle: String,
        qualityVariants: [CinemaQualityVariant],
        activeQualityId: String?,
        resumeSeconds: Double
    ) async {
        guard let client = apiClient else {
            showToast("Сначала настройте подключение к серверу")
            return
        }
        preparingInstantWatchTitle = displayTitle
        defer { preparingInstantWatchTitle = nil }

        do {
            let boosted = MagnetBooster.boost(magnetUri)
            let created = try await client.addMagnet(uri: boosted, sequential: true)
            if !torrents.contains(where: { $0.id == created.id }) {
                torrents.insert(created, at: 0)
            }

            var resolved: TorrentDetail?
            for attempt in 0..<100 {
                if let d = try? await client.getDetail(id: created.id), !d.files.isEmpty {
                    resolved = d
                    break
                }
                if attempt == 14 || attempt == 40 {
                    try? await client.reannounce(id: created.id)
                }
                try? await Task.sleep(nanoseconds: 250_000_000)
            }

            guard let resolved else {
                showToast("Метаданные ещё загружаются — попробуйте вариант 1080p/720p с большим числом сидов")
                return
            }

            let mediaFiles = resolved.files
                .filter { $0.isMedia || isVideoFileName($0.name) }
                .sorted { $0.length > $1.length }
            if let target = mediaFiles.first ?? resolved.files.max(by: { $0.length < $1.length }) {
                openCinemaForTorrent(
                    torrentId: resolved.id,
                    torrentName: resolved.name,
                    files: resolved.files,
                    clickedFileIndex: target.index,
                    qualityVariants: qualityVariants,
                    activeQualityId: activeQualityId,
                    initialSeekSeconds: resumeSeconds
                )
            } else {
                showToast("В раздаче не найдено видеофайлов")
            }
        } catch {
            showToast(error.localizedDescription)
        }
    }

    func savePlaybackPosition(mediaId: String, seconds: Double) {
        UserDefaults.standard.set(seconds, forKey: "cinema.pos.\(mediaId)")
    }

    func loadPlaybackPosition(mediaId: String) -> Double {
        UserDefaults.standard.double(forKey: "cinema.pos.\(mediaId)")
    }

    func isVideoFileName(_ name: String) -> Bool {
        let ext = (name as NSString).pathExtension.lowercased()
        return [
            "mp4", "mov", "m4v", "mkv", "avi", "webm", "ts", "m2ts", "mts",
            "flv", "wmv", "mpg", "mpeg", "vob", "ogv", "3gp", "3g2", "f4v", "asf", "rmvb"
        ].contains(ext)
    }

    private func wireDownloadCallbacks() {
        BackgroundDownloadManager.shared.onTransferUpdate = { [weak self] transfer in
            Task { @MainActor in
                self?.transfers[transfer.id] = transfer
            }
        }
        BackgroundDownloadManager.shared.onFileSaved = { [weak self] _ in
            Task { @MainActor in
                self?.refreshSharedFiles()
            }
        }
    }
}
