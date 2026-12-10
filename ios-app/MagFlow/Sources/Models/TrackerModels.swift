import Foundation

enum TrackerKind: String, Codable, CaseIterable, Hashable {
    case jacred
    case torznab
    case jsonApi = "json_api"
    case htmlMagnet = "html"
    case yts

    var displayName: String {
        switch self {
        case .jacred: return "JacRed / JSON"
        case .torznab: return "Torznab / Jackett"
        case .jsonApi: return "Custom JSON API"
        case .htmlMagnet: return "HTML / Трекер"
        case .yts: return "YTS API"
        }
    }
}

struct TrackerSource: Codable, Identifiable, Hashable {
    var id: String
    var name: String
    var kind: TrackerKind
    var url: String
    var searchPath: String
    var trackerFilter: String
    var apiKey: String
    var cookie: String
    var headers: [String: String]
    var enabled: Bool
    var badge: String
    var resultsPath: String
    var titleField: String
    var magnetField: String
    var sizeField: String
    var seedersField: String
    var leechersField: String
    var trackerField: String
    var qualityField: String
    var posterField: String

    init(
        id: String = UUID().uuidString,
        name: String,
        kind: TrackerKind = .jacred,
        url: String,
        searchPath: String = "/api/v1.0/torrents?search={query}",
        trackerFilter: String = "",
        apiKey: String = "",
        cookie: String = "",
        headers: [String: String] = [:],
        enabled: Bool = true,
        badge: String = "RU",
        resultsPath: String = "",
        titleField: String = "title",
        magnetField: String = "magnet",
        sizeField: String = "size",
        seedersField: String = "sid",
        leechersField: String = "pir",
        trackerField: String = "tracker",
        qualityField: String = "quality",
        posterField: String = "poster"
    ) {
        self.id = id
        self.name = name
        self.kind = kind
        self.url = url
        self.searchPath = searchPath
        self.trackerFilter = trackerFilter
        self.apiKey = apiKey
        self.cookie = cookie
        self.headers = headers
        self.enabled = enabled
        self.badge = badge
        self.resultsPath = resultsPath
        self.titleField = titleField
        self.magnetField = magnetField
        self.sizeField = sizeField
        self.seedersField = seedersField
        self.leechersField = leechersField
        self.trackerField = trackerField
        self.qualityField = qualityField
        self.posterField = posterField
    }
}

struct TrackerSearchResult: Identifiable, Hashable {
    let id: String
    let title: String
    let magnetUri: String
    let sizeBytes: UInt64
    let sizeLabel: String
    let seeders: Int
    let leechers: Int
    let trackerName: String
    let sourceId: String
    let quality: String
    let voice: String
    let year: Int?
    let posterUrl: String?

    init(
        id: String = UUID().uuidString,
        title: String,
        magnetUri: String,
        sizeBytes: UInt64 = 0,
        sizeLabel: String = "",
        seeders: Int = 0,
        leechers: Int = 0,
        trackerName: String,
        sourceId: String,
        quality: String = "",
        voice: String = "",
        year: Int? = nil,
        posterUrl: String? = nil
    ) {
        self.id = id
        self.title = title
        self.magnetUri = magnetUri
        self.sizeBytes = sizeBytes
        self.sizeLabel = sizeLabel
        self.seeders = seeders
        self.leechers = leechers
        self.trackerName = trackerName
        self.sourceId = sourceId
        self.quality = quality
        self.voice = voice
        self.year = year
        self.posterUrl = posterUrl
    }

    var formattedSize: String {
        if sizeBytes > 0 { return Formatters.bytes(sizeBytes) }
        if !sizeLabel.isEmpty { return sizeLabel }
        return "—"
    }

    var badges: [String] {
        extractMediaBadges(title: title, explicitQuality: quality, voice: voice)
    }
}

struct TrackerSourceStatus: Identifiable, Hashable {
    var id: String { sourceId }
    let sourceId: String
    let sourceName: String
    let count: Int
    let error: String?
}

struct CinemaPlaylistItem: Identifiable, Hashable {
    let id: String
    let title: String
    let subtitle: String
    let streamURL: URL
    let torrentId: String?
    let fileIndex: Int?
    let sizeBytes: UInt64
}

struct CinemaPlaybackRequest: Identifiable, Hashable {
    let id = UUID()
    let playlist: [CinemaPlaylistItem]
    let startIndex: Int
}

func extractMediaBadges(title: String, explicitQuality: String = "", voice: String = "") -> [String] {
    let upper = "\(title) \(explicitQuality)".uppercased()
    var out: [String] = []

    if upper.contains("2160P") || upper.contains("4K") || upper.contains("UHD") {
        out.append("4K")
    } else if upper.contains("1080P") || upper.contains("1080I") {
        out.append("1080p")
    } else if upper.contains("720P") {
        out.append("720p")
    } else if upper.contains("480P") {
        out.append("480p")
    }

    if upper.contains("DOLBY VISION") || upper.range(of: #"\bDV\b"#, options: .regularExpression) != nil {
        out.append("DV")
    }
    if upper.contains("HDR") {
        out.append("HDR")
    }
    if upper.contains("HEVC") || upper.contains("X265") || upper.contains("H.265") || upper.contains("H265") {
        out.append("HEVC")
    }

    if upper.contains("REMUX") {
        out.append("Remux")
    } else if upper.contains("BLURAY") || upper.contains("BDRIP") || upper.contains("BDREMUX") {
        out.append("BDRip")
    } else if upper.contains("WEB-DL") || upper.contains("WEBDL") {
        out.append("WEB-DL")
    } else if upper.contains("WEBRIP") {
        out.append("WEBRip")
    }

    if !voice.isEmpty {
        out.append(String(voice.prefix(18)))
    } else if upper.contains("DUB") || upper.contains("ДУБЛЯЖ") || upper.contains("ЛИЦЕНЗИЯ") {
        out.append("Дубляж")
    }

    var seen = Set<String>()
    return out.filter { seen.insert($0).inserted }.prefix(5).map { $0 }
}

struct TrackerTemplate: Identifiable {
    let id: String
    let title: String
    let json: String
}

enum TrackerPresets {
    static func defaultSources() -> [TrackerSource] {
        [
            TrackerSource(
                id: "preset-rutracker-jacred",
                name: "RuTracker",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=rutracker",
                trackerFilter: "rutracker",
                badge: "RU"
            ),
            TrackerSource(
                id: "preset-rutor-jacred",
                name: "Rutor",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=rutor",
                trackerFilter: "rutor",
                badge: "RU"
            ),
            TrackerSource(
                id: "preset-nnmclub-jacred",
                name: "NNM-Club",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=nnmclub",
                trackerFilter: "nnmclub",
                badge: "RU"
            ),
            TrackerSource(
                id: "preset-kinozal-jacred",
                name: "Kinozal",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=kinozal",
                trackerFilter: "kinozal",
                badge: "RU"
            ),
            TrackerSource(
                id: "preset-apibay-en",
                name: "PirateBay",
                kind: .jsonApi,
                url: "https://apibay.org",
                searchPath: "/q.php?q={query}",
                badge: "4K/EN",
                titleField: "name",
                magnetField: "magnet",
                sizeField: "size",
                seedersField: "seeders",
                leechersField: "leechers"
            )
        ]
    }

    static func migrateLegacySources(_ saved: [TrackerSource]) -> [TrackerSource] {
        saved.map { src in
            if src.url.localizedCaseInsensitiveContains("jacred.xyz") {
                var updated = src
                updated.url = "https://jr.maxvol.pro"
                return updated
            }
            if src.id == "preset-yts-api" && src.url.localizedCaseInsensitiveContains("yts.mx") {
                return TrackerSource(
                    id: "preset-apibay-en",
                    name: "PirateBay",
                    kind: .jsonApi,
                    url: "https://apibay.org",
                    searchPath: "/q.php?q={query}",
                    enabled: src.enabled,
                    badge: "4K/EN",
                    titleField: "name",
                    magnetField: "magnet",
                    sizeField: "size",
                    seedersField: "seeders",
                    leechersField: "leechers"
                )
            }
            return src
        }
    }

    static let templates: [TrackerTemplate] = [
        TrackerTemplate(
            id: "jacred-bundle",
            title: "RuTracker + Rutor + NNM",
            json: """
            {
              "host": "https://jr.maxvol.pro",
              "trackers": ["rutracker", "rutor", "nnmclub", "kinozal", "megapeer", "bitru"]
            }
            """
        ),
        TrackerTemplate(
            id: "jackett-torznab",
            title: "Jackett / Prowlarr",
            json: """
            {
              "name": "Jackett — RuTracker",
              "type": "torznab",
              "url": "http://127.0.0.1:9117/api/v2.0/indexers/rutracker/results/torznab",
              "apiKey": "ВАШ_JACKETT_API_KEY",
              "badge": "RU"
            }
            """
        ),
        TrackerTemplate(
            id: "rutor-html",
            title: "Прямой Rutor (HTML)",
            json: """
            {
              "name": "Rutor Direct",
              "type": "html",
              "url": "https://rutor.info",
              "searchPath": "/search/0/0/100/2/{query}",
              "badge": "RU"
            }
            """
        ),
        TrackerTemplate(
            id: "rutracker-cookie",
            title: "RuTracker (Cookie)",
            json: """
            {
              "name": "RuTracker Cookie",
              "type": "html",
              "url": "https://rutracker.org",
              "searchPath": "/forum/tracker.php?nm={query}",
              "cookie": "bb_session=ВСТАВЬТЕ_СВОЮ_COOKIE",
              "badge": "RU"
            }
            """
        ),
        TrackerTemplate(
            id: "custom-json",
            title: "Свой JSON API",
            json: """
            {
              "name": "Мой JSON трекер",
              "type": "json_api",
              "url": "https://apibay.org",
              "searchPath": "/q.php?q={query}",
              "titleField": "name",
              "sizeField": "size",
              "seedersField": "seeders",
              "leechersField": "leechers",
              "badge": "JSON"
            }
            """
        )
    ]

    static func exportJSON(_ sources: [TrackerSource]) -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        guard let data = try? encoder.encode(sources),
              let str = String(data: data, encoding: .utf8) else {
            return "[]"
        }
        return str
    }
}

enum TrackerJsonParser {
    enum ParseError: LocalizedError {
        case emptyInput
        case invalidJSON
        case noTrackersFound

        var errorDescription: String? {
            switch self {
            case .emptyInput: return "Вставьте JSON-конфиг трекеров"
            case .invalidJSON: return "Некорректный JSON-формат"
            case .noTrackersFound: return "В JSON не найдено трекеров (нужно поле url или host)"
            }
        }
    }

    static func parseFlexibleJSON(_ raw: String) throws -> [TrackerSource] {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw ParseError.emptyInput }
        guard let data = trimmed.data(using: .utf8),
              let root = try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed]) else {
            throw ParseError.invalidJSON
        }

        let results = extractSources(from: root)
        guard !results.isEmpty else { throw ParseError.noTrackersFound }
        return results
    }

    private static func extractSources(from root: Any) -> [TrackerSource] {
        if let arr = root as? [Any] {
            return arr.compactMap { parseSingleObject($0) }
        }
        if let dict = root as? [String: Any] {
            let host = firstString(in: dict, keys: ["host", "server", "baseUrl", "base_url", "jacred", "jackett"])
            let apiKey = firstString(in: dict, keys: ["apikey", "apiKey", "api_key", "key", "token"]) ?? ""
            let cookie = firstString(in: dict, keys: ["cookie", "cookies"]) ?? ""
            let headers = parseHeaders(in: dict)

            let listKeys = ["trackers", "sources", "indexers", "plugins", "items"]
            for key in listKeys {
                if let arr = dict[key] as? [Any] {
                    var out: [TrackerSource] = []
                    for item in arr {
                        if let slug = item as? String, let host, !host.isEmpty {
                            let cleanSlug = slug.trimmingCharacters(in: .whitespacesAndNewlines)
                            if !cleanSlug.isEmpty {
                                out.append(
                                    buildBundleTracker(
                                        host: host,
                                        slug: cleanSlug,
                                        apiKey: apiKey,
                                        cookie: cookie,
                                        headers: headers,
                                        explicitType: firstString(in: dict, keys: ["type", "kind"])
                                    )
                                )
                            }
                        } else if let src = parseSingleObject(item, fallbackHost: host, fallbackApiKey: apiKey) {
                            out.append(src)
                        }
                    }
                    if !out.isEmpty { return out }
                }
            }

            if let single = parseSingleObject(dict) {
                return [single]
            }
        }
        return []
    }

    private static func buildBundleTracker(
        host: String,
        slug: String,
        apiKey: String,
        cookie: String,
        headers: [String: String],
        explicitType: String?
    ) -> TrackerSource {
        let cleanHost = host.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let lower = slug.lowercased()
        let niceName: String
        switch lower {
        case "rutracker": niceName = "RuTracker"
        case "rutor": niceName = "Rutor"
        case "nnmclub", "nnm-club", "nnm": niceName = "NNM-Club"
        case "kinozal": niceName = "Kinozal"
        case "megapeer": niceName = "MegaPeer"
        case "bitru": niceName = "BitRu"
        case "toloka": niceName = "Toloka"
        case "selezen": niceName = "Selezen"
        case "lostfilm": niceName = "LostFilm"
        case "anilibria": niceName = "AniLibria"
        case "1337x": niceName = "1337x"
        case "all": niceName = "Все трекеры"
        default: niceName = slug.prefix(1).uppercased() + slug.dropFirst()
        }

        let kind: TrackerKind
        if let explicitType {
            kind = detectKind(explicit: explicitType, url: cleanHost, searchPath: "")
        } else if cleanHost.lowercased().contains("torznab") || cleanHost.lowercased().contains("/indexers/") {
            kind = .torznab
        } else {
            kind = .jacred
        }
        let searchPath: String
        if kind == .torznab {
            searchPath = "/api/v2.0/indexers/\(lower)/results/torznab/api?t=search&q={query}&apikey={apikey}"
        } else {
            let base = lower == "all" ? "/api/v1.0/torrents?search={query}" : "/api/v1.0/torrents?search={query}&tracker=\(lower)"
            searchPath = apiKey.isEmpty ? base : "\(base)&apikey={apikey}"
        }

        let badge = ["1337x", "yts", "nyaa", "rarbg"].contains(lower) ? "EN" : "RU"
        return TrackerSource(
            name: niceName,
            kind: kind,
            url: cleanHost,
            searchPath: searchPath,
            trackerFilter: lower == "all" ? "" : lower,
            apiKey: apiKey,
            cookie: cookie,
            headers: headers,
            enabled: true,
            badge: badge
        )
    }

    private static func parseSingleObject(
        _ item: Any,
        fallbackHost: String? = nil,
        fallbackApiKey: String = ""
    ) -> TrackerSource? {
        guard let dict = item as? [String: Any] else { return nil }
        guard let rawUrl = firstString(in: dict, keys: ["url", "baseUrl", "base_url", "host", "endpoint", "api"]) ?? fallbackHost else {
            return nil
        }
        let cleanUrl = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard !cleanUrl.isEmpty else { return nil }

        let explicitType = firstString(in: dict, keys: ["type", "kind", "protocol", "engine"])
        let rawSearchPath = firstString(in: dict, keys: ["searchPath", "search_path", "searchUrl", "search_url", "path"])
        let trackerFilter = firstString(in: dict, keys: ["tracker", "trackerFilter", "tracker_filter", "indexer"]) ?? ""
        let apiKey = firstString(in: dict, keys: ["apiKey", "apikey", "api_key", "key", "token"]) ?? fallbackApiKey
        let cookie = firstString(in: dict, keys: ["cookie", "cookies"]) ?? ""
        let headers = parseHeaders(in: dict)

        let kind = detectKind(explicit: explicitType, url: cleanUrl, searchPath: rawSearchPath ?? "")
        let defaultPath: String
        switch kind {
        case .jacred:
            let q = trackerFilter.isEmpty ? "/api/v1.0/torrents?search={query}" : "/api/v1.0/torrents?search={query}&tracker=\(trackerFilter)"
            defaultPath = apiKey.isEmpty ? q : "\(q)&apikey={apikey}"
        case .torznab:
            defaultPath = (cleanUrl.contains("?") || cleanUrl.hasSuffix("/api"))
                ? "?t=search&q={query}&apikey={apikey}"
                : "/api?t=search&q={query}&apikey={apikey}"
        case .yts:
            defaultPath = "/api/v2/list_movies.json?query_term={query}&sort_by=seeds&limit=25"
        case .htmlMagnet:
            let lc = cleanUrl.lowercased()
            if lc.contains("rutor") { defaultPath = "/search/0/0/100/2/{query}" }
            else if lc.contains("rutracker") || lc.contains("nnm") { defaultPath = "/forum/tracker.php?nm={query}" }
            else { defaultPath = "/?s={query}" }
        case .jsonApi:
            defaultPath = "/api/search?q={query}"
        }

        let hostFallback = cleanUrl
            .replacingOccurrences(of: "https://", with: "")
            .replacingOccurrences(of: "http://", with: "")
            .components(separatedBy: "/")
            .first ?? cleanUrl

        let name = firstString(in: dict, keys: ["name", "title", "label"])
            ?? (trackerFilter.isEmpty ? hostFallback : trackerFilter.capitalized)

        let enabled = (dict["enabled"] as? Bool) ?? true
        let defaultBadge: String
        switch kind {
        case .torznab: defaultBadge = "TZB"
        case .yts: defaultBadge = "4K"
        case .jsonApi: defaultBadge = "JSON"
        default: defaultBadge = "RU"
        }
        let badge = String((firstString(in: dict, keys: ["badge", "tag", "lang", "category"]) ?? defaultBadge).prefix(8))

        return TrackerSource(
            id: firstString(in: dict, keys: ["id"]) ?? UUID().uuidString,
            name: name,
            kind: kind,
            url: cleanUrl,
            searchPath: (rawSearchPath?.isEmpty == false) ? rawSearchPath! : defaultPath,
            trackerFilter: trackerFilter,
            apiKey: apiKey,
            cookie: cookie,
            headers: headers,
            enabled: enabled,
            badge: badge,
            resultsPath: firstString(in: dict, keys: ["resultsPath", "results_path", "itemsPath", "dataPath"]) ?? "",
            titleField: firstString(in: dict, keys: ["titleField", "title_field"]) ?? "title",
            magnetField: firstString(in: dict, keys: ["magnetField", "magnet_field"]) ?? "magnet",
            sizeField: firstString(in: dict, keys: ["sizeField", "size_field"]) ?? "size",
            seedersField: firstString(in: dict, keys: ["seedersField", "seeders_field"]) ?? "sid",
            leechersField: firstString(in: dict, keys: ["leechersField", "leechers_field"]) ?? "pir",
            trackerField: firstString(in: dict, keys: ["trackerField", "tracker_field"]) ?? "tracker",
            qualityField: firstString(in: dict, keys: ["qualityField", "quality_field"]) ?? "quality",
            posterField: firstString(in: dict, keys: ["posterField", "poster_field"]) ?? "poster"
        )
    }

    private static func detectKind(explicit: String?, url: String, searchPath: String) -> TrackerKind {
        let e = explicit?.lowercased().trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let combined = "\(url) \(searchPath)".lowercased()
        if ["torznab", "jackett", "prowlarr", "xml", "rss"].contains(e) { return .torznab }
        if ["jacred", "torrserver", "lampa"].contains(e) { return .jacred }
        if e == "yts" { return .yts }
        if ["html", "scrape", "scraper", "web", "rutor", "rutracker", "nnmclub"].contains(e) { return .htmlMagnet }
        if ["json", "json_api", "api", "rest"].contains(e) { return .jsonApi }
        if combined.contains("torznab") || combined.contains("t=search") || combined.contains("/indexers/") { return .torznab }
        if combined.contains("yts.") || combined.contains("list_movies.json") { return .yts }
        if combined.contains("jacred") || combined.contains("/api/v1.0/torrents") { return .jacred }
        if combined.contains("rutor.") || combined.contains("rutracker.") || combined.contains("nnmclub.") { return .htmlMagnet }
        return .jsonApi
    }

    private static func firstString(in dict: [String: Any], keys: [String]) -> String? {
        for key in keys {
            if let s = dict[key] as? String {
                let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
                if !t.isEmpty { return t }
            }
        }
        return nil
    }

    private static func parseHeaders(in dict: [String: Any]) -> [String: String] {
        guard let h = dict["headers"] as? [String: Any] else { return [:] }
        var out: [String: String] = [:]
        for (k, v) in h {
            if let s = v as? String { out[k] = s }
        }
        return out
    }
}
