import Foundation

struct TrackerSearchBatch {
    let results: [TrackerSearchResult]
    let statuses: [TrackerSourceStatus]
}

final class TrackerSearchService {
    static let shared = TrackerSearchService()

    private let session: URLSession
    private static let userAgent =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"

    init() {
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 15
        cfg.timeoutIntervalForResource = 22
        self.session = URLSession(configuration: cfg)
    }

    func fetchRemoteJSON(urlString: String) async throws -> String {
        guard let url = URL(string: urlString.trimmingCharacters(in: .whitespacesAndNewlines)) else {
            throw APIError.invalidURL
        }
        var req = URLRequest(url: url)
        req.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json, text/plain, */*", forHTTPHeaderField: "Accept")
        let (data, resp) = try await session.data(for: req)
        if let http = resp as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw APIError.serverError(http.statusCode, "Не удалось загрузить JSON")
        }
        return String(data: data, encoding: .utf8) ?? ""
    }

    func searchAll(query: String, sources: [TrackerSource]) async -> TrackerSearchBatch {
        let enabled = sources.filter(\.enabled)
        return await withTaskGroup(of: ([TrackerSearchResult], TrackerSourceStatus).self) { group in
            for source in enabled {
                group.addTask {
                    do {
                        let items = try await self.searchSingle(query: query, source: source)
                        return (items, TrackerSourceStatus(sourceId: source.id, sourceName: source.name, count: items.count, error: nil))
                    } catch {
                        return ([], TrackerSourceStatus(sourceId: source.id, sourceName: source.name, count: 0, error: error.localizedDescription))
                    }
                }
            }

            var allResults: [TrackerSearchResult] = []
            var statuses: [TrackerSourceStatus] = []
            for await (items, status) in group {
                allResults.append(contentsOf: items)
                statuses.append(status)
            }

            // Deduplicate by magnet info_hash prefix
            var seen = Set<String>()
            let deduped = allResults.filter { item in
                let key = item.magnetUri.lowercased().components(separatedBy: "&").first ?? item.title
                return seen.insert(key).inserted
            }.sorted { $0.seeders > $1.seeders }

            statuses.sort { $0.sourceName < $1.sourceName }
            return TrackerSearchBatch(results: deduped, statuses: statuses)
        }
    }

    private func searchSingle(query: String, source: TrackerSource) async throws -> [TrackerSearchResult] {
        let encodedQuery = query.trimmingCharacters(in: .whitespacesAndNewlines)
            .addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? query
        let encodedKey = source.apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
            .addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? source.apiKey

        let fullURLString = buildSearchURL(source: source, encodedQuery: encodedQuery, encodedKey: encodedKey)
        guard let url = URL(string: fullURLString) else {
            throw APIError.invalidURL
        }

        var req = URLRequest(url: url)
        req.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json, application/xml, text/xml, text/html, */*", forHTTPHeaderField: "Accept")
        if !source.cookie.isEmpty {
            req.setValue(source.cookie.trimmingCharacters(in: .whitespacesAndNewlines), forHTTPHeaderField: "Cookie")
        }
        if !source.apiKey.isEmpty && !fullURLString.contains(encodedKey) && source.kind == .jsonApi {
            req.setValue("Bearer \(source.apiKey)", forHTTPHeaderField: "Authorization")
        }
        for (k, v) in source.headers where !k.isEmpty {
            req.setValue(v, forHTTPHeaderField: k)
        }

        let (data, resp) = try await session.data(for: req)
        if let http = resp as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw APIError.serverError(http.statusCode, "HTTP \(http.statusCode)")
        }
        guard let body = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .windowsCP1251),
              !body.isEmpty else {
            return []
        }

        switch source.kind {
        case .yts:
            return parseYTS(data: data, source: source)
        case .torznab:
            return parseTorznabXML(body, source: source)
        case .htmlMagnet:
            return parseHTMLMagnets(body, source: source)
        case .jacred, .jsonApi:
            if body.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("<") {
                return parseTorznabXML(body, source: source)
            }
            return parseGenericJSON(data: data, source: source)
        }
    }

    private func buildSearchURL(source: TrackerSource, encodedQuery: String, encodedKey: String) -> String {
        let base = source.url.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let path = source.searchPath.trimmingCharacters(in: .whitespacesAndNewlines)
        let combined: String
        if path.hasPrefix("http://") || path.hasPrefix("https://") {
            combined = path
        } else if path.isEmpty {
            combined = base
        } else if path.hasPrefix("?") || path.hasPrefix("/") {
            combined = "\(base)\(path)"
        } else {
            combined = "\(base)/\(path)"
        }
        return combined
            .replacingOccurrences(of: "{query}", with: encodedQuery)
            .replacingOccurrences(of: "{q}", with: encodedQuery)
            .replacingOccurrences(of: "{apikey}", with: encodedKey)
            .replacingOccurrences(of: "{apiKey}", with: encodedKey)
            .replacingOccurrences(of: "{key}", with: encodedKey)
    }

    private func parseYTS(data: Data, source: TrackerSource) -> [TrackerSearchResult] {
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let dataObj = root["data"] as? [String: Any],
              let movies = dataObj["movies"] as? [[String: Any]] else {
            return []
        }
        var out: [TrackerSearchResult] = []
        for movie in movies {
            guard let movieTitle = (movie["title_long"] as? String) ?? (movie["title"] as? String) else { continue }
            let year = movie["year"] as? Int
            let poster = (movie["medium_cover_image"] as? String) ?? (movie["large_cover_image"] as? String)
            guard let torrents = movie["torrents"] as? [[String: Any]] else { continue }
            for t in torrents {
                guard let hash = t["hash"] as? String else { continue }
                let quality = (t["quality"] as? String) ?? ""
                let type = ((t["type"] as? String) ?? "").uppercased()
                let sizeBytes = uint64Val(t["size_bytes"])
                let sizeStr = (t["size"] as? String) ?? ""
                let seeds = intVal(t["seeds"])
                let peers = intVal(t["peers"])
                let fullTitle = "\(movieTitle) [\(quality) \(type)]".trimmingCharacters(in: .whitespaces)
                out.append(
                    TrackerSearchResult(
                        title: fullTitle,
                        magnetUri: buildMagnetFromHash(hash, title: fullTitle),
                        sizeBytes: sizeBytes,
                        sizeLabel: sizeStr,
                        seeders: seeds,
                        leechers: peers,
                        trackerName: source.name,
                        sourceId: source.id,
                        quality: quality,
                        year: year,
                        posterUrl: poster
                    )
                )
            }
        }
        return out
    }

    private func parseGenericJSON(data: Data, source: TrackerSource) -> [TrackerSearchResult] {
        guard let root = try? JSONSerialization.jsonObject(with: data),
              let items = locateArray(in: root, path: source.resultsPath) else {
            return []
        }

        var out: [TrackerSearchResult] = []
        for el in items {
            guard let obj = el as? [String: Any] else { continue }
            guard let title = strVal(obj, keys: [source.titleField, "title", "Title", "name", "Name", "release"]) else { continue }

            var magnet = strVal(obj, keys: [source.magnetField, "magnet", "MagnetUri", "magnetUri", "magnet_uri", "magnetLink", "link", "Link"]) ?? ""
            if magnet.isEmpty, let hash = strVal(obj, keys: ["info_hash", "infoHash", "infohash", "hash", "btih"]) {
                let isZeroPlaceholder = hash.allSatisfy { $0 == "0" }
                if !isZeroPlaceholder && hash.count >= 32 {
                    magnet = buildMagnetFromHash(hash, title: title)
                }
            }
            guard magnet.lowercased().hasPrefix("magnet:") else { continue }

            let rawSize = obj[source.sizeField] ?? obj["size"] ?? obj["Size"] ?? obj["size_bytes"] ?? obj["sizeBytes"]
            let (sizeBytes, sizeLabel) = parseSize(rawSize)
            let seeders = intVal(firstAny(obj, keys: [source.seedersField, "sid", "seeders", "Seeders", "seeds", "Seeds"]))
            let leechers = intVal(firstAny(obj, keys: [source.leechersField, "pir", "leechers", "Leechers", "peers", "Peers"]))
            let trackerName = strVal(obj, keys: [source.trackerField, "tracker", "Tracker", "indexer"]) ?? source.name
            let quality = extractQuality(obj, key: source.qualityField)
            let voice = extractVoice(obj)
            let poster = strVal(obj, keys: [source.posterField, "poster", "cover", "image"])
            let yearRaw = intVal(firstAny(obj, keys: ["relased", "released", "year"]))
            let year = (1900...2099).contains(yearRaw) ? yearRaw : nil

            out.append(
                TrackerSearchResult(
                    title: decodeHTMLEntities(title),
                    magnetUri: magnet,
                    sizeBytes: sizeBytes,
                    sizeLabel: sizeLabel,
                    seeders: seeders,
                    leechers: leechers,
                    trackerName: trackerName,
                    sourceId: source.id,
                    quality: quality,
                    voice: voice,
                    year: year,
                    posterUrl: poster
                )
            )
        }
        return out
    }

    private func parseTorznabXML(_ xml: String, source: TrackerSource) -> [TrackerSearchResult] {
        let blocks = regexMatches(pattern: #"<item\b[^>]*>([\s\S]*?)</item>"#, in: xml)
        var out: [TrackerSearchResult] = []
        for match in blocks {
            guard match.count > 1 else { continue }
            let block = match[1]
            guard let rawTitle = extractXMLTag(block, tag: "title") else { continue }
            let title = decodeHTMLEntities(rawTitle)
            let attrs = extractTorznabAttrs(block)

            var magnet = attrs["magneturl"] ?? ""
            if magnet.isEmpty, let link = extractXMLTag(block, tag: "link"), link.lowercased().hasPrefix("magnet:") {
                magnet = link
            }
            if magnet.isEmpty, let enc = regexFirstGroup(pattern: #"<enclosure[^>]+url=["']([^"']+)["']"#, in: block),
               enc.lowercased().hasPrefix("magnet:") {
                magnet = enc
            }
            if magnet.isEmpty, let hash = attrs["infohash"] ?? extractXMLTag(block, tag: "nyaa:infoHash"), !hash.isEmpty {
                magnet = buildMagnetFromHash(hash, title: title)
            }
            magnet = decodeHTMLEntities(magnet)
            guard magnet.lowercased().hasPrefix("magnet:") else { continue }

            let nyaaSizeText = extractXMLTag(block, tag: "nyaa:size") ?? ""
            var parsedNyaaSize: UInt64 = 0
            if !nyaaSizeText.isEmpty {
                let sm = regexMatches(pattern: #"(\d+(?:[.,]\d+)?)\s*(TB|GB|MB|KB|ТБ|ГБ|МБ|КБ|GiB|MiB|KiB)"#, in: nyaaSizeText)
                if let first = sm.first, first.count > 2 {
                    parsedNyaaSize = parseHumanSize(numStr: first[1], unit: first[2])
                }
            }
            let sizeBytes = UInt64(extractXMLTag(block, tag: "size") ?? "")
                ?? UInt64(attrs["size"] ?? "")
                ?? parsedNyaaSize
            let seeders = Int(attrs["seeders"] ?? "")
                ?? Int(extractXMLTag(block, tag: "nyaa:seeders") ?? "")
                ?? 0
            let peers = Int(attrs["peers"] ?? "") ?? 0
            let leechers = Int(extractXMLTag(block, tag: "nyaa:leechers") ?? "")
                ?? max(0, peers - seeders)
            let indexer = extractXMLTag(block, tag: "jackettindexer").map(decodeHTMLEntities) ?? source.name

            out.append(
                TrackerSearchResult(
                    title: title,
                    magnetUri: magnet,
                    sizeBytes: sizeBytes,
                    sizeLabel: nyaaSizeText,
                    seeders: seeders,
                    leechers: leechers,
                    trackerName: indexer,
                    sourceId: source.id
                )
            )
        }
        return out
    }

    private func parseHTMLMagnets(_ html: String, source: TrackerSource) -> [TrackerSearchResult] {
        var out: [TrackerSearchResult] = []
        let rows = regexMatches(pattern: #"<tr\b[^>]*>([\s\S]*?)</tr>"#, in: html)
        let magnetPattern = #"magnet:\?xt=urn:btih:[a-zA-Z0-9]{32,40}[^"'\s<>]*"#

        for rowMatch in rows where rowMatch.count > 1 {
            let row = rowMatch[1]
            guard let rawMag = regexFirstMatch(pattern: magnetPattern, in: row) else { continue }
            let mag = decodeHTMLEntities(rawMag)

            let anchors = regexMatches(pattern: #"<a\b[^>]*>([\s\S]*?)</a>"#, in: row)
                .compactMap { $0.count > 1 ? stripTags($0[1]).trimmingCharacters(in: .whitespacesAndNewlines) : nil }
                .filter { $0.count >= 4 && !$0.lowercased().hasPrefix("magnet:") }
            let title = anchors.max(by: { $0.count < $1.count }) ?? extractDnFromMagnet(mag) ?? "Торрент"

            let sizeMatches = regexMatches(pattern: #"(\d+(?:[.,]\d+)?)\s*(TB|GB|MB|KB|ТБ|ГБ|МБ|КБ|GiB|MiB)"#, in: row)
            let sizeBytes: UInt64
            let sizeLabel: String
            if let sm = sizeMatches.first, sm.count > 2 {
                sizeBytes = parseHumanSize(numStr: sm[1], unit: sm[2])
                sizeLabel = sm[0]
            } else {
                sizeBytes = 0
                sizeLabel = ""
            }

            let ints = regexMatches(pattern: #"<td\b[^>]*>\s*(?:<[^>]+>\s*)*(\d{1,6})\s*(?:</[^>]+>\s*)*</td>"#, in: row)
                .compactMap { $0.count > 1 ? Int($0[1]) : nil }
            let seeders = ints.count >= 2 ? ints[ints.count - 2] : (ints.last ?? 0)
            let leechers = ints.count >= 2 ? (ints.last ?? 0) : 0

            out.append(
                TrackerSearchResult(
                    title: decodeHTMLEntities(title),
                    magnetUri: mag,
                    sizeBytes: sizeBytes,
                    sizeLabel: sizeLabel,
                    seeders: seeders,
                    leechers: leechers,
                    trackerName: source.name,
                    sourceId: source.id
                )
            )
        }

        if out.isEmpty {
            let allMags = regexMatches(pattern: magnetPattern, in: html).prefix(40)
            for m in allMags {
                guard let first = m.first else { continue }
                let mag = decodeHTMLEntities(first)
                out.append(
                    TrackerSearchResult(
                        title: extractDnFromMagnet(mag) ?? "Раздача (\(source.name))",
                        magnetUri: mag,
                        trackerName: source.name,
                        sourceId: source.id
                    )
                )
            }
        }
        return out
    }

    // MARK: - Helpers

    private func locateArray(in root: Any, path: String) -> [Any]? {
        if !path.isEmpty {
            var cur: Any? = root
            for part in path.split(separator: ".") {
                cur = (cur as? [String: Any])?[String(part)]
            }
            if let arr = cur as? [Any] { return arr }
        }
        if let arr = root as? [Any] { return arr }
        if let dict = root as? [String: Any] {
            let keys = ["Results", "results", "torrents", "data", "items", "movies", "list"]
            for k in keys {
                if let arr = dict[k] as? [Any] { return arr }
                if let sub = dict[k] as? [String: Any] {
                    for nk in keys {
                        if let arr = sub[nk] as? [Any] { return arr }
                    }
                }
            }
        }
        return nil
    }

    private func parseSize(_ raw: Any?) -> (UInt64, String) {
        if let n = raw as? NSNumber {
            let v = n.uint64Value
            if v > 0 { return (v, "") }
        }
        if let s = raw as? String {
            let trimmed = s.trimmingCharacters(in: .whitespacesAndNewlines)
            if let u = UInt64(trimmed) { return (u, "") }
            let matches = regexMatches(pattern: #"(\d+(?:[.,]\d+)?)\s*(TB|GB|MB|KB|ТБ|ГБ|МБ|КБ|GiB|MiB)"#, in: trimmed)
            if let m = matches.first, m.count > 2 {
                return (parseHumanSize(numStr: m[1], unit: m[2]), trimmed)
            }
            return (0, trimmed)
        }
        return (0, "")
    }

    private func parseHumanSize(numStr: String, unit: String) -> UInt64 {
        let val = Double(numStr.replacingOccurrences(of: ",", with: ".")) ?? 0
        let mult: Double
        switch unit.uppercased() {
        case "TB", "ТБ": mult = 1024 * 1024 * 1024 * 1024
        case "GB", "ГБ", "GIB": mult = 1024 * 1024 * 1024
        case "MB", "МБ", "MIB": mult = 1024 * 1024
        case "KB", "КБ", "KIB": mult = 1024
        default: mult = 1
        }
        return UInt64(max(0, val * mult))
    }

    private func extractQuality(_ dict: [String: Any], key: String) -> String {
        var parts: [String] = []
        let candidates = [key, "quality", "resolution"].filter { !$0.isEmpty }
        for k in candidates {
            if let num = dict[k] as? NSNumber {
                let v = num.intValue
                if v >= 360 {
                    parts.append("\(v)p")
                    break
                }
            } else if let str = dict[k] as? String {
                let trimmed = str.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmed.isEmpty {
                    if let v = Int(trimmed), v >= 360 {
                        parts.append("\(v)p")
                    } else {
                        parts.append(trimmed)
                    }
                    break
                }
            }
        }
        if let vt = strVal(dict, keys: ["videotype"]), !vt.isEmpty, vt.lowercased() != "sdr" {
            parts.append(vt.uppercased())
        }
        return parts.joined(separator: " ")
    }

    private func extractVoice(_ dict: [String: Any]) -> String {
        if let arr = dict["voices"] as? [String], let first = arr.first {
            return first
        }
        return strVal(dict, keys: ["voice", "translation", "audio"]) ?? ""
    }

    private func firstAny(_ dict: [String: Any], keys: [String]) -> Any? {
        for k in keys where !k.isEmpty {
            if let v = dict[k] { return v }
        }
        return nil
    }

    private func strVal(_ dict: [String: Any], keys: [String]) -> String? {
        for k in keys where !k.isEmpty {
            if let s = dict[k] as? String {
                let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
                if !t.isEmpty { return t }
            }
        }
        return nil
    }

    private func intVal(_ raw: Any?) -> Int {
        if let n = raw as? NSNumber { return n.intValue }
        if let s = raw as? String, let v = Int(s.trimmingCharacters(in: .whitespacesAndNewlines)) { return v }
        return 0
    }

    private func uint64Val(_ raw: Any?) -> UInt64 {
        if let n = raw as? NSNumber { return n.uint64Value }
        if let s = raw as? String, let v = UInt64(s.trimmingCharacters(in: .whitespacesAndNewlines)) { return v }
        return 0
    }

    private func extractXMLTag(_ block: String, tag: String) -> String? {
        guard let raw = regexFirstGroup(pattern: "<\(tag)\\b[^>]*>([\\s\\S]*?)</\(tag)>", in: block) else { return nil }
        return raw
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "<![CDATA[", with: "")
            .replacingOccurrences(of: "]]>", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func extractTorznabAttrs(_ block: String) -> [String: String] {
        let matches = regexMatches(pattern: #"torznab:attr[^>]+name=["']([^"']+)["'][^>]+value=["']([^"']+)["']"#, in: block)
        var out: [String: String] = [:]
        for m in matches where m.count > 2 {
            out[m[1].lowercased()] = m[2]
        }
        return out
    }

    private func buildMagnetFromHash(_ hash: String, title: String) -> String {
        let dn = title.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? title
        let trackers = [
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "http://retracker.local/announce"
        ].compactMap { tr -> String? in
            guard let enc = tr.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) else { return nil }
            return "&tr=\(enc)"
        }.joined()
        return "magnet:?xt=urn:btih:\(hash)&dn=\(dn)\(trackers)"
    }

    private func extractDnFromMagnet(_ magnet: String) -> String? {
        guard let raw = regexFirstGroup(pattern: #"[?&]dn=([^&]+)"#, in: magnet) else { return nil }
        return raw.replacingOccurrences(of: "+", with: " ").removingPercentEncoding
    }

    private func stripTags(_ html: String) -> String {
        html.replacingOccurrences(of: #"<[^>]+>"#, with: " ", options: .regularExpression)
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
    }

    private func decodeHTMLEntities(_ text: String) -> String {
        text
            .replacingOccurrences(of: "&amp;", with: "&")
            .replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&#39;", with: "'")
            .replacingOccurrences(of: "&apos;", with: "'")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&nbsp;", with: " ")
    }

    private func regexMatches(pattern: String, in text: String) -> [[String]] {
        guard let re = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { return [] }
        let ns = text as NSString
        let range = NSRange(location: 0, length: ns.length)
        return re.matches(in: text, options: [], range: range).map { match in
            (0..<match.numberOfRanges).map { idx in
                let r = match.range(at: idx)
                return r.location != NSNotFound ? ns.substring(with: r) : ""
            }
        }
    }

    private func regexFirstMatch(pattern: String, in text: String) -> String? {
        regexMatches(pattern: pattern, in: text).first?.first
    }

    private func regexFirstGroup(pattern: String, in text: String) -> String? {
        let m = regexMatches(pattern: pattern, in: text).first
        return (m != nil && m!.count > 1) ? m![1] : nil
    }
}
