package com.magflow.android.data

import com.magflow.android.model.TrackerKind
import com.magflow.android.model.TrackerSearchResult
import com.magflow.android.model.TrackerSource
import com.magflow.android.model.TrackerSourceStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class TrackerSearchBatch(
    val results: List<TrackerSearchResult>,
    val statuses: List<TrackerSourceStatus>
)

class TrackerSearchEngine {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun fetchRemoteJson(url: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url.trim())
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
    }

    suspend fun searchAll(query: String, sources: List<TrackerSource>): TrackerSearchBatch = coroutineScope {
        val enabled = sources.filter { it.enabled }
        val jobs = enabled.map { source ->
            async(Dispatchers.IO) {
                try {
                    val items = searchSingle(query, source)
                    items to TrackerSourceStatus(source.id, source.name, items.size, null)
                } catch (e: Exception) {
                    emptyList<TrackerSearchResult>() to TrackerSourceStatus(
                        source.id,
                        source.name,
                        0,
                        e.localizedMessage ?: "Ошибка сети"
                    )
                }
            }
        }
        val pairs = jobs.awaitAll()
        val allResults = pairs.flatMap { it.first }
            .distinctBy { it.magnetUri.lowercase().substringBefore("&").ifBlank { it.title } }
            .sortedByDescending { it.seeders }
        val statuses = pairs.map { it.second }
        TrackerSearchBatch(allResults, statuses)
    }

    private fun searchSingle(query: String, source: TrackerSource): List<TrackerSearchResult> {
        val encodedQuery = URLEncoder.encode(query.trim(), "UTF-8")
        val encodedKey = URLEncoder.encode(source.apiKey.trim(), "UTF-8")
        val fullUrl = buildSearchUrl(source, encodedQuery, encodedKey)

        val reqBuilder = Request.Builder()
            .url(fullUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, application/xml, text/xml, text/html, */*")
            .get()

        if (source.cookie.isNotBlank()) {
            reqBuilder.header("Cookie", source.cookie.trim())
        }
        if (source.apiKey.isNotBlank() && !fullUrl.contains(encodedKey) && source.kind == TrackerKind.JSON_API) {
            reqBuilder.header("Authorization", "Bearer ${source.apiKey.trim()}")
        }
        for ((k, v) in source.headers) {
            if (k.isNotBlank()) reqBuilder.header(k.trim(), v.trim())
        }

        val body = client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }

        if (body.isBlank()) return emptyList()

        return when (source.kind) {
            TrackerKind.YTS -> parseYtsJson(body, source)
            TrackerKind.TORZNAB -> parseTorznabXml(body, source)
            TrackerKind.HTML_MAGNET -> parseHtmlMagnets(body, source)
            TrackerKind.JACRED, TrackerKind.JSON_API -> {
                val trimmed = body.trimStart()
                if (trimmed.startsWith("<")) {
                    parseTorznabXml(body, source)
                } else {
                    parseGenericJson(body, source)
                }
            }
        }
    }

    private fun buildSearchUrl(source: TrackerSource, encodedQuery: String, encodedKey: String): String {
        val base = source.url.trim().trimEnd('/')
        val path = source.searchPath.trim()
        val combined = when {
            path.startsWith("http://") || path.startsWith("https://") -> path
            path.isEmpty() -> base
            path.startsWith("?") -> "$base$path"
            path.startsWith("/") -> "$base$path"
            else -> "$base/$path"
        }
        return combined
            .replace("{query}", encodedQuery)
            .replace("{q}", encodedQuery)
            .replace("{apikey}", encodedKey)
            .replace("{apiKey}", encodedKey)
            .replace("{key}", encodedKey)
    }

    private fun parseYtsJson(body: String, source: TrackerSource): List<TrackerSearchResult> {
        val root = json.parseToJsonElement(body).jsonObject
        val movies = root["data"]?.jsonObject?.get("movies") as? JsonArray ?: return emptyList()
        val out = mutableListOf<TrackerSearchResult>()
        for (movieEl in movies) {
            val movie = movieEl as? JsonObject ?: continue
            val movieTitle = movie["title_long"]?.jsonPrimitive?.contentOrNull
                ?: movie["title"]?.jsonPrimitive?.contentOrNull
                ?: continue
            val year = movie["year"]?.jsonPrimitive?.intOrNull
            val poster = movie["medium_cover_image"]?.jsonPrimitive?.contentOrNull
                ?: movie["large_cover_image"]?.jsonPrimitive?.contentOrNull
            val torrents = movie["torrents"] as? JsonArray ?: continue
            for (tEl in torrents) {
                val t = tEl as? JsonObject ?: continue
                val hash = t["hash"]?.jsonPrimitive?.contentOrNull ?: continue
                val quality = t["quality"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val type = t["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sizeBytes = t["size_bytes"]?.jsonPrimitive?.longOrNull ?: 0L
                val sizeStr = t["size"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val seeds = t["seeds"]?.jsonPrimitive?.intOrNull ?: 0
                val peers = t["peers"]?.jsonPrimitive?.intOrNull ?: 0
                val fullTitle = "$movieTitle [$quality ${type.uppercase()}]".trim()
                val magnet = buildMagnetFromHash(hash, fullTitle)
                out.add(
                    TrackerSearchResult(
                        title = fullTitle,
                        magnetUri = magnet,
                        sizeBytes = sizeBytes,
                        sizeLabel = sizeStr,
                        seeders = seeds,
                        leechers = peers,
                        trackerName = source.name,
                        sourceId = source.id,
                        quality = quality,
                        year = year,
                        posterUrl = poster
                    )
                )
            }
        }
        return out
    }

    private fun parseGenericJson(body: String, source: TrackerSource): List<TrackerSearchResult> {
        val root = json.parseToJsonElement(body)
        val array = locateArray(root, source.resultsPath) ?: return emptyList()
        val out = mutableListOf<TrackerSearchResult>()

        for (el in array) {
            val obj = el as? JsonObject ?: continue
            val title = obj.str(source.titleField, "title", "Title", "name", "Name", "release")
                ?: continue
            var magnet = obj.str(source.magnetField, "magnet", "MagnetUri", "magnetUri", "magnet_uri", "magnetLink", "link", "Link")
                .orEmpty()
            if (magnet.isBlank()) {
                val hash = obj.str("info_hash", "infoHash", "infohash", "hash", "btih")
                if (!hash.isNullOrBlank() && !hash.all { it == '0' }) {
                    magnet = buildMagnetFromHash(hash, title)
                }
            }
            if (!magnet.startsWith("magnet:", ignoreCase = true)) continue

            val rawSize = obj[source.sizeField] ?: obj["size"] ?: obj["Size"] ?: obj["size_bytes"] ?: obj["sizeBytes"]
            val (sizeBytes, sizeLabel) = parseSizeElement(rawSize)
            val seeders = obj.intVal(source.seedersField, "sid", "seeders", "Seeders", "seeds", "Seeds")
            val leechers = obj.intVal(source.leechersField, "pir", "leechers", "Leechers", "peers", "Peers")
            val trackerName = obj.str(source.trackerField, "tracker", "Tracker", "indexer")?.takeIf { it.isNotBlank() }
                ?: source.name
            val rawQualityNum = obj.intVal(source.qualityField, "quality")
            val qualityStr = obj.str(source.qualityField, "quality", "videotype", "resolution").orEmpty()
            val quality = when {
                rawQualityNum >= 2160 -> "2160p"
                rawQualityNum > 0 -> "${rawQualityNum}p"
                else -> qualityStr
            }
            val voice = extractVoice(obj)
            val poster = obj.str(source.posterField, "poster", "cover", "image")
            val year = obj.intVal("relased", "released", "year").takeIf { it in 1900..2099 }

            out.add(
                TrackerSearchResult(
                    title = decodeHtmlEntities(title),
                    magnetUri = magnet,
                    sizeBytes = sizeBytes,
                    sizeLabel = sizeLabel,
                    seeders = seeders,
                    leechers = leechers,
                    trackerName = trackerName,
                    sourceId = source.id,
                    quality = quality,
                    voice = voice,
                    year = year,
                    posterUrl = poster
                )
            )
        }
        return out
    }

    private fun parseTorznabXml(xml: String, source: TrackerSource): List<TrackerSearchResult> {
        val itemRegex = Regex("<item\\b[^>]*>([\\s\\S]*?)</item>", RegexOption.IGNORE_CASE)
        val out = mutableListOf<TrackerSearchResult>()

        for (match in itemRegex.findAll(xml)) {
            val block = match.groupValues[1]
            val title = extractXmlTag(block, "title")?.let { decodeHtmlEntities(it) } ?: continue
            val attrs = extractTorznabAttrs(block)

            var magnet = attrs["magneturl"].orEmpty()
            if (magnet.isBlank()) {
                val link = extractXmlTag(block, "link").orEmpty()
                if (link.startsWith("magnet:", ignoreCase = true)) magnet = link
            }
            if (magnet.isBlank()) {
                val enc = Regex("<enclosure[^>]+url=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .find(block)?.groupValues?.getOrNull(1).orEmpty()
                if (enc.startsWith("magnet:", ignoreCase = true)) magnet = enc
            }
            if (magnet.isBlank()) {
                val hash = attrs["infohash"] ?: extractXmlTag(block, "nyaa:infoHash")
                if (!hash.isNullOrBlank()) magnet = buildMagnetFromHash(hash, title)
            }
            magnet = decodeHtmlEntities(magnet)
            if (!magnet.startsWith("magnet:", ignoreCase = true)) continue

            val nyaaSizeText = extractXmlTag(block, "nyaa:size").orEmpty()
            val nyaaSizeMatch = if (nyaaSizeText.isNotBlank()) {
                Regex("(\\d+(?:[.,]\\d+)?)\\s*(TB|GB|MB|KB|ТБ|ГБ|МБ|КБ|GiB|MiB|KiB)", RegexOption.IGNORE_CASE).find(nyaaSizeText)
            } else null
            val sizeBytes = extractXmlTag(block, "size")?.toLongOrNull()
                ?: attrs["size"]?.toLongOrNull()
                ?: nyaaSizeMatch?.let { parseHumanSize(it.groupValues[1], it.groupValues[2]) }
                ?: 0L
            val seeders = attrs["seeders"]?.toIntOrNull()
                ?: extractXmlTag(block, "nyaa:seeders")?.toIntOrNull()
                ?: 0
            val peers = attrs["peers"]?.toIntOrNull() ?: 0
            val leechers = extractXmlTag(block, "nyaa:leechers")?.toIntOrNull()
                ?: (peers - seeders).coerceAtLeast(0)
            val indexer = extractXmlTag(block, "jackettindexer") ?: source.name

            out.add(
                TrackerSearchResult(
                    title = title,
                    magnetUri = magnet,
                    sizeBytes = sizeBytes,
                    sizeLabel = nyaaSizeText,
                    seeders = seeders,
                    leechers = leechers,
                    trackerName = decodeHtmlEntities(indexer),
                    sourceId = source.id
                )
            )
        }
        return out
    }

    private fun parseHtmlMagnets(html: String, source: TrackerSource): List<TrackerSearchResult> {
        val out = mutableListOf<TrackerSearchResult>()
        val rowRegex = Regex("<tr\\b[^>]*>([\\s\\S]*?)</tr>", RegexOption.IGNORE_CASE)
        val magnetRegex = Regex("magnet:\\?xt=urn:btih:[a-zA-Z0-9]{32,40}[^\"'\\s<>]*", RegexOption.IGNORE_CASE)
        val sizeRegex = Regex("(\\d+(?:[.,]\\d+)?)\\s*(GB|MB|TB|ГБ|МБ|ТБ|GiB|MiB)", RegexOption.IGNORE_CASE)

        for (rowMatch in rowRegex.findAll(html)) {
            val row = rowMatch.groupValues[1]
            val mag = magnetRegex.find(row)?.value?.let { decodeHtmlEntities(it) } ?: continue

            // Extract best anchor text inside the row as title
            val anchors = Regex("<a\\b[^>]*>([\\s\\S]*?)</a>", RegexOption.IGNORE_CASE)
                .findAll(row)
                .map { stripTags(it.groupValues[1]).trim() }
                .filter { it.length >= 4 && !it.startsWith("magnet:", true) }
                .toList()
            val title = anchors.maxByOrNull { it.length }
                ?: extractDnFromMagnet(mag)
                ?: "Торрент"

            val sizeMatch = sizeRegex.find(row)
            val sizeBytes = sizeMatch?.let { parseHumanSize(it.groupValues[1], it.groupValues[2]) } ?: 0L
            val sizeLabel = sizeMatch?.value.orEmpty()

            // Try to detect seeders/leechers in trailing cells
            val ints = Regex("<td\\b[^>]*>\\s*(?:<[^>]+>\\s*)*(\\d{1,6})\\s*(?:</[^>]+>\\s*)*</td>", RegexOption.IGNORE_CASE)
                .findAll(row)
                .mapNotNull { it.groupValues[1].toIntOrNull() }
                .toList()
            val seeders = ints.getOrNull(ints.size - 2) ?: ints.lastOrNull() ?: 0
            val leechers = if (ints.size >= 2) ints.last() else 0

            out.add(
                TrackerSearchResult(
                    title = decodeHtmlEntities(title),
                    magnetUri = mag,
                    sizeBytes = sizeBytes,
                    sizeLabel = sizeLabel,
                    seeders = seeders,
                    leechers = leechers,
                    trackerName = source.name,
                    sourceId = source.id
                )
            )
        }

        // Fallback if tracker doesn't use <tr> tables
        if (out.isEmpty()) {
            for (m in magnetRegex.findAll(html).take(40)) {
                val mag = decodeHtmlEntities(m.value)
                out.add(
                    TrackerSearchResult(
                        title = extractDnFromMagnet(mag) ?: "Раздача (${source.name})",
                        magnetUri = mag,
                        trackerName = source.name,
                        sourceId = source.id
                    )
                )
            }
        }
        return out
    }

    private fun locateArray(root: JsonElement, explicitPath: String): JsonArray? {
        if (explicitPath.isNotBlank()) {
            var cur: JsonElement? = root
            for (part in explicitPath.split('.')) {
                cur = (cur as? JsonObject)?.get(part)
            }
            if (cur is JsonArray) return cur
        }
        if (root is JsonArray) return root
        if (root is JsonObject) {
            val candidates = listOf("Results", "results", "torrents", "data", "items", "movies", "list")
            for (c in candidates) {
                val el = root[c]
                if (el is JsonArray) return el
                if (el is JsonObject) {
                    for (nested in candidates) {
                        val sub = el[nested]
                        if (sub is JsonArray) return sub
                    }
                }
            }
        }
        return null
    }

    private fun parseSizeElement(el: JsonElement?): Pair<Long, String> {
        if (el == null) return 0L to ""
        val prim = el as? JsonPrimitive ?: return 0L to ""
        prim.longOrNull?.let { return it to "" }
        prim.doubleOrNull?.let { return it.toLong() to "" }
        val text = prim.contentOrNull?.trim().orEmpty()
        if (text.isEmpty()) return 0L to ""
        val match = Regex("(\\d+(?:[.,]\\d+)?)\\s*(TB|GB|MB|KB|ТБ|ГБ|МБ|КБ|GiB|MiB)", RegexOption.IGNORE_CASE).find(text)
        if (match != null) {
            return parseHumanSize(match.groupValues[1], match.groupValues[2]) to text
        }
        return 0L to text
    }

    private fun parseHumanSize(numStr: String, unitRaw: String): Long {
        val value = numStr.replace(',', '.').toDoubleOrNull() ?: return 0L
        val mult = when (unitRaw.uppercase()) {
            "TB", "ТБ" -> 1024.0 * 1024 * 1024 * 1024
            "GB", "ГБ", "GIB" -> 1024.0 * 1024 * 1024
            "MB", "МБ", "MIB" -> 1024.0 * 1024
            "KB", "КБ", "KIB" -> 1024.0
            else -> 1.0
        }
        return (value * mult).toLong()
    }

    private fun extractVoice(obj: JsonObject): String {
        val voices = obj["voices"] as? JsonArray
        if (voices != null && voices.isNotEmpty()) {
            return voices.firstNotNullOfOrNull { it.jsonPrimitive.contentOrNull }?.trim().orEmpty()
        }
        return obj.str("voice", "translation", "audio").orEmpty()
    }

    private fun JsonObject.str(vararg keys: String): String? {
        for (k in keys) {
            if (k.isBlank()) continue
            val v = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!v.isNullOrEmpty()) return v
        }
        return null
    }

    private fun JsonObject.intVal(vararg keys: String): Int {
        for (k in keys) {
            if (k.isBlank()) continue
            val p = this[k] as? JsonPrimitive ?: continue
            p.intOrNull?.let { return it }
            p.contentOrNull?.toIntOrNull()?.let { return it }
        }
        return 0
    }

    private fun extractXmlTag(block: String, tag: String): String? {
        val regex = Regex("<$tag\\b[^>]*>([\\s\\S]*?)</$tag>", RegexOption.IGNORE_CASE)
        val raw = regex.find(block)?.groupValues?.getOrNull(1)?.trim() ?: return null
        return raw.removePrefix("<![CDATA[").removeSuffix("]]>").trim()
    }

    private fun extractTorznabAttrs(block: String): Map<String, String> {
        val regex = Regex("torznab:attr[^>]+name=[\"']([^\"']+)[\"'][^>]+value=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
        val out = mutableMapOf<String, String>()
        for (m in regex.findAll(block)) {
            out[m.groupValues[1].lowercase()] = m.groupValues[2]
        }
        return out
    }

    private fun buildMagnetFromHash(hash: String, title: String): String {
        val dn = URLEncoder.encode(title, "UTF-8")
        val trackers = listOf(
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "http://retracker.local/announce"
        ).joinToString("") { "&tr=${URLEncoder.encode(it, "UTF-8")}" }
        return "magnet:?xt=urn:btih:$hash&dn=$dn$trackers"
    }

    private fun extractDnFromMagnet(magnet: String): String? {
        val raw = Regex("[?&]dn=([^&]+)").find(magnet)?.groupValues?.getOrNull(1) ?: return null
        return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrNull()
    }

    private fun stripTags(html: String): String = html.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ")

    private fun decodeHtmlEntities(text: String): String = text
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    }
}
