package com.magflow.android.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.magflow.android.model.LocalTransfer
import com.magflow.android.model.SharedFileItem
import com.magflow.android.model.TransferState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * High-speed direct downloader from the Rust server into Android's shared Downloads/MagFlow folder.
 * Supports:
 * 1. Turbo 4-Stream Parallel HTTP Range (206 Partial Content) transfer for files >= 8 MB
 * 2. Single-stream fast transfer for small files and streaming ZIP archives
 * 3. Direct MediaStore.Downloads saving (Android 10+) so files appear immediately in system Files/Downloads.
 */
class DirectDownloadManager(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun startDownload(
        transferId: String,
        torrentId: String,
        fileIndex: Int?,
        fileName: String,
        expectedSize: Long,
        url: String,
        turboParallel: Boolean,
        onUpdate: (LocalTransfer) -> Unit,
        onCompleted: (Uri) -> Unit
    ) {
        activeJobs[transferId]?.cancel()

        val initial = LocalTransfer(
            id = transferId,
            torrentId = torrentId,
            fileIndex = fileIndex,
            fileName = sanitizeFileName(fileName),
            totalBytes = expectedSize,
            receivedBytes = 0L,
            speedBps = 0.0,
            state = TransferState.DOWNLOADING
        )
        onUpdate(initial)

        val job = scope.launch {
            val tempFile = File(context.cacheDir, "magflow_dl_${System.currentTimeMillis()}_${initial.fileName}")
            try {
                if (turboParallel && fileIndex != null && expectedSize >= 8L * 1024L * 1024L) {
                    downloadTurboParallel(url, expectedSize, tempFile) { received, speed ->
                        onUpdate(initial.copy(receivedBytes = received, speedBps = speed))
                    }
                } else {
                    downloadSingleStream(url, expectedSize, tempFile) { received, total, speed ->
                        onUpdate(
                            initial.copy(
                                totalBytes = if (total > 0) total else expectedSize,
                                receivedBytes = received,
                                speedBps = speed
                            )
                        )
                    }
                }

                val actualSize = tempFile.length()
                val savedUri = commitToSharedDownloads(tempFile, initial.fileName)
                tempFile.delete()

                val finalSize = if (expectedSize > 0) expectedSize else actualSize
                onUpdate(
                    initial.copy(
                        totalBytes = finalSize,
                        receivedBytes = finalSize,
                        speedBps = 0.0,
                        state = TransferState.COMPLETED,
                        savedUri = savedUri
                    )
                )
                onCompleted(savedUri)
            } catch (_: CancellationException) {
                tempFile.delete()
                onUpdate(initial.copy(state = TransferState.CANCELLED, speedBps = 0.0))
            } catch (e: Exception) {
                tempFile.delete()
                onUpdate(
                    initial.copy(
                        state = TransferState.FAILED,
                        speedBps = 0.0,
                        errorMessage = e.localizedMessage ?: "Ошибка загрузки"
                    )
                )
            } finally {
                activeJobs.remove(transferId)
            }
        }
        activeJobs[transferId] = job
    }

    fun cancel(transferId: String) {
        activeJobs.remove(transferId)?.cancel()
    }

    private suspend fun downloadTurboParallel(
        url: String,
        totalBytes: Long,
        target: File,
        onProgress: (Long, Double) -> Unit
    ) = coroutineScope {
        RandomAccessFile(target, "rw").use { raf ->
            raf.setLength(totalBytes)
        }

        val streams = 4
        val chunkSize = totalBytes / streams
        val totalReceived = AtomicLong(0L)
        val lastBytes = AtomicLong(0L)
        val lastTime = AtomicLong(System.currentTimeMillis())

        val tasks = (0 until streams).map { idx ->
            val start = idx * chunkSize
            val end = if (idx == streams - 1) totalBytes - 1 else ((idx + 1) * chunkSize) - 1
            async(Dispatchers.IO) {
                val req = Request.Builder()
                    .url(url)
                    .header("Range", "bytes=$start-$end")
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (resp.code != 206 && resp.code != 200) {
                        throw IOException("HTTP ${resp.code} при Range-загрузке")
                    }
                    val input = resp.body?.byteStream() ?: throw IOException("Пустой ответ сервера")
                    RandomAccessFile(target, "rw").use { raf ->
                        raf.seek(start)
                        val buf = ByteArray(256 * 1024)
                        while (isActive) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            raf.write(buf, 0, n)
                            val nowReceived = totalReceived.addAndGet(n.toLong())
                            val now = System.currentTimeMillis()
                            val prevT = lastTime.get()
                            if (now - prevT >= 350 && lastTime.compareAndSet(prevT, now)) {
                                val delta = nowReceived - lastBytes.getAndSet(nowReceived)
                                val speed = (delta * 1000.0) / (now - prevT).coerceAtLeast(1)
                                onProgress(nowReceived, speed)
                            }
                        }
                    }
                }
            }
        }
        tasks.awaitAll()
        onProgress(totalBytes, 0.0)
    }

    private suspend fun downloadSingleStream(
        url: String,
        expectedSize: Long,
        target: File,
        onProgress: (Long, Long, Double) -> Unit
    ) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Пустой ответ")
            val total = body.contentLength().takeIf { it > 0 } ?: expectedSize
            var received = 0L
            var lastBytes = 0L
            var lastTime = System.currentTimeMillis()

            body.byteStream().use { input ->
                FileOutputStream(target).use { output ->
                    val buf = ByteArray(256 * 1024)
                    while (isActive) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        received += n
                        val now = System.currentTimeMillis()
                        if (now - lastTime >= 350) {
                            val speed = ((received - lastBytes) * 1000.0) / (now - lastTime).coerceAtLeast(1)
                            lastBytes = received
                            lastTime = now
                            onProgress(received, total, speed)
                        }
                    }
                }
            }
            onProgress(received, total, 0.0)
        }
    }

    /**
     * Copies completed file into Android's shared Downloads/MagFlow directory.
     */
    private fun commitToSharedDownloads(source: File, fileName: String): Uri {
        val mime = guessMimeType(fileName)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/MagFlow")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Не удалось создать файл в Downloads/MagFlow")

            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(source).use { inp ->
                    inp.copyTo(out, bufferSize = 256 * 1024)
                }
            } ?: throw IOException("Не удалось записать файл в MediaStore")

            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            uri
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "MagFlow"
            )
            dir.mkdirs()
            val dest = uniqueFile(dir, fileName)
            source.copyTo(dest, overwrite = true)
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
        }
    }

    fun listSharedFiles(): List<SharedFileItem> {
        val items = mutableListOf<SharedFileItem>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val projection = arrayOf(
                MediaStore.Downloads._ID,
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE,
                MediaStore.Downloads.DATE_MODIFIED,
                MediaStore.Downloads.MIME_TYPE,
                MediaStore.Downloads.RELATIVE_PATH
            )
            val selection = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
            val args = arrayOf("%Download/MagFlow%")
            val sortOrder = "${MediaStore.Downloads.DATE_MODIFIED} DESC"

            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: "file"
                    val size = cursor.getLong(sizeCol)
                    val mod = cursor.getLong(dateCol) * 1000L
                    val mime = cursor.getString(mimeCol) ?: guessMimeType(name)
                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                    items.add(SharedFileItem(id.toString(), name, size, mod, uri, mime))
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "MagFlow"
            )
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.forEach { file ->
                if (file.isFile) {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    items.add(
                        SharedFileItem(
                            id = file.absolutePath,
                            name = file.name,
                            sizeBytes = file.length(),
                            modifiedMillis = file.lastModified(),
                            uri = uri,
                            mimeType = guessMimeType(file.name)
                        )
                    )
                }
            }
        }
        return items
    }

    fun deleteSharedFile(item: SharedFileItem) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.delete(item.uri, null, null)
        } else {
            File(item.id).delete()
        }
    }

    fun openFileIntent(item: SharedFileItem): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(item.uri, item.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun shareFileIntent(item: SharedFileItem): Intent =
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = item.mimeType
                putExtra(Intent.EXTRA_STREAM, item.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            "Поделиться файлом"
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists()) {
            val next = if (ext.isEmpty()) "$base ($i)" else "$base ($i).$ext"
            f = File(dir, next)
            i++
        }
        return f
    }

    private fun sanitizeFileName(raw: String): String {
        val clean = raw.replace(Regex("[/\\\\:?%*|\"<>]"), "_").trim()
        return clean.ifEmpty { "download.bin" }
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
