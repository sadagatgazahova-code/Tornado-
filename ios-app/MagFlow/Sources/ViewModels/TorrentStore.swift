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

    var activePhoneTransfers: [LocalTransfer] {
        transfers.values
            .filter { $0.state == .downloading || $0.state == .queued }
            .sorted { $0.fileName < $1.fileName }
    }

    init() {
        self.autoDownloadToPhone = UserDefaults.standard.object(forKey: "pref.autoDownload") as? Bool ?? true
        self.turboParallelTransfer = UserDefaults.standard.object(forKey: "pref.turboParallel") as? Bool ?? true
        self.allowCellularTransfer = UserDefaults.standard.object(forKey: "pref.allowCellular") as? Bool ?? true

        loadProfiles()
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
                baseURL: "http://192.168.1.100:8080",
                isDefault: true
            )
            profiles = [defaultProfile]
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
        case .metadataReady(_, let name, let count):
            showToast("Метаданные получены: \(name) (\(count) ф.)")
        case .completed(let id, let name):
            showToast("Сервер завершил: \(name)")
            if (autoDownloadToPhone || autoDownloadQueuedIDs.contains(id)),
               !autoDownloadedCompletedIDs.contains(id) {
                autoDownloadedCompletedIDs.insert(id)
                Task { await pullTorrentToPhone(torrentId: id) }
            }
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
        let created = try await client.addMagnet(uri: uri, sequential: sequential)
        if !torrents.contains(where: { $0.id == created.id }) {
            torrents.insert(created, at: 0)
        }
        if autoPullToPhone {
            autoDownloadQueuedIDs.insert(created.id)
        }
        detectedClipboardMagnet = nil
        showToast("Отправлено на сервер: \(created.name)")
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
        showToast("Торрент загружен: \(created.name)")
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
            showToast("Настройки сервера сохранены")
        } catch {
            showToast(error.localizedDescription)
        }
    }

    // MARK: - Direct High-Speed Transfer to iPhone Shared Files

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
        showToast("Скачивание в «Файлы»: \(file.name)")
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
        showToast("Передача архива в «Файлы»...")
    }

    /// Automatically pulls a completed torrent's file(s) from the Rust server directly to iPhone Files.
    func pullTorrentToPhone(torrentId: String) async {
        guard let client = apiClient else { return }
        guard let detail = try? await client.getDetail(id: torrentId) else { return }
        let readyFiles = detail.files.filter { $0.selected && $0.readyForIphone }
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
