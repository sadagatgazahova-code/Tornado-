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

struct CinemaQualityVariant: Identifiable, Hashable {
    let id: String
    let qualityLabel: String
    let resolutionHeight: Int
    let title: String
    let magnetUri: String
    let sizeBytes: UInt64
    let sizeFormatted: String
    let seeders: Int
    let trackerName: String
    let badges: [String]
}

struct CinemaPlaybackRequest: Identifiable, Hashable {
    let id = UUID()
    let playlist: [CinemaPlaylistItem]
    let startIndex: Int
    let qualityVariants: [CinemaQualityVariant]
    let activeQualityId: String?
    let initialSeekSeconds: Double

    init(
        playlist: [CinemaPlaylistItem],
        startIndex: Int = 0,
        qualityVariants: [CinemaQualityVariant] = [],
        activeQualityId: String? = nil,
        initialSeekSeconds: Double = 0
    ) {
        self.playlist = playlist
        self.startIndex = startIndex
        self.qualityVariants = qualityVariants
        self.activeQualityId = activeQualityId
        self.initialSeekSeconds = initialSeekSeconds
    }
}

enum MagnetBooster {
    private static let publicTrackers: [String] = [
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://opentor.net:6969/announce",
        "udp://tracker.cyberia.is:6969/announce",
        "udp://tracker.moeking.me:6969/announce",
        "https://tracker.tamersunion.org:443/announce",
        "http://retracker.local/announce"
    ]

    static func boost(_ rawMagnet: String) -> String {
        let trimmed = rawMagnet.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.lowercased().hasPrefix("magnet:") else { return trimmed }
        let lower = trimmed.lowercased()
        var out = trimmed
        for tr in publicTrackers {
            let encoded = tr.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? tr
            if !lower.contains(tr.lowercased()) && !lower.contains(encoded.lowercased()) {
                out += "&tr=\(encoded)"
            }
        }
        return out
    }
}

func detectResolutionHeight(title: String, explicitQuality: String = "") -> Int {
    let upper = "\(title) \(explicitQuality)".uppercased()
    if upper.contains("4320") || upper.contains("8K") { return 4320 }
    if upper.contains("2160") || upper.contains("4K") || upper.contains("UHD") { return 2160 }
    if upper.contains("1440") || upper.contains("2K") || upper.contains("QHD") { return 1440 }
    if upper.contains("1080") || upper.contains("FHD") || upper.contains("FULLHD") { return 1080 }
    if upper.contains("720") || upper.range(of: #"\bHD\b"#, options: .regularExpression) != nil { return 720 }
    if upper.contains("576") || upper.contains("480") || upper.contains("DVDRIP") { return 480 }
    if upper.contains("360") { return 360 }
    return 0
}

func qualityLabelForHeight(_ height: Int, badges: [String] = []) -> String {
    let base: String
    switch height {
    case 4320: base = "4320p 8K"
    case 2160: base = "2160p 4K"
    case 1440: base = "1440p 2K"
    case 1080: base = "1080p HD"
    case 720: base = "720p HD"
    case 480: base = "480p"
    case 360: base = "360p"
    default: base = "Оригинал"
    }
    let extra: String
    if badges.contains("DV") { extra = " DV" }
    else if badges.contains("HDR") { extra = " HDR" }
    else if badges.contains("60fps") { extra = " 60fps" }
    else { extra = "" }
    return "\(base)\(extra)"
}

func buildQualityVariants(selected: TrackerSearchResult, allResults: [TrackerSearchResult]) -> [CinemaQualityVariant] {
    var seenIds = Set<String>()
    let pool = ([selected] + allResults).filter { seenIds.insert($0.id).inserted }
    let selectedHeight = detectResolutionHeight(title: selected.title, explicitQuality: selected.quality)

    var byBucket: [Int: TrackerSearchResult] = [selectedHeight: selected]
    for res in pool.sorted(by: { $0.seeders > $1.seeders }) {
        let h = detectResolutionHeight(title: res.title, explicitQuality: res.quality)
        if byBucket[h] == nil {
            byBucket[h] = res
        }
    }

    var picked = Array(byBucket.values)
    let twelveGB: UInt64 = 12 * 1024 * 1024 * 1024
    let sixGB: UInt64 = 6 * 1024 * 1024 * 1024
    let minLight: UInt64 = 400 * 1024 * 1024
    if selected.sizeBytes > twelveGB,
       let light = pool.filter({ $0.id != selected.id && $0.sizeBytes >= minLight && $0.sizeBytes <= sixGB }).max(by: { $0.seeders < $1.seeders }),
       !picked.contains(where: { $0.id == light.id }) {
        picked.append(light)
    }

    return picked.map { r in
        let h = detectResolutionHeight(title: r.title, explicitQuality: r.quality)
        let b = r.badges
        return CinemaQualityVariant(
            id: r.id,
            qualityLabel: qualityLabelForHeight(h, badges: b),
            resolutionHeight: h,
            title: r.title,
            magnetUri: r.magnetUri,
            sizeBytes: r.sizeBytes,
            sizeFormatted: r.formattedSize,
            seeders: r.seeders,
            trackerName: r.trackerName,
            badges: b
        )
    }.sorted { lhs, rhs in
        if lhs.resolutionHeight != rhs.resolutionHeight {
            return lhs.resolutionHeight > rhs.resolutionHeight
        }
        return lhs.seeders > rhs.seeders
    }
}

func extractMediaBadges(title: String, explicitQuality: String = "", voice: String = "") -> [String] {
    let upper = "\(title) \(explicitQuality)".uppercased()
    var out: [String] = []

    if upper.contains("4320") || upper.contains("8K") {
        out.append("8K")
    } else if upper.contains("2160") || upper.contains("4K") || upper.contains("UHD") {
        out.append("4K")
    } else if upper.contains("1440") || upper.contains("2K") {
        out.append("1440p")
    } else if upper.contains("1080P") || upper.contains("1080I") || upper.contains("1080") {
        out.append("1080p")
    } else if upper.contains("720P") || upper.contains("720") {
        out.append("720p")
    } else if upper.contains("480P") || upper.contains("480") || upper.contains("DVDRIP") {
        out.append("480p")
    } else if upper.contains("360P") {
        out.append("360p")
    }

    if upper.contains("DOLBY VISION") || upper.range(of: #"\bDV\b"#, options: .regularExpression) != nil {
        out.append("DV")
    }
    if upper.contains("HDR") {
        out.append("HDR")
    }
    if upper.contains("60FPS") || upper.contains("60 FPS") {
        out.append("60fps")
    }
    if upper.contains("AV1") {
        out.append("AV1")
    } else if upper.contains("HEVC") || upper.contains("X265") || upper.contains("H.265") || upper.contains("H265") {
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
    static let currentPresetsVersion = 2

    static func defaultSources() -> [TrackerSource] {
        [
            // RU Cinema & General (live-verified on jr.maxvol.pro)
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
                id: "preset-bitru-jacred",
                name: "BitRu",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=bitru",
                trackerFilter: "bitru",
                badge: "RU"
            ),
            TrackerSource(
                id: "preset-megapeer-jacred",
                name: "MegaPeer",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=megapeer",
                trackerFilter: "megapeer",
                badge: "RU"
            ),
            TrackerSource(
                id: "preset-torrentby-jacred",
                name: "TorrentBy",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=torrentby",
                trackerFilter: "torrentby",
                badge: "RU"
            ),
            TrackerSource(
                id: "preset-selezen-jacred",
                name: "Selezen",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=selezen",
                trackerFilter: "selezen",
                badge: "4K"
            ),
            TrackerSource(
                id: "preset-lostfilm-jacred",
                name: "LostFilm",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=lostfilm",
                trackerFilter: "lostfilm",
                badge: "Сериалы"
            ),
            // Anime Trackers (RU Dubs + Global Subs/Dubs — all live-verified)
            TrackerSource(
                id: "preset-aniliberty-jacred",
                name: "AniLiberty (AniLibria)",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=aniliberty",
                trackerFilter: "aniliberty",
                badge: "Аниме"
            ),
            TrackerSource(
                id: "preset-animelayer-jacred",
                name: "AnimeLayer",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=animelayer",
                trackerFilter: "animelayer",
                badge: "Аниме"
            ),
            TrackerSource(
                id: "preset-anidub-jacred",
                name: "AniDub",
                kind: .jacred,
                url: "https://jr.maxvol.pro",
                searchPath: "/api/v1.0/torrents?search={query}&tracker=anidub",
                trackerFilter: "anidub",
                badge: "Аниме"
            ),
            TrackerSource(
                id: "preset-nyaa-rss",
                name: "Nyaa.si",
                kind: .torznab,
                url: "https://nyaa.si",
                searchPath: "/?page=rss&c=1_0&q={query}",
                badge: "Аниме"
            ),
            // Global 4K / EN Movies & General (independent of JacRed)
            TrackerSource(
                id: "preset-yts-accel",
                name: "YTS",
                kind: .yts,
                url: "https://movies-api.accel.li",
                searchPath: "/api/v2/list_movies.json?query_term={query}&sort_by=seeds&limit=25",
                badge: "4K/EN"
            ),
            TrackerSource(
                id: "preset-apibay-en",
                name: "PirateBay",
                kind: .jsonApi,
                url: "https://apibay.org",
                searchPath: "/q.php?q={query}",
                badge: "EN",
                titleField: "name",
                magnetField: "magnet",
                sizeField: "size",
                seedersField: "seeders",
                leechersField: "leechers"
            )
        ]
    }

    static func migrateLegacySources(_ saved: [TrackerSource], savedVersion: Int = currentPresetsVersion) -> [TrackerSource] {
        let upgraded = saved.map { src -> TrackerSource in
            if src.url.localizedCaseInsensitiveContains("jacred.xyz") {
                var updated = src
                updated.url = "https://jr.maxvol.pro"
                return updated
            }
            if src.searchPath.localizedCaseInsensitiveContains("tracker=anilibria") {
                var updated = src
                updated.name = "AniLiberty (AniLibria)"
                updated.searchPath = src.searchPath.replacingOccurrences(of: "tracker=anilibria", with: "tracker=aniliberty", options: .caseInsensitive)
                updated.trackerFilter = "aniliberty"
                return updated
            }
            if src.id == "preset-yts-api" && src.url.localizedCaseInsensitiveContains("yts.mx") {
                return TrackerSource(
                    id: "preset-yts-accel",
                    name: "YTS",
                    kind: .yts,
                    url: "https://movies-api.accel.li",
                    searchPath: "/api/v2/list_movies.json?query_term={query}&sort_by=seeds&limit=25",
                    enabled: src.enabled,
                    badge: "4K/EN"
                )
            }
            return src
        }
        if savedVersion >= currentPresetsVersion {
            return upgraded
        }
        let existingIds = Set(upgraded.map(\.id))
        let missing = defaultSources().filter { !existingIds.contains($0.id) }
        return upgraded + missing
    }

    static let templates: [TrackerTemplate] = [
        TrackerTemplate(
            id: "anime-bundle",
            title: "Аниме-набор",
            json: """
            [
              {
                "name": "AniLiberty (AniLibria)",
                "type": "jacred",
                "url": "https://jr.maxvol.pro",
                "searchPath": "/api/v1.0/torrents?search={query}&tracker=aniliberty",
                "badge": "Аниме"
              },
              {
                "name": "AnimeLayer",
                "type": "jacred",
                "url": "https://jr.maxvol.pro",
                "searchPath": "/api/v1.0/torrents?search={query}&tracker=animelayer",
                "badge": "Аниме"
              },
              {
                "name": "AniDub",
                "type": "jacred",
                "url": "https://jr.maxvol.pro",
                "searchPath": "/api/v1.0/torrents?search={query}&tracker=anidub",
                "badge": "Аниме"
              },
              {
                "name": "Nyaa.si",
                "type": "torznab",
                "url": "https://nyaa.si",
                "searchPath": "/?page=rss&c=1_0&q={query}",
                "badge": "Аниме"
              }
            ]
            """
        ),
        TrackerTemplate(
            id: "jacred-bundle",
            title: "Все RU трекеры",
            json: """
            {
              "host": "https://jr.maxvol.pro",
              "trackers": ["rutracker", "rutor", "nnmclub", "kinozal", "bitru", "megapeer", "torrentby", "selezen", "lostfilm", "aniliberty", "animelayer", "anidub"]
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
        let rawLower = slug.lowercased()
        let lower = rawLower == "anilibria" ? "aniliberty" : rawLower
        let niceName: String
        switch lower {
        case "rutracker": niceName = "RuTracker"
        case "rutor": niceName = "Rutor"
        case "nnmclub", "nnm-club", "nnm": niceName = "NNM-Club"
        case "kinozal": niceName = "Kinozal"
        case "megapeer": niceName = "MegaPeer"
        case "bitru": niceName = "BitRu"
        case "torrentby": niceName = "TorrentBy"
        case "toloka": niceName = "Toloka"
        case "selezen": niceName = "Selezen"
        case "lostfilm": niceName = "LostFilm"
        case "aniliberty": niceName = "AniLiberty (AniLibria)"
        case "animelayer": niceName = "AnimeLayer"
        case "anidub": niceName = "AniDub"
        case "anifilm": niceName = "AniFilm"
        case "nyaa": niceName = "Nyaa.si"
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

        let badge: String
        switch lower {
        case "aniliberty", "animelayer", "anidub", "anifilm", "nyaa":
            badge = "Аниме"
        case "lostfilm":
            badge = "Сериалы"
        case "selezen":
            badge = "4K"
        case "1337x", "yts", "rarbg":
            badge = "EN"
        default:
            badge = "RU"
        }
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
