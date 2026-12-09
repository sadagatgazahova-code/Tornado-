import Foundation

// MARK: - Server DTOs (1:1 contract with rust-torrent-server)

enum TorrentStatus: String, Codable, Hashable {
    case fetchingMetadata = "fetching_metadata"
    case checking
    case downloading
    case seeding
    case paused
    case error

    var titleRu: String {
        switch self {
        case .fetchingMetadata: return "Поиск метаданных"
        case .checking: return "Проверка хэша"
        case .downloading: return "Загрузка на сервер"
        case .seeding: return "Готов к передаче"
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
    }

    var isReadyForPhone: Bool {
        status == .seeding || progress >= 0.9999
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

    var id: Int { index }

    enum CodingKeys: String, CodingKey {
        case index, path, name, length, progress, selected
        case downloadedBytes = "downloaded_bytes"
        case readyForIphone = "ready_for_iphone"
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
        case magnetUri = "magnet_uri"
        case pieceCount = "piece_count"
        case pieceLength = "piece_length"
        case verifiedPieces = "verified_pieces"
        case pieceStates = "piece_states"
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

    enum CodingKeys: String, CodingKey {
        case status, version
        case uptimeSecs = "uptime_secs"
        case dhtNodes = "dht_nodes"
        case activeTorrents = "active_torrents"
        case totalDownloadBps = "total_download_bps"
        case totalUploadBps = "total_upload_bps"
        case downloadDir = "download_dir"
        case freeDiskBytes = "free_disk_bytes"
    }
}

struct ServerSettings: Codable, Equatable {
    var maxDownloadBps: UInt64
    var maxUploadBps: UInt64
    var maxPeersPerTorrent: Int
    var sequentialDefault: Bool
    var dhtEnabled: Bool
    var pexEnabled: Bool

    enum CodingKeys: String, CodingKey {
        case maxDownloadBps = "max_download_bps"
        case maxUploadBps = "max_upload_bps"
        case maxPeersPerTorrent = "max_peers_per_torrent"
        case sequentialDefault = "sequential_default"
        case dhtEnabled = "dht_enabled"
        case pexEnabled = "pex_enabled"
    }
}

struct TorrentCreatedResponse: Codable {
    let torrent: TorrentSummary
}

struct UpdateTorrentResponse: Codable {
    let torrent: TorrentDetail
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
