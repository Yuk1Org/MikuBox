package com.miku.ray.util

import android.content.Context
import android.net.Uri
import java.io.File

object ManagedAssetFiles {
    const val BANNERS = "banners"
    const val SOUNDS = "sounds"
    const val CUSTOM_FONT = "custom_font"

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
}
