import Foundation

enum APIError: LocalizedError {
    case invalidURL
    case unauthorized
    case serverError(Int, String)
    case decodingError

    var errorDescription: String? {
        switch self {
        case .invalidURL: return "Некорректный адрес сервера"
        case .unauthorized: return "Неверный API-токен (401)"
        case .serverError(let code, let msg): return "Ошибка сервера (\(code)): \(msg)"
        case .decodingError: return "Не удалось прочитать ответ сервера"
        }
    }
}

final class APIClient {
    var baseURLString: String
    var apiToken: String

    private let session: URLSession
    private let decoder = JSONDecoder()

    init(baseURLString: String, apiToken: String) {
        var normalized = baseURLString.trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "/")))
        if !normalized.isEmpty && !normalized.lowercased().hasPrefix("http://") && !normalized.lowercased().hasPrefix("https://") {
            normalized = "http://\(normalized)"
        }
        self.baseURLString = normalized
        self.apiToken = apiToken
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 20
        cfg.timeoutIntervalForResource = 90
        self.session = URLSession(configuration: cfg)
    }

    private func makeRequest(path: String, method: String = "GET", body: Data? = nil, contentType: String = "application/json") throws -> URLRequest {
        guard let url = URL(string: "\(baseURLString)\(path)") else {
            throw APIError.invalidURL
        }
        var req = URLRequest(url: url)
        req.httpMethod = method
        if !apiToken.isEmpty {
            req.setValue("Bearer \(apiToken)", forHTTPHeaderField: "Authorization")
        }
        if let body {
            req.httpBody = body
            req.setValue(contentType, forHTTPHeaderField: "Content-Type")
        }
        return req
    }

    private func perform<T: Decodable>(_ req: URLRequest) async throws -> T {
        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse else {
            throw APIError.serverError(0, "Нет HTTP-ответа")
        }
        if http.statusCode == 401 {
            throw APIError.unauthorized
        }
        guard (200...299).contains(http.statusCode) else {
            let msg = String(data: data, encoding: .utf8) ?? "Unknown error"
            throw APIError.serverError(http.statusCode, msg)
        }
        do {
            return try decoder.decode(T.self, from: data)
        } catch {
            throw APIError.decodingError
        }
    }

    private func performVoid(_ req: URLRequest) async throws {
        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse else {
            throw APIError.serverError(0, "Нет HTTP-ответа")
        }
        if http.statusCode == 401 { throw APIError.unauthorized }
        guard (200...299).contains(http.statusCode) else {
            let msg = String(data: data, encoding: .utf8) ?? "Unknown error"
            throw APIError.serverError(http.statusCode, msg)
        }
    }

    // MARK: - Endpoints

    func health() async throws -> ServerHealth {
        try await perform(try makeRequest(path: "/api/health"))
    }

    func listTorrents() async throws -> [TorrentSummary] {
        try await perform(try makeRequest(path: "/api/torrents"))
    }

    func addMagnet(uri: String, sequential: Bool, selectedFiles: [Int]? = nil) async throws -> TorrentSummary {
        var payload: [String: Any] = [
            "magnet_uri": uri,
            "sequential": sequential,
            "auto_start": true
        ]
        if let selectedFiles { payload["selected_files"] = selectedFiles }
        let body = try JSONSerialization.data(withJSONObject: payload)
        let req = try makeRequest(path: "/api/torrents/magnet", method: "POST", body: body)
        let resp: TorrentCreatedResponse = try await perform(req)
        return resp.torrent
    }

    func uploadTorrentFile(data: Data, fileName: String, sequential: Bool) async throws -> TorrentSummary {
        let boundary = "MagFlowBoundary-\(UUID().uuidString)"
        var body = Data()
        body.append("--\(boundary)\r\n".data(using: .utf8)!)
        body.append("Content-Disposition: form-data; name=\"sequential\"\r\n\r\n".data(using: .utf8)!)
        body.append("\(sequential ? "true" : "false")\r\n".data(using: .utf8)!)

        body.append("--\(boundary)\r\n".data(using: .utf8)!)
        body.append("Content-Disposition: form-data; name=\"file\"; filename=\"\(fileName)\"\r\n".data(using: .utf8)!)
        body.append("Content-Type: application/x-bittorrent\r\n\r\n".data(using: .utf8)!)
        body.append(data)
        body.append("\r\n--\(boundary)--\r\n".data(using: .utf8)!)

        let req = try makeRequest(
            path: "/api/torrents/file",
            method: "POST",
            body: body,
            contentType: "multipart/form-data; boundary=\(boundary)"
        )
        let resp: TorrentCreatedResponse = try await perform(req)
        return resp.torrent
    }

    func getDetail(id: String) async throws -> TorrentDetail {
        try await perform(try makeRequest(path: "/api/torrents/\(id)"))
    }

    func pause(id: String) async throws {
        try await performVoid(try makeRequest(path: "/api/torrents/\(id)/pause", method: "POST"))
    }

    func resume(id: String) async throws {
        try await performVoid(try makeRequest(path: "/api/torrents/\(id)/resume", method: "POST"))
    }

    func recheck(id: String) async throws {
        try await performVoid(try makeRequest(path: "/api/torrents/\(id)/recheck", method: "POST"))
    }

    func reannounce(id: String) async throws {
        try await performVoid(try makeRequest(path: "/api/torrents/\(id)/reannounce", method: "POST"))
    }

    func purgeCache(id: String) async throws -> PurgeCacheResponse {
        try await perform(try makeRequest(path: "/api/torrents/\(id)/purge-cache", method: "POST"))
    }

    func addTrackersOrPeers(id: String, trackers: [String], peers: [String]) async throws -> AddTrackersResponse {
        let payload: [String: Any] = [
            "trackers": trackers,
            "peers": peers
        ]
        let body = try JSONSerialization.data(withJSONObject: payload)
        let req = try makeRequest(path: "/api/torrents/\(id)/trackers", method: "POST", body: body)
        return try await perform(req)
    }

    func updateTorrentSettings(id: String, sequential: Bool?, selectedFiles: [Int]?) async throws -> TorrentDetail {
        var payload: [String: Any] = [:]
        if let sequential { payload["sequential"] = sequential }
        if let selectedFiles { payload["selected_files"] = selectedFiles }
        let body = try JSONSerialization.data(withJSONObject: payload)
        let req = try makeRequest(path: "/api/torrents/\(id)/settings", method: "PATCH", body: body)
        let resp: UpdateTorrentResponse = try await perform(req)
        return resp.torrent
    }

    func deleteTorrent(id: String, deleteFiles: Bool) async throws {
        let q = deleteFiles ? "true" : "false"
        try await performVoid(try makeRequest(path: "/api/torrents/\(id)?delete_files=\(q)", method: "DELETE"))
    }

    func getSettings() async throws -> ServerSettings {
        try await perform(try makeRequest(path: "/api/settings"))
    }

    func updateSettings(_ settings: ServerSettings) async throws -> ServerSettings {
        let body = try JSONEncoder().encode(settings)
        let req = try makeRequest(path: "/api/settings", method: "PATCH", body: body)
        return try await perform(req)
    }

    // MARK: - Authenticated Download, Stream & WebSocket URLs

    func fileDownloadURL(torrentId: String, fileIndex: Int) -> URL? {
        var urlStr = "\(baseURLString)/api/torrents/\(torrentId)/files/\(fileIndex)/download"
        if !apiToken.isEmpty, let encoded = apiToken.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) {
            urlStr += "?token=\(encoded)"
        }
        return URL(string: urlStr)
    }

    func streamFileURL(torrentId: String, fileIndex: Int) -> URL? {
        var urlStr = "\(baseURLString)/api/torrents/\(torrentId)/files/\(fileIndex)/download?inline=1"
        if !apiToken.isEmpty, let encoded = apiToken.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) {
            urlStr += "&token=\(encoded)"
        }
        return URL(string: urlStr)
    }

    func playlistM3uURL(torrentId: String) -> URL? {
        var urlStr = "\(baseURLString)/api/torrents/\(torrentId)/playlist.m3u"
        if !apiToken.isEmpty, let encoded = apiToken.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) {
            urlStr += "?token=\(encoded)"
        }
        return URL(string: urlStr)
    }

    func archiveDownloadURL(torrentId: String) -> URL? {
        var urlStr = "\(baseURLString)/api/torrents/\(torrentId)/archive"
        if !apiToken.isEmpty, let encoded = apiToken.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) {
            urlStr += "?token=\(encoded)"
        }
        return URL(string: urlStr)
    }

    func webSocketURL() -> URL? {
        var wsBase = baseURLString
        if wsBase.hasPrefix("https://") {
            wsBase = "wss://" + wsBase.dropFirst("https://".count)
        } else if wsBase.hasPrefix("http://") {
            wsBase = "ws://" + wsBase.dropFirst("http://".count)
        }
        var urlStr = "\(wsBase)/ws/events"
        if !apiToken.isEmpty, let encoded = apiToken.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) {
            urlStr += "?token=\(encoded)"
        }
        return URL(string: urlStr)
    }
}
