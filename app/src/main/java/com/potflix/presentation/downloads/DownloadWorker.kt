package com.potflix.presentation.downloads

import android.content.Context
import android.os.Environment
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

class DownloadWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val url = inputData.getString("url") ?: return Result.failure()
        val title = inputData.getString("title") ?: return Result.failure()

        return withContext(Dispatchers.IO) {
            try {
                val dir = applicationContext.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                    ?: return@withContext Result.failure("No storage directory available")
                val file = File(dir, "${sanitize(title)}$extensionFromUrl(url)")

                val client = OkHttpClient.Builder()
                    .followRedirects(true)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .build()

                // Resume from an existing partial file if the server supports Range.
                val existingBytes = file.length()
                val requestBuilder = Request.Builder().url(url)
                if (existingBytes > 0) {
                    requestBuilder.header("Range", "bytes=$existingBytes-")
                }

                val response = client.newCall(requestBuilder.build()).execute()

                val appendMode = response.code == 206
                if (!appendMode && !response.isSuccessful) {
                    response.close()
                    return@withContext Result.retry()
                }

                val totalBytes: Long = if (appendMode) {
                    response.header("Content-Range")
                        ?.substringAfterLast('/', "")
                        ?.toLongOrNull()
                        ?.takeIf { it > existingBytes }
                        ?: -1L
                } else {
                    response.body?.contentLength()?.let { it + existingBytes } ?: -1L
                }

                // Server ignored the Range header: restart the download from zero.
                if (!appendMode && existingBytes > 0) {
                    file.delete()
                }

                if (totalBytes > existingBytes) {
                    val required = totalBytes - existingBytes
                    val freeSpace = dir.freeSpace
                    if (freeSpace < required) {
                        android.util.Log.w(
                            "DownloadWorker",
                            "Insufficient disk space for $url: need $required, have $freeSpace"
                        )
                        response.close()
                        return@withContext Result.retry()
                    }
                }

                var downloadedBytes = if (appendMode) existingBytes else 0L
                var lastProgressAt = 0L

                response.body?.byteStream()?.use { input ->
                    FileOutputStream(file, appendMode).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            downloadedBytes += read

                            val now = System.currentTimeMillis()
                            if (totalBytes > 0 && now - lastProgressAt >= 1000L) {
                                lastProgressAt = now
                                setProgress(
                                    workDataOf(
                                        "progress" to ((downloadedBytes * 100) / totalBytes).toInt()
                                    )
                                )
                            }
                        }
                    }
                }
                response.close()

                if (totalBytes > 0) {
                    setProgress(workDataOf("progress" to 100))
                }
                Result.success()
            } catch (e: Exception) {
                android.util.Log.w("DownloadWorker", "Download failed for $url", e)
                Result.retry()
            }
        }
    }

    private fun extensionFromUrl(url: String): String {
        val path = url.substringBefore('#').substringBefore('?')
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val known = listOf("mp4", "mkv", "avi", "wmv", "mov", "flv", "webm", "ts", "m2ts", "vob", "m4v", "mp3", "m4a")
        return if (ext in known) ".$ext" else ".mp4"
    }

    private fun sanitize(title: String): String =
        title.replace(Regex("[^a-zA-Z0-9]"), "_").ifEmpty { "video" }
}
