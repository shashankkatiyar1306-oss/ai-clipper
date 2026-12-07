package com.shashankapps.aiclipper

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Downloader {
    fun modelDir(context: Context): File = File(context.filesDir, "models").apply { mkdirs() }

    fun fileFor(context: Context, spec: ModelSpec): File = File(modelDir(context), spec.fileName)

    fun isReady(context: Context, spec: ModelSpec): Boolean = fileFor(context, spec).let { it.exists() && it.length() > 1_000_000 }

    fun delete(context: Context, spec: ModelSpec) {
        fileFor(context, spec).delete()
        File(fileFor(context, spec).path + ".part").delete()
    }

    /** Downloads with resume support. Progress is 0..1. */
    suspend fun download(context: Context, spec: ModelSpec, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val dest = fileFor(context, spec)
        val part = File(dest.path + ".part")
        var existing = if (part.exists()) part.length() else 0L

        val conn = (URL(spec.url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 30_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "AIClipper/1.0")
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }
        try {
            val code = conn.responseCode
            if (code == 200) existing = 0L
            else if (code != 206) throw IOException("Download failed (HTTP $code)")
            val remaining = conn.contentLengthLong
            val total = if (remaining > 0) existing + remaining else spec.approxMb * 1_000_000L

            FileOutputStream(part, existing > 0).use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(256 * 1024)
                    var done = existing
                    var lastReport = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done - lastReport > 2_000_000) {
                            lastReport = done
                            onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            if (!part.renameTo(dest)) throw IOException("Could not save the model file")
            onProgress(1f)
        } finally {
            conn.disconnect()
        }
    }
}
