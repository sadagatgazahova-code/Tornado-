import Foundation

// MARK: - Server DTOs (1:1 contract with rust-torrent-server Zero-Disk Relay)

enum TorrentStatus: String, Codable, Hashable {
    case fetchingMetadata = "fetching_metadata"
    case ready
    case streaming
    case checking
    case downloading
    case seeding
    case paused
    case error

    var titleRu: String {
        switch self {
        case .fetchingMetadata: return "Поиск метаданных"
        case .ready: return "Готов к прямой передаче"
        case .streaming: return "Прямой поток (RAM)"
        case .checking: return "Проверка хэша"
        case .downloading: return "Кэширование в RAM"
        case .seeding: return "В RAM-кэше"
        case .paused: return "Пауза"
        case .error: return "Ошибка"
        }
    }
}

struct TorrentSummary: Codable, Identifiable, Hashable {
    let id: String
    let name: String
    let status: TorrentStatus
    let progress: Double
    let totalBytes: UInt64
    let downloadedBytes: UInt64
    let uploadedBytes: UInt64
    let downloadBps: UInt64
    let uploadBps: UInt64
    let etaSecs: UInt64?
    let activePeers: Int
    let knownPeers: Int
    let seeders: UInt32
    let leechers: UInt32
    let sequential: Bool
    let fileCount: Int
    let addedAt: UInt64
    let error: String?
    let ramCacheUsedBytes: UInt64
    let activeStreams: Int

    enum CodingKeys: String, CodingKey {
        case id, name, status, progress, seeders, leechers, sequential, error
        case totalBytes = "total_bytes"
        case downloadedBytes = "downloaded_bytes"
        case uploadedBytes = "uploaded_bytes"
        case downloadBps = "download_bps"
        case uploadBps = "upload_bps"
        case etaSecs = "eta_secs"
        case activePeers = "active_peers"
        case knownPeers = "known_peers"
        case fileCount = "file_count"
        case addedAt = "added_at"
        case ramCacheUsedBytes = "ram_cache_used_bytes"
        case activeStreams = "active_streams"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        status = (try? c.decode(TorrentStatus.self, forKey: .status)) ?? .ready
        progress = try c.decodeIfPresent(Double.self, forKey: .progress) ?? 0
        totalBytes = try c.decodeIfPresent(UInt64.self, forKey: .totalBytes) ?? 0
        downloadedBytes = try c.decodeIfPresent(UInt64.self, forKey: .downloadedBytes) ?? 0
        uploadedBytes = try c.decodeIfPresent(UInt64.self, forKey: .uploadedBytes) ?? 0
        downloadBps = try c.decodeIfPresent(UInt64.self, forKey: .downloadBps) ?? 0
        uploadBps = try c.decodeIfPresent(UInt64.self, forKey: .uploadBps) ?? 0
        etaSecs = try c.decodeIfPresent(UInt64.self, forKey: .etaSecs)
        activePeers = try c.decodeIfPresent(Int.self, forKey: .activePeers) ?? 0
        knownPeers = try c.decodeIfPresent(Int.self, forKey: .knownPeers) ?? 0
        seeders = try c.decodeIfPresent(UInt32.self, forKey: .seeders) ?? 0
        leechers = try c.decodeIfPresent(UInt32.self, forKey: .leechers) ?? 0
        sequential = try c.decodeIfPresent(Bool.self, forKey: .sequential) ?? true
        fileCount = try c.decodeIfPresent(Int.self, forKey: .fileCount) ?? 0
        addedAt = try c.decodeIfPresent(UInt64.self, forKey: .addedAt) ?? 0
        error = try c.decodeIfPresent(String.self, forKey: .error)
        ramCacheUsedBytes = try c.decodeIfPresent(UInt64.self, forKey: .ramCacheUsedBytes) ?? 0
        activeStreams = try c.decodeIfPresent(Int.self, forKey: .activeStreams) ?? 0
    }

    var isReadyForPhone: Bool {
        fileCount > 0 && (status == .ready || status == .streaming || status == .seeding || status == .downloading)
    }
}

struct TorrentFileInfo: Codable, Identifiable, Hashable {
    let index: Int
    let path: String
    let name: String
    let length: UInt64
    let downloadedBytes: UInt64
    let progress: Double
    let selected: Bool
    let readyForIphone: Bool
    let isMedia: Bool

    var id: Int { index }

    enum CodingKeys: String, CodingKey {
        case index, path, name, length, progress, selected
        case downloadedBytes = "downloaded_bytes"
        case readyForIphone = "ready_for_iphone"
        case isMedia = "is_media"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        index = try c.decode(Int.self, forKey: .index)
        path = try c.decode(String.self, forKey: .path)
        name = try c.decode(String.self, forKey: .name)
        length = try c.decodeIfPresent(UInt64.self, forKey: .length) ?? 0
        downloadedBytes = try c.decodeIfPresent(UInt64.self, forKey: .downloadedBytes) ?? 0
        progress = try c.decodeIfPresent(Double.self, forKey: .progress) ?? 0
        selected = try c.decodeIfPresent(Bool.self, forKey: .selected) ?? true
        readyForIphone = try c.decodeIfPresent(Bool.self, forKey: .readyForIphone) ?? (length > 0)
        isMedia = try c.decodeIfPresent(Bool.self, forKey: .isMedia) ?? false
    }
}

struct PeerSnapshot: Codable, Identifiable, Hashable {
    let addr: String
    let client: String
    let downloadedBytes: UInt64
    let uploadedBytes: UInt64

    var id: String { addr }

    enum CodingKeys: String, CodingKey {
        case addr, client
        case downloadedBytes = "downloaded_bytes"
        case uploadedBytes = "uploaded_bytes"
    }
}

struct TrackerStatus: Codable, Identifiable, Hashable {
    let url: String
    let status: String
    let peersFound: Int
    let seeders: UInt32
    let leechers: UInt32

    var id: String { url }

    enum CodingKeys: String, CodingKey {
        case url, status, seeders, leechers
        case peersFound = "peers_found"
    }
}

struct TorrentDetail: Codable, Identifiable, Hashable {
    let id: String
    let name: String
    let status: TorrentStatus
    let progress: Double
    let totalBytes: UInt64
    let downloadedBytes: UInt64
    let uploadedBytes: UInt64
    let downloadBps: UInt64
    let uploadBps: UInt64
    let etaSecs: UInt64?
    let activePeers: Int
    let knownPeers: Int
    let seeders: UInt32
    let leechers: UInt32
    let sequential: Bool
    let fileCount: Int
    let addedAt: UInt64
    let error: String?
    let ramCacheUsedBytes: UInt64
    let activeStreams: Int

    let magnetUri: String
    let pieceCount: Int
    let pieceLength: UInt32
    let verifiedPieces: Int
    let pieceStates: [UInt8]
    let files: [TorrentFileInfo]
    let peers: [PeerSnapshot]
    let trackers: [TrackerStatus]

    enum CodingKeys: String, CodingKey {
        case id, name, status, progress, seeders, leechers, sequential, error
        case files, peers, trackers
        case totalBytes = "total_bytes"
        case downloadedBytes = "downloaded_bytes"
        case uploadedBytes = "uploaded_bytes"
        case downloadBps = "download_bps"
        case uploadBps = "upload_bps"
        case etaSecs = "eta_secs"
        case activePeers = "active_peers"
        case knownPeers = "known_peers"
        case fileCount = "file_count"
        case addedAt = "added_at"
        case ramCacheUsedBytes = "ram_cache_used_bytes"
        case activeStreams = "active_streams"
        case magnetUri = "magnet_uri"
        case pieceCount = "piece_count"
        case pieceLength = "piece_length"
        case verifiedPieces = "verified_pieces"
        case pieceStates = "piece_states"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        status = (try? c.decode(TorrentStatus.self, forKey: .status)) ?? .ready
        progress = try c.decodeIfPresent(Double.self, forKey: .progress) ?? 0
        totalBytes = try c.decodeIfPresent(UInt64.self, forKey: .totalBytes) ?? 0
        downloadedBytes = try c.decodeIfPresent(UInt64.self, forKey: .downloadedBytes) ?? 0
        uploadedBytes = try c.decodeIfPresent(UInt64.self, forKey: .uploadedBytes) ?? 0
        downloadBps = try c.decodeIfPresent(UInt64.self, forKey: .downloadBps) ?? 0
        uploadBps = try c.decodeIfPresent(UInt64.self, forKey: .uploadBps) ?? 0
        etaSecs = try c.decodeIfPresent(UInt64.self, forKey: .etaSecs)
        activePeers = try c.decodeIfPresent(Int.self, forKey: .activePeers) ?? 0
        knownPeers = try c.decodeIfPresent(Int.self, forKey: .knownPeers) ?? 0
        seeders = try c.decodeIfPresent(UInt32.self, forKey: .seeders) ?? 0
        leechers = try c.decodeIfPresent(UInt32.self, forKey: .leechers) ?? 0
        sequential = try c.decodeIfPresent(Bool.self, forKey: .sequential) ?? true
        fileCount = try c.decodeIfPresent(Int.self, forKey: .fileCount) ?? 0
        addedAt = try c.decodeIfPresent(UInt64.self, forKey: .addedAt) ?? 0
        error = try c.decodeIfPresent(String.self, forKey: .error)
        ramCacheUsedBytes = try c.decodeIfPresent(UInt64.self, forKey: .ramCacheUsedBytes) ?? 0
        activeStreams = try c.decodeIfPresent(Int.self, forKey: .activeStreams) ?? 0
        magnetUri = try c.decodeIfPresent(String.self, forKey: .magnetUri) ?? ""
        pieceCount = try c.decodeIfPresent(Int.self, forKey: .pieceCount) ?? 0
        pieceLength = try c.decodeIfPresent(UInt32.self, forKey: .pieceLength) ?? 0
        verifiedPieces = try c.decodeIfPresent(Int.self, forKey: .verifiedPieces) ?? 0
        pieceStates = try c.decodeIfPresent([UInt8].self, forKey: .pieceStates) ?? []
        files = try c.decodeIfPresent([TorrentFileInfo].self, forKey: .files) ?? []
        peers = try c.decodeIfPresent([PeerSnapshot].self, forKey: .peers) ?? []
        trackers = try c.decodeIfPresent([TrackerStatus].self, forKey: .trackers) ?? []
    }
}

struct ServerHealth: Codable, Equatable {
    let status: String
    let version: String
    let uptimeSecs: UInt64
    let dhtNodes: Int
    let activeTorrents: Int
    let totalDownloadBps: UInt64
    let totalUploadBps: UInt64
    let downloadDir: String
    let freeDiskBytes: UInt64
    let zeroDiskMode: Bool
    let ramCacheUsedBytes: UInt64
    let ramCacheLimitBytes: UInt64
    let activeStreams: Int

    enum CodingKeys: String, CodingKey {
        case status, version
        case uptimeSecs = "uptime_secs"
        case dhtNodes = "dht_nodes"
        case activeTorrents = "active_torrents"
        case totalDownloadBps = "total_download_bps"
        case totalUploadBps = "total_upload_bps"
        case downloadDir = "download_dir"
        case freeDiskBytes = "free_disk_bytes"
        case zeroDiskMode = "zero_disk_mode"
        case ramCacheUsedBytes = "ram_cache_used_bytes"
        case ramCacheLimitBytes = "ram_cache_limit_bytes"
        case activeStreams = "active_streams"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        status = try c.decode(String.self, forKey: .status)
        version = try c.decodeIfPresent(String.self, forKey: .version) ?? "1.0.0"
        uptimeSecs = try c.decodeIfPresent(UInt64.self, forKey: .uptimeSecs) ?? 0
        dhtNodes = try c.decodeIfPresent(Int.self, forKey: .dhtNodes) ?? 0
        activeTorrents = try c.decodeIfPresent(Int.self, forKey: .activeTorrents) ?? 0
        totalDownloadBps = try c.decodeIfPresent(UInt64.self, forKey: .totalDownloadBps) ?? 0
        totalUploadBps = try c.decodeIfPresent(UInt64.self, forKey: .totalUploadBps) ?? 0
        downloadDir = try c.decodeIfPresent(String.self, forKey: .downloadDir) ?? "RAM"
        freeDiskBytes = try c.decodeIfPresent(UInt64.self, forKey: .freeDiskBytes) ?? 0
        zeroDiskMode = try c.decodeIfPresent(Bool.self, forKey: .zeroDiskMode) ?? true
        ramCacheUsedBytes = try c.decodeIfPresent(UInt64.self, forKey: .ramCacheUsedBytes) ?? 0
        ramCacheLimitBytes = try c.decodeIfPresent(UInt64.self, forKey: .ramCacheLimitBytes) ?? 67_108_864
        activeStreams = try c.decodeIfPresent(Int.self, forKey: .activeStreams) ?? 0
    }
}

struct ServerSettings: Codable, Equatable {
    var maxDownloadBps: UInt64
    var maxUploadBps: UInt64
    var maxPeersPerTorrent: Int
    var sequentialDefault: Bool
    var dhtEnabled: Bool
    var pexEnabled: Bool
    var ramCacheMb: Int
    var onDemandOnly: Bool

    enum CodingKeys: String, CodingKey {
        case maxDownloadBps = "max_download_bps"
        case maxUploadBps = "max_upload_bps"
        case maxPeersPerTorrent = "max_peers_per_torrent"
        case sequentialDefault = "sequential_default"
        case dhtEnabled = "dht_enabled"
        case pexEnabled = "pex_enabled"
        case ramCacheMb = "ram_cache_mb"
        case onDemandOnly = "on_demand_only"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        maxDownloadBps = try c.decodeIfPresent(UInt64.self, forKey: .maxDownloadBps) ?? 0
        maxUploadBps = try c.decodeIfPresent(UInt64.self, forKey: .maxUploadBps) ?? 0
        maxPeersPerTorrent = try c.decodeIfPresent(Int.self, forKey: .maxPeersPerTorrent) ?? 60
        sequentialDefault = try c.decodeIfPresent(Bool.self, forKey: .sequentialDefault) ?? true
        dhtEnabled = try c.decodeIfPresent(Bool.self, forKey: .dhtEnabled) ?? true
        pexEnabled = try c.decodeIfPresent(Bool.self, forKey: .pexEnabled) ?? true
        ramCacheMb = try c.decodeIfPresent(Int.self, forKey: .ramCacheMb) ?? 64
        onDemandOnly = try c.decodeIfPresent(Bool.self, forKey: .onDemandOnly) ?? true
    }
}

struct TorrentCreatedResponse: Codable {
    let torrent: TorrentSummary
}

struct UpdateTorrentResponse: Codable {
    let torrent: TorrentDetail
}

struct AddTrackersResponse: Codable {
    let ok: Bool
    let addedTrackers: Int
    let addedPeers: Int

    enum CodingKeys: String, CodingKey {
        case ok
        case addedTrackers = "added_trackers"
        case addedPeers = "added_peers"
    }
}

struct PurgeCacheResponse: Codable {
    let ok: Bool
    let freedBytes: UInt64

    enum CodingKeys: String, CodingKey {
        case ok
        case freedBytes = "freed_bytes"
    }
}

// MARK: - WebSocket Event Envelope

enum ServerWSEvent: Decodable {
    case snapshot([TorrentSummary])
    case progress(TorrentSummary)
    case metadataReady(id: String, name: String, fileCount: Int)
    case completed(id: String, name: String)
    case removed(id: String)
    case error(id: String, message: String)
    case unknown

    enum CodingKeys: String, CodingKey {
        case type, torrents, torrent, id, name, message
        case fileCount = "file_count"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let type = try c.decode(String.self, forKey: .type)
        switch type {
        case "snapshot":
            self = .snapshot(try c.decode([TorrentSummary].self, forKey: .torrents))
        case "progress":
            self = .progress(try c.decode(TorrentSummary.self, forKey: .torrent))
        case "metadata_ready":
            self = .metadataReady(
                id: try c.decode(String.self, forKey: .id),
                name: try c.decode(String.self, forKey: .name),
                fileCount: try c.decode(Int.self, forKey: .fileCount)
            )
        case "completed":
            self = .completed(
                id: try c.decode(String.self, forKey: .id),
                name: try c.decode(String.self, forKey: .name)
            )
        case "removed":
            self = .removed(id: try c.decode(String.self, forKey: .id))
        case "error":
            self = .error(
                id: try c.decode(String.self, forKey: .id),
                message: try c.decode(String.self, forKey: .message)
            )
        default:
            self = .unknown
        }
    }
}

// MARK: - Client Local Models

struct ServerProfile: Codable, Identifiable, Hashable {
    var id: UUID = UUID()
    var name: String
    var baseURL: String
    var isDefault: Bool = false
}

struct LocalTransfer: Identifiable, Hashable {
    let id: String // "{torrentId}:{fileIndex}" or "{torrentId}:zip"
    let torrentId: String
    let fileIndex: Int?
    let fileName: String
    var totalBytes: Int64
    var receivedBytes: Int64
    var speedBps: Double
    var state: TransferState
    var destinationURL: URL?
    var errorMessage: String?

    var progress: Double {
        guard totalBytes > 0 else { return state == .completed ? 1.0 : 0.0 }
        return min(max(Double(receivedBytes) / Double(totalBytes), 0), 1)
    }

    enum TransferState: String, Hashable {
        case queued
        case downloading
        case completed
        case failed
        case cancelled
    }
}

struct SharedFileItem: Identifiable, Hashable {
    let url: URL
    let name: String
    let sizeBytes: Int64
    let modifiedAt: Date
    let isDirectory: Bool

    var id: String { url.path }

    var isMedia: Bool {
        let ext = url.pathExtension.lowercased()
        return ["mp4", "mov", "m4v", "mkv", "jpg", "jpeg", "png", "heic", "gif"].contains(ext)
    }
}

// MARK: - Formatting Helpers

enum Formatters {
    static func bytes(_ value: UInt64) -> String {
        ByteCountFormatter.string(fromByteCount: Int64(min(value, UInt64(Int64.max))), countStyle: .file)
    }

    static func bytes(_ value: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: value, countStyle: .file)
    }

    static func speed(_ bps: UInt64) -> String {
        if bps == 0 { return "0 КБ/с" }
        return "\(bytes(bps))/с"
    }

    static func speed(_ bps: Double) -> String {
        speed(UInt64(max(0, bps)))
    }

    static func eta(_ seconds: UInt64?) -> String {
        guard let seconds, seconds > 0 else { return "—" }
        let h = seconds / 3600
        let m = (seconds % 3600) / 60
        let s = seconds % 60
        if h > 0 { return "\(h)ч \(m)м" }
        if m > 0 { return "\(m)м \(s)с" }
        return "\(s)с"
    }

    static func uptime(_ seconds: UInt64) -> String {
        let d = seconds / 86400
        let h = (seconds % 86400) / 3600
        let m = (seconds % 3600) / 60
        if d > 0 { return "\(d)д \(h)ч" }
        if h > 0 { return "\(h)ч \(m)м" }
        return "\(m)м"
    }
}
