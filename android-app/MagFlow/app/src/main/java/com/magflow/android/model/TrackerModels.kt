package com.magflow.android.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

@Serializable
enum class TrackerKind {
    @SerialName("jacred") JACRED,
    @SerialName("torznab") TORZNAB,
    @SerialName("json_api") JSON_API,
    @SerialName("html") HTML_MAGNET,
    @SerialName("yts") YTS;

    val displayName: String
        get() = when (this) {
            JACRED -> "JacRed / JSON"
            TORZNAB -> "Torznab / Jackett"
            JSON_API -> "Custom JSON API"
            HTML_MAGNET -> "HTML / Трекер"
            YTS -> "YTS API"
        }
}

@Serializable
data class TrackerSource(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val kind: TrackerKind = TrackerKind.JACRED,
    val url: String,
    val searchPath: String = "/api/v1.0/torrents?search={query}",
    val trackerFilter: String = "",
    val apiKey: String = "",
    val cookie: String = "",
    val headers: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val badge: String = "RU",
    val resultsPath: String = "",
    val titleField: String = "title",
    val magnetField: String = "magnet",
    val sizeField: String = "size",
    val seedersField: String = "sid",
    val leechersField: String = "pir",
    val trackerField: String = "tracker",
    val qualityField: String = "quality",
    val posterField: String = "poster"
)

enum class StreamSpeedTier(val label: String) {
    INSTANT("Быстрый старт"),
    OPTIMAL("Плавный поток"),
    HEAVY("Крупный файл"),
    LOW_SEEDS("Мало сидов")
}

data class TrackerSearchResult(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val magnetUri: String,
    val sizeBytes: Long = 0L,
    val sizeLabel: String = "",
    val seeders: Int = 0,
    val leechers: Int = 0,
    val trackerName: String,
    val sourceId: String,
    val quality: String = "",
    val voice: String = "",
    val year: Int? = null,
    val posterUrl: String? = null,
    val detailsUrl: String? = null
) {
    val formattedSize: String
        get() = when {
            sizeBytes > 0L -> Formatters.bytes(sizeBytes)
            sizeLabel.isNotBlank() -> sizeLabel
            else -> "—"
        }

    val badges: List<String>
        get() = extractMediaBadges(title, quality, voice)

    /** Estimated average video bitrate in Mbps (assuming ~105 min movie). */
    val estimatedBitrateMbps: Double
        get() = if (sizeBytes <= 0L) 0.0 else (sizeBytes * 8.0) / (6300.0 * 1_000_000.0)

    val streamSpeedTier: StreamSpeedTier
        get() {
            val gb = sizeBytes / (1024.0 * 1024.0 * 1024.0)
            return when {
                seeders < 3 -> StreamSpeedTier.LOW_SEEDS
                sizeBytes > 0L && gb <= 5.5 && seeders >= 8 -> StreamSpeedTier.INSTANT
                sizeBytes > 0L && gb <= 12.0 && seeders >= 5 -> StreamSpeedTier.OPTIMAL
                sizeBytes == 0L && seeders >= 10 -> StreamSpeedTier.OPTIMAL
                else -> StreamSpeedTier.HEAVY
            }
        }

    /**
     * YouTube-style instant streamability score:
     * Strongly favors high-seed 720p/1080p releases in the 700 MB – 5.5 GB sweet spot
     * (~1–7 Mbps) that start in seconds without buffering, while keeping 4K/Remuxes accessible.
     */
    fun streamabilityScore(): Double {
        var score = kotlin.math.ln((seeders.coerceAtLeast(0) + 1).toDouble()) * 48.0
        if (seeders < 2) score -= 180.0
        else if (seeders < 5) score -= 70.0
        else if (seeders >= 25) score += 25.0

        val gb = sizeBytes / (1024.0 * 1024.0 * 1024.0)
        if (sizeBytes > 0L) {
            score += when {
                gb in 0.6..5.5 -> 125.0
                gb in 5.5..10.5 -> 65.0
                gb in 0.25..0.6 -> 45.0
                gb in 10.5..18.0 -> -15.0
                gb > 18.0 -> -110.0
                else -> -25.0
            }
        }

        val h = detectResolutionHeight(title, quality)
        score += when (h) {
            1080 -> 36.0
            720 -> 28.0
            1440 -> 14.0
            2160 -> if (gb in 0.1..14.0) 12.0 else -35.0
            480 -> 5.0
            else -> 0.0
        }

        val upper = title.uppercase()
        if (upper.contains("REMUX") || upper.contains("BDMV") || upper.contains("ISO")) score -= 65.0
        if (upper.contains("WEB-DL") || upper.contains("WEBDL") || upper.contains("BDRIP") || upper.contains("HEVC")) score += 18.0
        return score
    }
}

data class TrackerSourceStatus(
    val sourceId: String,
    val sourceName: String,
    val count: Int,
    val error: String? = null
)

data class CinemaPlaylistItem(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val streamUrl: String,
    val torrentId: String? = null,
    val fileIndex: Int? = null,
    val sizeBytes: Long = 0L
)

data class CinemaQualityVariant(
    val id: String,
    val qualityLabel: String,
    val resolutionHeight: Int,
    val title: String,
    val magnetUri: String,
    val sizeBytes: Long,
    val sizeFormatted: String,
    val seeders: Int,
    val trackerName: String,
    val badges: List<String>
)

data class CinemaPlaybackRequest(
    val playlist: List<CinemaPlaylistItem>,
    val startIndex: Int = 0,
    val qualityVariants: List<CinemaQualityVariant> = emptyList(),
    val activeQualityId: String? = null,
    val initialSeekMs: Long = 0L,
    val relatedResults: List<TrackerSearchResult> = emptyList()
)

object MagnetBooster {
    private val publicTrackers = listOf(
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
    )

    /** Appends fast public UDP/HTTP trackers so BEP 9 metadata and swarm peers connect in 1-3s instead of waiting on DHT. */
    fun boost(rawMagnet: String): String {
        val trimmed = rawMagnet.trim()
        if (!trimmed.startsWith("magnet:", ignoreCase = true)) return trimmed
        val lower = trimmed.lowercase()
        val sb = StringBuilder(trimmed)
        for (tr in publicTrackers) {
            val encoded = java.net.URLEncoder.encode(tr, "UTF-8")
            if (!lower.contains(tr.lowercase()) && !lower.contains(encoded.lowercase())) {
                sb.append("&tr=").append(encoded)
            }
        }
        return sb.toString()
    }
}

fun detectResolutionHeight(title: String, explicitQuality: String = ""): Int {
    val upper = "$title $explicitQuality".uppercase()
    return when {
        upper.contains("4320") || upper.contains("8K") -> 4320
        upper.contains("2160") || upper.contains("4K") || upper.contains("UHD") -> 2160
        upper.contains("1440") || upper.contains("2K") || upper.contains("QHD") -> 1440
        upper.contains("1080") || upper.contains("FHD") || upper.contains("FULLHD") -> 1080
        upper.contains("720") || Regex("\\bHD\\b").containsMatchIn(upper) -> 720
        upper.contains("576") || upper.contains("480") || upper.contains("DVDRIP") -> 480
        upper.contains("360") -> 360
        else -> 0
    }
}

fun qualityLabelForHeight(height: Int, badges: List<String> = emptyList()): String {
    val base = when (height) {
        4320 -> "4320p 8K"
        2160 -> "2160p 4K"
        1440 -> "1440p 2K"
        1080 -> "1080p HD"
        720 -> "720p HD"
        480 -> "480p"
        360 -> "360p"
        else -> "Оригинал"
    }
    val extra = when {
        badges.contains("DV") -> " DV"
        badges.contains("HDR") -> " HDR"
        badges.contains("60fps") -> " 60fps"
        else -> ""
    }
    return "$base$extra"
}

fun pickFastestStreamable(results: List<TrackerSearchResult>): TrackerSearchResult? =
    results.maxByOrNull { it.streamabilityScore() }

fun buildQualityVariants(
    selected: TrackerSearchResult,
    allResults: List<TrackerSearchResult>
): List<CinemaQualityVariant> {
    val pool = (listOf(selected) + allResults).distinctBy { it.id }
    val selectedHeight = detectResolutionHeight(selected.title, selected.quality)

    // Pick the selected item + most streamable candidate per distinct resolution tier
    val byBucket = linkedMapOf<Int, TrackerSearchResult>()
    byBucket[selectedHeight] = selected

    for (res in pool.sortedByDescending { it.streamabilityScore() }) {
        val h = detectResolutionHeight(res.title, res.quality)
        if (!byBucket.containsKey(h)) {
            byBucket[h] = res
        }
    }

    // Always include a lightweight fast-start (<5.5 GB) high-seed alternative if selected is heavy (>7 GB)
    val extras = mutableListOf<TrackerSearchResult>()
    if (selected.sizeBytes > 7L * 1024 * 1024 * 1024) {
        pool.filter { it.id != selected.id && it.sizeBytes in (350L * 1024 * 1024)..(5_500_000_000L) }
            .maxByOrNull { it.streamabilityScore() }
            ?.let { light ->
                if (byBucket.values.none { it.id == light.id }) extras.add(light)
            }
    }

    return (byBucket.values + extras)
        .distinctBy { it.id }
        .map { r ->
            val h = detectResolutionHeight(r.title, r.quality)
            val b = r.badges
            val label = if (extras.any { it.id == r.id }) {
                "${qualityLabelForHeight(h, b)} · быстрый"
            } else {
                qualityLabelForHeight(h, b)
            }
            CinemaQualityVariant(
                id = r.id,
                qualityLabel = label,
                resolutionHeight = h,
                title = r.title,
                magnetUri = r.magnetUri,
                sizeBytes = r.sizeBytes,
                sizeFormatted = r.formattedSize,
                seeders = r.seeders,
                trackerName = r.trackerName,
                badges = b
            )
        }
        .sortedWith(compareByDescending<CinemaQualityVariant> { it.resolutionHeight }.thenByDescending { it.seeders })
}

fun extractMediaBadges(title: String, explicitQuality: String = "", voice: String = ""): List<String> {
    val upper = "$title $explicitQuality".uppercase()
    val out = mutableListOf<String>()
    when {
        upper.contains("4320") || upper.contains("8K") -> out.add("8K")
        upper.contains("2160") || upper.contains("4K") || upper.contains("UHD") -> out.add("4K")
        upper.contains("1440") || upper.contains("2K") -> out.add("1440p")
        upper.contains("1080P") || upper.contains("1080I") || upper.contains("1080") -> out.add("1080p")
        upper.contains("720P") || upper.contains("720") -> out.add("720p")
        upper.contains("480P") || upper.contains("480") || upper.contains("DVDRIP") -> out.add("480p")
        upper.contains("360P") -> out.add("360p")
    }
    if (upper.contains("DOLBY VISION") || Regex("\\bDV\\b").containsMatchIn(upper)) out.add("DV")
    if (upper.contains("HDR10+") || upper.contains("HDR")) out.add("HDR")
    if (upper.contains("60FPS") || upper.contains("60 FPS")) out.add("60fps")
    when {
        upper.contains("AV1") -> out.add("AV1")
        upper.contains("HEVC") || upper.contains("X265") || upper.contains("H.265") || upper.contains("H265") -> out.add("HEVC")
    }
    when {
        upper.contains("REMUX") -> out.add("Remux")
        upper.contains("BLURAY") || upper.contains("BDRIP") || upper.contains("BDREMUX") -> out.add("BDRip")
        upper.contains("WEB-DL") || upper.contains("WEBDL") -> out.add("WEB-DL")
        upper.contains("WEBRIP") -> out.add("WEBRip")
    }
    if (voice.isNotBlank()) {
        out.add(voice.take(18))
    } else if (upper.contains("DUB") || upper.contains("ДУБЛЯЖ") || upper.contains("ЛИЦЕНЗИЯ")) {
        out.add("Дубляж")
    }
    return out.distinct().take(5)
}

object TrackerPresets {
    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    const val CURRENT_PRESETS_VERSION = 2

    fun defaultSources(): List<TrackerSource> = listOf(
        // RU Cinema & General (live-verified on jr.maxvol.pro)
        TrackerSource(
            id = "preset-rutracker-jacred",
            name = "RuTracker",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=rutracker",
            trackerFilter = "rutracker",
            badge = "RU",
            enabled = true
        ),
        TrackerSource(
            id = "preset-rutor-jacred",
            name = "Rutor",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=rutor",
            trackerFilter = "rutor",
            badge = "RU",
            enabled = true
        ),
        TrackerSource(
            id = "preset-nnmclub-jacred",
            name = "NNM-Club",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=nnmclub",
            trackerFilter = "nnmclub",
            badge = "RU",
            enabled = true
        ),
        TrackerSource(
            id = "preset-kinozal-jacred",
            name = "Kinozal",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=kinozal",
            trackerFilter = "kinozal",
            badge = "RU",
            enabled = true
        ),
        TrackerSource(
            id = "preset-bitru-jacred",
            name = "BitRu",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=bitru",
            trackerFilter = "bitru",
            badge = "RU",
            enabled = true
        ),
        TrackerSource(
            id = "preset-megapeer-jacred",
            name = "MegaPeer",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=megapeer",
            trackerFilter = "megapeer",
            badge = "RU",
            enabled = true
        ),
        TrackerSource(
            id = "preset-torrentby-jacred",
            name = "TorrentBy",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=torrentby",
            trackerFilter = "torrentby",
            badge = "RU",
            enabled = true
        ),
        TrackerSource(
            id = "preset-selezen-jacred",
            name = "Selezen",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=selezen",
            trackerFilter = "selezen",
            badge = "4K",
            enabled = true
        ),
        TrackerSource(
            id = "preset-lostfilm-jacred",
            name = "LostFilm",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=lostfilm",
            trackerFilter = "lostfilm",
            badge = "Сериалы",
            enabled = true
        ),
        // Anime Trackers (RU Dubs + Global Subs/Dubs — all live-verified)
        TrackerSource(
            id = "preset-aniliberty-jacred",
            name = "AniLiberty (AniLibria)",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=aniliberty",
            trackerFilter = "aniliberty",
            badge = "Аниме",
            enabled = true
        ),
        TrackerSource(
            id = "preset-animelayer-jacred",
            name = "AnimeLayer",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=animelayer",
            trackerFilter = "animelayer",
            badge = "Аниме",
            enabled = true
        ),
        TrackerSource(
            id = "preset-anidub-jacred",
            name = "AniDub",
            kind = TrackerKind.JACRED,
            url = "https://jr.maxvol.pro",
            searchPath = "/api/v1.0/torrents?search={query}&tracker=anidub",
            trackerFilter = "anidub",
            badge = "Аниме",
            enabled = true
        ),
        TrackerSource(
            id = "preset-nyaa-rss",
            name = "Nyaa.si",
            kind = TrackerKind.TORZNAB,
            url = "https://nyaa.si",
            searchPath = "/?page=rss&c=1_0&q={query}",
            badge = "Аниме",
            enabled = true
        ),
        // Global 4K / EN Movies & General (independent of JacRed)
        TrackerSource(
            id = "preset-yts-accel",
            name = "YTS",
            kind = TrackerKind.YTS,
            url = "https://movies-api.accel.li",
            searchPath = "/api/v2/list_movies.json?query_term={query}&sort_by=seeds&limit=25",
            badge = "4K/EN",
            enabled = true
        ),
        TrackerSource(
            id = "preset-apibay-en",
            name = "PirateBay",
            kind = TrackerKind.JSON_API,
            url = "https://apibay.org",
            searchPath = "/q.php?q={query}",
            badge = "EN",
            titleField = "name",
            magnetField = "magnet",
            sizeField = "size",
            seedersField = "seeders",
            leechersField = "leechers",
            enabled = true
        )
    )

    /** Automatically upgrades broken legacy preset hosts and merges newly added verified presets once. */
    fun migrateLegacySources(saved: List<TrackerSource>, savedVersion: Int = CURRENT_PRESETS_VERSION): List<TrackerSource> {
        val upgraded = saved.map { src ->
            when {
                src.url.contains("jacred.xyz", ignoreCase = true) ->
                    src.copy(url = "https://jr.maxvol.pro")
                src.searchPath.contains("tracker=anilibria", ignoreCase = true) ->
                    src.copy(
                        name = "AniLiberty (AniLibria)",
                        searchPath = src.searchPath.replace("tracker=anilibria", "tracker=aniliberty", ignoreCase = true),
                        trackerFilter = "aniliberty"
                    )
                src.id == "preset-yts-api" && src.url.contains("yts.mx", ignoreCase = true) ->
                    src.copy(
                        id = "preset-yts-accel",
                        name = "YTS",
                        kind = TrackerKind.YTS,
                        url = "https://movies-api.accel.li",
                        searchPath = "/api/v2/list_movies.json?query_term={query}&sort_by=seeds&limit=25",
                        badge = "4K/EN"
                    )
                else -> src
            }
        }
        if (savedVersion >= CURRENT_PRESETS_VERSION) return upgraded
        val existingIds = upgraded.map { it.id }.toSet()
        val missingDefaults = defaultSources().filter { it.id !in existingIds }
        return upgraded + missingDefaults
    }

    val templates: List<Pair<String, String>> = listOf(
        "Аниме-набор" to """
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
        """.trimIndent(),
        "Все RU трекеры" to """
            {
              "host": "https://jr.maxvol.pro",
              "trackers": ["rutracker", "rutor", "nnmclub", "kinozal", "bitru", "megapeer", "torrentby", "selezen", "lostfilm", "aniliberty", "animelayer", "anidub"]
            }
        """.trimIndent(),
        "Jackett / Prowlarr" to """
            {
              "name": "Jackett — RuTracker",
              "type": "torznab",
              "url": "http://127.0.0.1:9117/api/v2.0/indexers/rutracker/results/torznab",
              "apiKey": "ВАШ_JACKETT_API_KEY",
              "badge": "RU"
            }
        """.trimIndent(),
        "Прямой Rutor (HTML)" to """
            {
              "name": "Rutor Direct",
              "type": "html",
              "url": "https://rutor.info",
              "searchPath": "/search/0/0/100/2/{query}",
              "badge": "RU"
            }
        """.trimIndent(),
        "Свой JSON API" to """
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
        """.trimIndent()
    )

    fun exportToJson(sources: List<TrackerSource>): String = prettyJson.encodeToString(sources)
}

object TrackerJsonParser {
    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Parses virtually any tracker JSON snippet pasted by the user:
     * 1. Single TrackerSource JSON object `{ "name": "RuTracker", "url": "...", ... }`
     * 2. Array of tracker objects `[ { ... }, { ... } ]`
     * 3. Wrapped `{ "trackers": [...] }`, `{ "sources": [...] }`, `{ "indexers": [...] }`, `{ "plugins": [...] }`
     * 4. Shorthand JacRed/Jackett bundle: `{ "host": "https://jacred.xyz", "apikey": "...", "trackers": ["rutracker", "rutor"] }`
     */
    fun parseFlexibleJson(rawInput: String): Result<List<TrackerSource>> = runCatching {
        val trimmed = rawInput.trim()
        require(trimmed.isNotEmpty()) { "Вставьте JSON-конфиг трекеров" }
        val root = lenientJson.parseToJsonElement(trimmed)
        val parsed = extractSources(root)
        require(parsed.isNotEmpty()) { "Не найдено ни одного трекера в JSON. Укажите хотя бы поле url/host." }
        parsed
    }

    private fun extractSources(element: JsonElement): List<TrackerSource> {
        return when (element) {
            is JsonArray -> element.mapNotNull { parseSingleObject(it) }
            is JsonObject -> {
                // Shorthand bundle: { "host": "...", "apikey": "...", "trackers": ["rutracker", "rutor"] }
                val host = element.stringVal("host", "server", "baseUrl", "base_url", "jacred", "jackett")
                val apiKey = element.stringVal("apikey", "apiKey", "api_key", "key", "token").orEmpty()
                val cookie = element.stringVal("cookie", "cookies").orEmpty()
                val headers = element.headersMap()

                val arrayField = element["trackers"]
                    ?: element["sources"]
                    ?: element["indexers"]
                    ?: element["plugins"]
                    ?: element["items"]

                if (arrayField is JsonArray) {
                    val out = mutableListOf<TrackerSource>()
                    for (item in arrayField) {
                        if (item is JsonPrimitive && item.isString && !host.isNullOrBlank()) {
                            val trackerSlug = item.content.trim()
                            if (trackerSlug.isNotEmpty()) {
                                out.add(
                                    buildBundleTracker(
                                        host = host,
                                        slug = trackerSlug,
                                        apiKey = apiKey,
                                        cookie = cookie,
                                        headers = headers,
                                        explicitType = element.stringVal("type", "kind")
                                    )
                                )
                            }
                        } else {
                            parseSingleObject(item, fallbackHost = host, fallbackApiKey = apiKey)?.let { out.add(it) }
                        }
                    }
                    if (out.isNotEmpty()) return out
                }

                // Single tracker object
                listOfNotNull(parseSingleObject(element))
            }
            else -> emptyList()
        }
    }

    private fun buildBundleTracker(
        host: String,
        slug: String,
        apiKey: String,
        cookie: String,
        headers: Map<String, String>,
        explicitType: String?
    ): TrackerSource {
        val cleanHost = host.trim().trimEnd('/')
        val lower = slug.lowercase().let { if (it == "anilibria") "aniliberty" else it }
        val niceName = when (lower) {
            "rutracker" -> "RuTracker"
            "rutor" -> "Rutor"
            "nnmclub", "nnm-club", "nnm" -> "NNM-Club"
            "kinozal" -> "Kinozal"
            "megapeer" -> "MegaPeer"
            "bitru" -> "BitRu"
            "torrentby" -> "TorrentBy"
            "toloka" -> "Toloka"
            "selezen" -> "Selezen"
            "lostfilm" -> "LostFilm"
            "aniliberty" -> "AniLiberty (AniLibria)"
            "animelayer" -> "AnimeLayer"
            "anidub" -> "AniDub"
            "anifilm" -> "AniFilm"
            "nyaa" -> "Nyaa.si"
            "korsars" -> "Korsars"
            "ultradox" -> "UltraDox"
            "1337x" -> "1337x"
            "all" -> "Все трекеры"
            else -> slug.replaceFirstChar { it.uppercase() }
        }
        val kind = when {
            explicitType != null -> detectKind(explicitType, cleanHost, "")
            cleanHost.lowercase().contains("torznab") || cleanHost.lowercase().contains("/indexers/") -> TrackerKind.TORZNAB
            else -> TrackerKind.JACRED
        }
        val searchPath = when (kind) {
            TrackerKind.TORZNAB -> "/api/v2.0/indexers/$lower/results/torznab/api?t=search&q={query}&apikey={apikey}"
            else -> {
                val base = if (lower == "all") "/api/v1.0/torrents?search={query}" else "/api/v1.0/torrents?search={query}&tracker=$lower"
                if (apiKey.isNotBlank()) "$base&apikey={apikey}" else base
            }
        }
        val badge = when (lower) {
            "aniliberty", "animelayer", "anidub", "anifilm", "nyaa" -> "Аниме"
            "lostfilm" -> "Сериалы"
            "selezen" -> "4K"
            "1337x", "yts", "rarbg" -> "EN"
            else -> "RU"
        }
        return TrackerSource(
            name = niceName,
            kind = kind,
            url = cleanHost,
            searchPath = searchPath,
            trackerFilter = if (lower == "all") "" else lower,
            apiKey = apiKey,
            cookie = cookie,
            headers = headers,
            enabled = true,
            badge = badge
        )
    }

    private fun parseSingleObject(
        element: JsonElement,
        fallbackHost: String? = null,
        fallbackApiKey: String = ""
    ): TrackerSource? {
        val obj = element as? JsonObject ?: return null
        val rawUrl = obj.stringVal("url", "baseUrl", "base_url", "host", "endpoint", "api")
            ?: fallbackHost
            ?: return null
        val cleanUrl = rawUrl.trim().trimEnd('/')
        if (cleanUrl.isBlank()) return null

        val explicitType = obj.stringVal("type", "kind", "protocol", "engine")
        val rawSearchPath = obj.stringVal("searchPath", "search_path", "searchUrl", "search_url", "path")
        val trackerFilter = obj.stringVal("tracker", "trackerFilter", "tracker_filter", "indexer").orEmpty()
        val apiKey = obj.stringVal("apiKey", "apikey", "api_key", "key", "token") ?: fallbackApiKey
        val cookie = obj.stringVal("cookie", "cookies").orEmpty()
        val headers = obj.headersMap()

        val kind = detectKind(explicitType, cleanUrl, rawSearchPath.orEmpty())
        val defaultPath = when (kind) {
            TrackerKind.JACRED -> {
                val q = if (trackerFilter.isNotBlank()) "/api/v1.0/torrents?search={query}&tracker=$trackerFilter" else "/api/v1.0/torrents?search={query}"
                if (apiKey.isNotBlank()) "$q&apikey={apikey}" else q
            }
            TrackerKind.TORZNAB -> {
                if (cleanUrl.contains("?") || cleanUrl.endsWith("/api")) {
                    "?t=search&q={query}&apikey={apikey}"
                } else {
                    "/api?t=search&q={query}&apikey={apikey}"
                }
            }
            TrackerKind.YTS -> "/api/v2/list_movies.json?query_term={query}&sort_by=seeds&limit=25"
            TrackerKind.HTML_MAGNET -> {
                when {
                    cleanUrl.contains("rutor", true) -> "/search/0/0/100/2/{query}"
                    cleanUrl.contains("rutracker", true) -> "/forum/tracker.php?nm={query}"
                    cleanUrl.contains("nnm", true) -> "/forum/tracker.php?nm={query}"
                    else -> "/?s={query}"
                }
            }
            TrackerKind.JSON_API -> "/api/search?q={query}"
        }

        val name = obj.stringVal("name", "title", "label")
            ?: trackerFilter.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }
            ?: cleanUrl.removePrefix("https://").removePrefix("http://").substringBefore("/")

        val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
        val badge = obj.stringVal("badge", "tag", "lang", "category") ?: when (kind) {
            TrackerKind.TORZNAB -> "TZB"
            TrackerKind.YTS -> "4K"
            TrackerKind.JSON_API -> "JSON"
            else -> "RU"
        }

        return TrackerSource(
            id = obj.stringVal("id") ?: UUID.randomUUID().toString(),
            name = name,
            kind = kind,
            url = cleanUrl,
            searchPath = rawSearchPath?.takeIf { it.isNotBlank() } ?: defaultPath,
            trackerFilter = trackerFilter,
            apiKey = apiKey,
            cookie = cookie,
            headers = headers,
            enabled = enabled,
            badge = badge.take(8),
            resultsPath = obj.stringVal("resultsPath", "results_path", "itemsPath", "dataPath").orEmpty(),
            titleField = obj.stringVal("titleField", "title_field") ?: "title",
            magnetField = obj.stringVal("magnetField", "magnet_field") ?: "magnet",
            sizeField = obj.stringVal("sizeField", "size_field") ?: "size",
            seedersField = obj.stringVal("seedersField", "seeders_field") ?: "sid",
            leechersField = obj.stringVal("leechersField", "leechers_field") ?: "pir",
            trackerField = obj.stringVal("trackerField", "tracker_field") ?: "tracker",
            qualityField = obj.stringVal("qualityField", "quality_field") ?: "quality",
            posterField = obj.stringVal("posterField", "poster_field") ?: "poster"
        )
    }

    private fun detectKind(explicit: String?, url: String, searchPath: String): TrackerKind {
        val e = explicit?.lowercase()?.trim().orEmpty()
        val combined = "$url $searchPath".lowercase()
        return when {
            e in setOf("torznab", "jackett", "prowlarr", "xml", "rss") -> TrackerKind.TORZNAB
            e in setOf("jacred", "torrserver", "lampa") -> TrackerKind.JACRED
            e in setOf("yts") -> TrackerKind.YTS
            e in setOf("html", "scrape", "scraper", "web", "rutor", "rutracker", "nnmclub") -> TrackerKind.HTML_MAGNET
            e in setOf("json", "json_api", "api", "rest") -> TrackerKind.JSON_API
            combined.contains("torznab") || combined.contains("t=search") || combined.contains("/indexers/") -> TrackerKind.TORZNAB
            combined.contains("yts.") || combined.contains("list_movies.json") -> TrackerKind.YTS
            combined.contains("jacred") || combined.contains("/api/v1.0/torrents") -> TrackerKind.JACRED
            combined.contains("rutor.") || combined.contains("rutracker.") || combined.contains("nnmclub.") -> TrackerKind.HTML_MAGNET
            else -> TrackerKind.JSON_API
        }
    }

    private fun JsonObject.stringVal(vararg keys: String): String? {
        for (k in keys) {
            val v = this[k]?.jsonPrimitive?.contentOrNull?.trim()
            if (!v.isNullOrEmpty()) return v
        }
        return null
    }

    private fun JsonObject.headersMap(): Map<String, String> {
        val hObj = this["headers"] as? JsonObject ?: return emptyMap()
        val out = mutableMapOf<String, String>()
        for ((k, v) in hObj) {
            v.jsonPrimitive.contentOrNull?.let { out[k] = it }
        }
        return out
    }
}
