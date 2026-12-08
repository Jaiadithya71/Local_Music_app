package com.contentagent.vibestream.data.local

import android.content.Context
import android.os.Environment
import android.media.MediaExtractor
import android.media.MediaFormat
import com.contentagent.vibestream.data.extractor.YouTubeExtractor
import com.contentagent.vibestream.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * On-Device Music Download Pipeline.
 * Streams and writes the raw audio file directly to Android internal/external storage.
 */
class DownloadManager(
    private val context: Context,
    private val extractor: YouTubeExtractor,
    private val offlineStorage: OfflineStorage,
    private val resolveAll: (suspend (String) -> List<String>)? = null,
    private val streamStore: StreamUrlStore? = null,
    private val resolveAudio: suspend (String) -> String? = { extractor.resolveAudioStream(it) }
) {
    private suspend fun lookup(id: String): List<String> {
        val fresh = resolveAll?.invoke(id) ?: resolveAudio(id)?.let { listOf(it) }.orEmpty()
        if (fresh.isNotEmpty()) streamStore?.put(id, fresh)
        return fresh
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .build()
    private val transfers = DownloadTransferStore()
    val downloadTransfers = transfers.transfers

    // Map of videoId -> progress float (0.0f to 1.0f)
    private val _downloadProgressMap = MutableStateFlow<Map<String, Float>>(emptyMap())
    val downloadProgressMap: StateFlow<Map<String, Float>> = _downloadProgressMap.asStateFlow()

    private val downloadingSet = ConcurrentHashMap.newKeySet<String>()

    private val _downloadErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val downloadErrors = _downloadErrors.asStateFlow()
    // Songs the user cancelled while their transfer was running, and the live network call per song.
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val activeCalls = ConcurrentHashMap<String, okhttp3.Call>()
    private fun checkCancelled(id: String) { if (cancelled.contains(id)) throw UserCancelled() }
    private class UserCancelled : Exception("Download cancelled")

    private val queue = TrackDownloadQueue(
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        isSaved = { offlineStorage.isDownloaded(it) || downloadingSet.contains(it) },
        onQueued = { song ->
            cancelled.remove(song.id)
            transfers.queued(song)
            _downloadErrors.update { it - song.id }
            updateProgress(song.id, 0f)
        },
        transfer = { song -> downloadTrack(song) }
    )

    fun enqueueTracks(songs: List<Song>) = queue.enqueue(songs)

    private fun clearTransfer(id: String) {
        transfers.finished(id)
        removeProgress(id)
        _downloadErrors.update { it - id }
    }

    /**
     * Stops one download: waiting ones are dropped, a running one is aborted, its partial file
     * deleted and its row removed, and the queue moves on. A failed or stuck row is simply removed.
     * Finished tracks are never touched.
     */
    fun cancelDownload(id: String) {
        if (queue.cancelQueued(id)) { clearTransfer(id); return }
        if (queue.isRunning(id) || downloadingSet.contains(id)) {
            cancelled.add(id)
            transfers.transfers.value[id]?.song?.let { transfers.phase(it, "Cancelling...") }
            activeCalls[id]?.cancel()
            return
        }
        clearTransfer(id)
    }

    /** Cancels everything in progress or waiting. */
    fun cancelAllDownloads() {
        queue.cancelAllQueued().forEach { clearTransfer(it) }
        transfers.transfers.value.keys.toList().forEach { cancelDownload(it) }
    }

    fun isDownloading(videoId: String): Boolean = _downloadProgressMap.value.containsKey(videoId)

    suspend fun downloadTrack(song: Song, onComplete: ((Boolean, String?) -> Unit)? = null): Unit = withContext(Dispatchers.IO) {
        if (offlineStorage.isDownloaded(song.id)) {
            removeProgress(song.id)
            transfers.finished(song.id)
            onComplete?.invoke(true, offlineStorage.getLocalSong(song.id)?.localFilePath)
            return@withContext
        }

        if (!downloadingSet.add(song.id)) return@withContext
        if (!queue.isRunning(song.id)) cancelled.remove(song.id)
        _downloadErrors.update { it - song.id }
        transfers.phase(song, "Resolving audio...")
        updateProgress(song.id, 0.05f)

        var completedFile: File? = null
        try {
            // 1. Resolve audio URLs (with retries; a saved URL may have expired, so it is only tried first).
            // Same source playback uses: the URLs already resolved (and proven) for playing this song.
            val stored = streamStore?.get(song.id)
            val saved = stored?.url ?: song.streamUrl?.takeIf { it.isNotEmpty() }
            val savedList = if (stored != null) listOf(stored.url) + stored.alternates else listOfNotNull(saved)
            var urls: List<String> = if (savedList.isNotEmpty()) savedList else resolveWithRetry(song.id)
            checkCancelled(song.id)
            if (urls.isEmpty()) {
                downloadingSet.remove(song.id)
                removeProgress(song.id)
                _downloadErrors.update { it + (song.id to "Could not resolve audio. Tap to retry.") }
                transfers.phase(song, "Could not resolve audio. Tap to retry.")
                onComplete?.invoke(false, "Could not resolve audio stream URL")
                return@withContext
            }

            transfers.phase(song, "Connecting...")
            updateProgress(song.id, 0.15f)

            // 2. Download to a temporary file. The MIME type, not an assumed codec,
            // chooses the final extension. An interrupted transfer never enters the library.
            val musicDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
            if (!musicDir.exists()) musicDir.mkdirs()
            val safeId = song.id.replace("[^a-zA-Z0-9_-]".toRegex(), "")
            val safeTitle = song.title.replace("[^a-zA-Z0-9.-]".toRegex(), "_").take(40)
            val tempFile = File.createTempFile("${safeId}_", ".part", musicDir)
            var targetFile: File? = null
            var streamUrl = urls.first()
            try {
                // Try each URL; if all fail, resolve fresh URLs once and try those too.
                var extension: String? = null
                var lastError: Exception? = null
                var reresolved = saved == null
                val todo = ArrayDeque(urls.take(3))
                while (extension == null) {
                    if (todo.isEmpty()) {
                        if (reresolved) break
                        reresolved = true
                        transfers.phase(song, "Resolving audio...")
                        todo.addAll(resolveWithRetry(song.id).take(3))
                        checkCancelled(song.id)
                        if (todo.isEmpty()) break
                    }
                    val url = todo.removeFirst()
                    try {
                        extension = fetchAudio(song, url, tempFile)
                        streamUrl = url
                    } catch (e: UserCancelled) {
                        throw e
                    } catch (e: Exception) {
                        checkCancelled(song.id)
                        if (e is CancellationException) throw e
                        lastError = e
                    }
                }
                if (extension == null) throw (lastError ?: IllegalStateException("No usable audio stream"))

                // A nonempty HTTP body can still be an error page or corrupt container.
                // Let Android parse the saved bytes and require an audio track.
                transfers.phase(song, "Verifying")
                val inspector = MediaExtractor()
                try {
                    inspector.setDataSource(tempFile.absolutePath)
                    val hasAudio = (0 until inspector.trackCount).any { index ->
                        inspector.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                    }
                    if (!hasAudio) throw IllegalStateException("Downloaded file has no playable audio track")
                } finally {
                    inspector.release()
                }
                checkCancelled(song.id)
                val finalFile = File(musicDir, "${safeId}_$safeTitle.$extension")
                if (!tempFile.renameTo(finalFile)) throw IllegalStateException("Could not save finished audio")
                targetFile = finalFile
                completedFile = finalFile
            } finally {
                activeCalls.remove(song.id)
                tempFile.delete()
            }

            // 4. Save metadata only after the verified file has been renamed.
            val downloadedSong = song.copy(
                streamUrl = streamUrl,
                localFilePath = targetFile!!.absolutePath,
                isDownloaded = true,
                isDownloading = false,
                downloadProgress = 1f
            )
            offlineStorage.saveSong(downloadedSong)
            cancelled.remove(song.id)

            downloadingSet.remove(song.id)
            removeProgress(song.id)
            transfers.finished(song.id)
            onComplete?.invoke(true, targetFile!!.absolutePath)

        } catch (e: Exception) {
            completedFile?.delete()
            // The user cancelled: an aborted call surfaces as an IOException, so the flag decides.
            if (e is UserCancelled || cancelled.contains(song.id)) {
                cancelled.remove(song.id)
                downloadingSet.remove(song.id)
                clearTransfer(song.id)
                return@withContext
            }
            if (e is CancellationException) {
                downloadingSet.remove(song.id)
                removeProgress(song.id)
                transfers.finished(song.id)
                throw e
            }
            _downloadErrors.update { it + (song.id to "Download failed. Tap to retry.") }
            transfers.phase(song, "Download failed. Tap to retry.")
            e.printStackTrace()
            downloadingSet.remove(song.id)
            removeProgress(song.id)
            onComplete?.invoke(false, e.localizedMessage)
        }
    }

    /** Resolves audio URLs up to 3 times with a short pause; YouTube lookups fail transiently. */
    private suspend fun resolveWithRetry(id: String): List<String> {
        repeat(3) { attempt ->
            val urls = try { lookup(id).filter { it.isNotEmpty() } } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
            if (urls.isNotEmpty()) return urls
            checkCancelled(id)
            if (attempt < 2) kotlinx.coroutines.delay(1200L * (attempt + 1))
        }
        return emptyList()
    }

    /**
     * Downloads one URL into [tempFile] in 4 MB ranges (long single requests are throttled and
     * stall). A failed range is retried in place, resuming at the same byte. Returns the file extension.
     */
    private fun fetchAudio(song: Song, url: String, tempFile: File): String {
        var total = -1L
        var downloaded = 0L
        var extension: String? = null
        val startedAt = android.os.SystemClock.elapsedRealtime()
        var lastUpdate = startedAt
        transfers.progress(song, 0, -1, 0)
        FileOutputStream(tempFile).use { output ->
            var failures = 0
            while (total < 0 || downloaded < total) {
                checkCancelled(song.id)
                val request = Request.Builder().url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .header("Range", "bytes=$downloaded-${downloaded + CHUNK_BYTES - 1}")
                    .build()
                val call = client.newCall(request)
                activeCalls[song.id] = call
                try {
                    call.execute().use { response ->
                        if (!response.isSuccessful) throw IllegalStateException("Download failed with HTTP ${response.code}")
                        val partial = response.code == 206
                        if (!partial && downloaded > 0) throw IllegalStateException("Server ignored range request")
                        val body = response.body ?: throw IllegalStateException("Empty response body")
                        if (extension == null) {
                            val mediaType = body.contentType()?.toString()?.lowercase() ?: ""
                            extension = when {
                                "audio/mp4" in mediaType || "audio/x-m4a" in mediaType -> "m4a"
                                "audio/webm" in mediaType || "video/webm" in mediaType -> "webm"
                                "audio/ogg" in mediaType -> "ogg"
                                "audio/mpeg" in mediaType -> "mp3"
                                else -> throw IllegalStateException("Unknown audio format: $mediaType")
                            }
                        }
                        if (total < 0) {
                            total = if (partial) response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                                    else body.contentLength()
                        }
                        val buffer = ByteArray(8192)
                        body.byteStream().use { input ->
                            while (true) {
                                checkCancelled(song.id)
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                downloaded += count
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now - lastUpdate >= 250 || downloaded == total) {
                                    transfers.progress(song, downloaded, total, now - startedAt)
                                    if (total > 0) updateProgress(song.id,
                                        (0.15f + downloaded.toFloat() / total * 0.85f).coerceIn(0.15f, 1f))
                                    lastUpdate = now
                                }
                            }
                        }
                        if (!partial && total < 0) total = downloaded
                        Unit
                    }
                    failures = 0
                } catch (e: java.io.IOException) {
                    checkCancelled(song.id)
                    // Trim any half-written bytes is unnecessary: downloaded counts only what was written.
                    if (++failures > 3) throw e
                    Thread.sleep(800L * failures)
                }
            }
            output.fd.sync()
        }
        if (downloaded == 0L || (total >= 0 && downloaded != total))
            throw IllegalStateException("Incomplete download: $downloaded of $total bytes")
        return extension ?: throw IllegalStateException("Unknown audio format")
    }

    private companion object { const val CHUNK_BYTES = 4L * 1024 * 1024 }

    private fun updateProgress(videoId: String, progress: Float) {
        _downloadProgressMap.update { it + (videoId to progress) }
    }

    private fun removeProgress(videoId: String) {
        _downloadProgressMap.update { it - videoId }
    }
}
