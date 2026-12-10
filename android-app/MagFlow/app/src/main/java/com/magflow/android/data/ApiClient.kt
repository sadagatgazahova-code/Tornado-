package com.magflow.android.data

import com.magflow.android.model.AddMagnetRequest
import com.magflow.android.model.AddTrackersRequest
import com.magflow.android.model.AddTrackersResponse
import com.magflow.android.model.PurgeCacheResponse
import com.magflow.android.model.ServerHealth
import com.magflow.android.model.ServerSettings
import com.magflow.android.model.TorrentCreatedResponse
import com.magflow.android.model.TorrentDetail
import com.magflow.android.model.TorrentSummary
import com.magflow.android.model.UpdateTorrentRequest
import com.magflow.android.model.UpdateTorrentResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class ApiClient(
    rawBaseUrl: String,
    private val token: String
) {
    val baseUrl: String = rawBaseUrl.trim().trimEnd('/')

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun Request.Builder.withAuth(): Request.Builder {
        if (token.isNotBlank()) {
            header("Authorization", "Bearer $token")
        }
        return this
    }

    private suspend inline fun <reified T> executeJson(request: Request): T = withContext(Dispatchers.IO) {
        httpClient.newCall(request).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (resp.code == 401) throw IOException("Неверный API-токен (401)")
            if (!resp.isSuccessful) {
                throw IOException("Ошибка сервера (${resp.code}): ${bodyStr.take(180)}")
            }
            json.decodeFromString<T>(bodyStr)
        }
    }

    private suspend fun executeVoid(request: Request) = withContext(Dispatchers.IO) {
        httpClient.newCall(request).execute().use { resp ->
            if (resp.code == 401) throw IOException("Неверный API-токен (401)")
            if (!resp.isSuccessful) {
                val msg = resp.body?.string().orEmpty().take(180)
                throw IOException("Ошибка сервера (${resp.code}): $msg")
            }
        }
    }

    suspend fun health(): ServerHealth =
        executeJson(Request.Builder().url("$baseUrl/api/health").withAuth().get().build())

    suspend fun listTorrents(): List<TorrentSummary> =
        executeJson(Request.Builder().url("$baseUrl/api/torrents").withAuth().get().build())

    suspend fun addMagnet(uri: String, sequential: Boolean): TorrentSummary {
        val payload = json.encodeToString(AddMagnetRequest(magnetUri = uri, sequential = sequential))
        val req = Request.Builder()
            .url("$baseUrl/api/torrents/magnet")
            .withAuth()
            .post(payload.toRequestBody(jsonMedia))
            .build()
        return executeJson<TorrentCreatedResponse>(req).torrent
    }

    suspend fun uploadTorrentFile(bytes: ByteArray, fileName: String, sequential: Boolean): TorrentSummary {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("sequential", if (sequential) "true" else "false")
            .addFormDataPart(
                "file",
                fileName,
                bytes.toRequestBody("application/x-bittorrent".toMediaType())
            )
            .build()
        val req = Request.Builder()
            .url("$baseUrl/api/torrents/file")
            .withAuth()
            .post(multipart)
            .build()
        return executeJson<TorrentCreatedResponse>(req).torrent
    }

    suspend fun getDetail(id: String): TorrentDetail =
        executeJson(Request.Builder().url("$baseUrl/api/torrents/$id").withAuth().get().build())

    suspend fun pause(id: String) =
        executeVoid(
            Request.Builder()
                .url("$baseUrl/api/torrents/$id/pause")
                .withAuth()
                .post("".toRequestBody(null))
                .build()
        )

    suspend fun resume(id: String) =
        executeVoid(
            Request.Builder()
                .url("$baseUrl/api/torrents/$id/resume")
                .withAuth()
                .post("".toRequestBody(null))
                .build()
        )

    suspend fun recheck(id: String) =
        executeVoid(
            Request.Builder()
                .url("$baseUrl/api/torrents/$id/recheck")
                .withAuth()
                .post("".toRequestBody(null))
                .build()
        )

    suspend fun reannounce(id: String) =
        executeVoid(
            Request.Builder()
                .url("$baseUrl/api/torrents/$id/reannounce")
                .withAuth()
                .post("".toRequestBody(null))
                .build()
        )

    suspend fun prewarm(id: String, fileIndex: Int? = null) {
        val body = if (fileIndex != null) {
            """{"file_index":$fileIndex}""".toRequestBody(jsonMedia)
        } else {
            "{}".toRequestBody(jsonMedia)
        }
        executeVoid(
            Request.Builder()
                .url("$baseUrl/api/torrents/$id/prewarm")
                .withAuth()
                .post(body)
                .build()
        )
    }

    suspend fun purgeCache(id: String): PurgeCacheResponse =
        executeJson(
            Request.Builder()
                .url("$baseUrl/api/torrents/$id/purge-cache")
                .withAuth()
                .post("".toRequestBody(null))
                .build()
        )

    suspend fun addTrackersOrPeers(
        id: String,
        trackers: List<String>,
        peers: List<String>
    ): AddTrackersResponse {
        val payload = json.encodeToString(AddTrackersRequest(trackers, peers))
        val req = Request.Builder()
            .url("$baseUrl/api/torrents/$id/trackers")
            .withAuth()
            .post(payload.toRequestBody(jsonMedia))
            .build()
        return executeJson(req)
    }

    suspend fun updateTorrentSettings(
        id: String,
        sequential: Boolean? = null,
        selectedFiles: List<Int>? = null
    ): TorrentDetail {
        val payload = json.encodeToString(UpdateTorrentRequest(sequential, selectedFiles))
        val req = Request.Builder()
            .url("$baseUrl/api/torrents/$id/settings")
            .withAuth()
            .patch(payload.toRequestBody(jsonMedia))
            .build()
        return executeJson<UpdateTorrentResponse>(req).torrent
    }

    suspend fun deleteTorrent(id: String, deleteFiles: Boolean) =
        executeVoid(
            Request.Builder()
                .url("$baseUrl/api/torrents/$id?delete_files=$deleteFiles")
                .withAuth()
                .delete()
                .build()
        )

    suspend fun getSettings(): ServerSettings =
        executeJson(Request.Builder().url("$baseUrl/api/settings").withAuth().get().build())

    suspend fun updateSettings(settings: ServerSettings): ServerSettings {
        val payload = json.encodeToString(settings)
        val req = Request.Builder()
            .url("$baseUrl/api/settings")
            .withAuth()
            .patch(payload.toRequestBody(jsonMedia))
            .build()
        return executeJson(req)
    }

    fun fileDownloadUrl(torrentId: String, fileIndex: Int): String =
        appendToken("$baseUrl/api/torrents/$torrentId/files/$fileIndex/download")

    fun streamFileUrl(torrentId: String, fileIndex: Int): String {
        val base = "$baseUrl/api/torrents/$torrentId/files/$fileIndex/download?inline=1"
        if (token.isBlank()) return base
        val encoded = URLEncoder.encode(token, "UTF-8")
        return "$base&token=$encoded"
    }

    fun playlistM3uUrl(torrentId: String): String =
        appendToken("$baseUrl/api/torrents/$torrentId/playlist.m3u")

    fun archiveDownloadUrl(torrentId: String): String =
        appendToken("$baseUrl/api/torrents/$torrentId/archive")

    fun openWebSocket(listener: WebSocketListener): WebSocket {
        val wsBase = when {
            baseUrl.startsWith("https://") -> "wss://" + baseUrl.removePrefix("https://")
            baseUrl.startsWith("http://") -> "ws://" + baseUrl.removePrefix("http://")
            else -> "ws://$baseUrl"
        }
        val wsUrl = appendToken("$wsBase/ws/events")
        val req = Request.Builder().url(wsUrl).withAuth().build()
        return httpClient.newWebSocket(req, listener)
    }

    private fun appendToken(url: String): String {
        if (token.isBlank()) return url
        val encoded = URLEncoder.encode(token, "UTF-8")
        return "$url?token=$encoded"
    }
}
