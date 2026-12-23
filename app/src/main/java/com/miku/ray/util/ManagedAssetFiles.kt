package com.miku.ray.util

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

object ManagedAssetFiles {
    const val BANNERS = "banners"
    const val SOUNDS = "sounds"
    const val CUSTOM_FONT = "custom_font"

    const val MAX_IMAGE_BYTES = 12L * 1024L * 1024L
    const val MAX_SOUND_BYTES = 12L * 1024L * 1024L
    const val MAX_FONT_BYTES = 16L * 1024L * 1024L

    fun managedFile(context: Context, uriString: String?, directoryName: String): File? {
        if (uriString.isNullOrBlank()) return null
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        if (uri.scheme != "file") return null
        val path = uri.path.orEmpty()
        if (path.isBlank()) return null
        return runCatching {
            val root = File(context.applicationContext.filesDir, directoryName).canonicalFile
            val target = File(path).canonicalFile
            if (target.parentFile == root && target.isFile) target else null
        }.getOrNull()
    }

    fun deleteManagedFile(context: Context, uriString: String?, directoryName: String): Boolean {
        val file = managedFile(context, uriString, directoryName) ?: return false
        return runCatching { file.delete() }.getOrDefault(false)
    }

    @Throws(IOException::class)
    fun copyBounded(input: InputStream, output: OutputStream, maxBytes: Long, label: String) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val toRead = minOf(buffer.size.toLong(), (maxBytes - total) + 1L).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read == -1) return
            total += read
            if (total > maxBytes) {
                throw IOException("$label exceeds size limit (${maxBytes / (1024 * 1024)} MiB)")
            }
            output.write(buffer, 0, read)
        }
    }
}
