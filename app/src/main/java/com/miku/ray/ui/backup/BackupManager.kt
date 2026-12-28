package com.miku.ray.ui.backup

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.util.Base64
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsChangeManager
import com.miku.ray.handler.SettingsManager
import com.miku.ray.util.AppNameHelper
import com.miku.ray.util.CustomFontManager
import com.miku.ray.util.LauncherAliasSwitcher
import com.miku.ray.util.LogUtil
import com.miku.ray.util.ManagedAssetFiles
import com.miku.ray.util.SelectedProfileBannerController
import com.tencent.mmkv.MMKV
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream

object BackupManager {
    const val MIME_TYPE = "application/vnd.mikuray.backup+json"
    const val FILE_EXTENSION = ".mikubackup"
    private const val FORMAT = "mikuray-backup"
    private const val FORMAT_VERSION = 1
    internal const val MAX_BACKUP_FILE_BYTES = 256L * 1024L * 1024L
    private const val MAX_ENTRY_BYTES = 128L * 1024L * 1024L

    sealed class ImportResult {
        data class Success(val restoredCount: Int) : ImportResult()
        data class Error(val message: String) : ImportResult()
    }

    @Throws(IOException::class)
    fun exportTo(context: Context, destination: Uri) {
        val tempRoot = File(context.cacheDir, "mikubackup_export_${System.nanoTime()}").also { it.mkdirs() }
        try {
            val backupDir = File(tempRoot, "data").also { it.mkdirs() }
            val count = MMKV.backupAllToDirectory(backupDir.absolutePath)
            if (count <= 0) {
                throw IOException("MMKV backup produced no data.")
            }

            backupBannerImages(context, backupDir)
            backupCustomFont(context, backupDir)
            backupCustomSounds(context, backupDir)

            val filesArray = JSONArray()
            collectFilesAsBase64(backupDir, "", filesArray)

            val document = JSONObject().apply {
                put("format", FORMAT)
                put("version", FORMAT_VERSION)
                put("exportedAt", System.currentTimeMillis())
                put("mmkvCount", count)
                put("files", filesArray)
                com.miku.ray.MikuProfiles.impl?.let { put("mihomo", it.exportBackup()) }
            }

            context.contentResolver.openOutputStream(destination)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(document.toString())
            } ?: throw IOException("Unable to open the destination file.")
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    fun exportToCacheFile(context: Context): Pair<Boolean, File?> {
        return try {
            val dateFormatted = java.text.SimpleDateFormat(
                "yyyy-MM-dd-HH-mm-ss",
                java.util.Locale.getDefault()
            ).format(System.currentTimeMillis())
            val outFile = File(
                context.cacheDir,
                "${AppNameHelper.getDisplayName(context)}_$dateFormatted$FILE_EXTENSION"
            )
            val tempRoot = File(context.cacheDir, "mikubackup_export_${System.nanoTime()}").also { it.mkdirs() }
            try {
                val backupDir = File(tempRoot, "data").also { it.mkdirs() }
                val count = MMKV.backupAllToDirectory(backupDir.absolutePath)
                if (count <= 0) {
                    return Pair(false, null)
                }

                backupBannerImages(context, backupDir)
                backupCustomFont(context, backupDir)
                backupCustomSounds(context, backupDir)

                val filesArray = JSONArray()
                collectFilesAsBase64(backupDir, "", filesArray)

                val document = JSONObject().apply {
                    put("format", FORMAT)
                    put("version", FORMAT_VERSION)
                    put("exportedAt", System.currentTimeMillis())
                    put("mmkvCount", count)
                    put("files", filesArray)
                com.miku.ray.MikuProfiles.impl?.let { put("mihomo", it.exportBackup()) }
                }

                outFile.writeText(document.toString(), Charsets.UTF_8)
                Pair(true, outFile)
            } finally {
                tempRoot.deleteRecursively()
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "BackupManager.exportToCacheFile failed", e)
            Pair(false, null)
        }
    }

    fun importFrom(context: Context, source: Uri): ImportResult {
        return try {
            val rawJson = context.contentResolver.openInputStream(source)?.use { input ->
                val bytes = readBytesWithLimit(input, MAX_BACKUP_FILE_BYTES, "The backup file exceeds the size limit.")
                String(bytes, Charsets.UTF_8)
            } ?: return ImportResult.Error("Unable to read the backup file.")

            importFromJson(context, rawJson)
        } catch (e: Exception) {
            ImportResult.Error(e.message ?: "The backup file is invalid or could not be imported.")
        }
    }

    fun importFromFile(context: Context, file: File): ImportResult {
        return try {
            if (file.length() > MAX_BACKUP_FILE_BYTES) {
                return ImportResult.Error("The backup file exceeds the size limit.")
            }
            val rawJson = file.inputStream().use { input ->
                val bytes = readBytesWithLimit(input, MAX_BACKUP_FILE_BYTES, "The backup file exceeds the size limit.")
                String(bytes, Charsets.UTF_8)
            }
            importFromJson(context, rawJson)
        } catch (e: Exception) {
            ImportResult.Error(e.message ?: "The backup file is invalid or could not be imported.")
        }
    }

    private fun readBytesWithLimit(input: InputStream, maxBytes: Long, errorMessage: String): ByteArray {
        val chunks = ArrayList<ByteArray>()
        val chunkSize = 64 * 1024
        var total = 0L
        while (true) {
            val buffer = ByteArray(minOf(chunkSize.toLong(), (maxBytes - total) + 1L).toInt())
            var filled = 0
            while (filled < buffer.size) {
                val read = input.read(buffer, filled, buffer.size - filled)
                if (read == -1) {
                    if (filled > 0) {
                        chunks.add(buffer.copyOf(filled))
                        total += filled
                    }
                    return joinChunks(chunks, total.toInt())
                }
                filled += read
            }
            total += filled
            if (total > maxBytes) {
                throw IOException(errorMessage)
            }
            chunks.add(buffer)
        }
    }

    private fun joinChunks(chunks: List<ByteArray>, totalBytes: Int): ByteArray {
        if (chunks.isEmpty()) return ByteArray(0)
        if (chunks.size == 1 && chunks[0].size == totalBytes) return chunks[0]
        val result = ByteArray(totalBytes)
        var offset = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, result, offset, chunk.size)
            offset += chunk.size
        }
        return result
    }

    private fun resolveSafeRestoreDestination(restoreDir: File, rawPath: String): File? {
        val path = rawPath.trim()
        if (path.isEmpty() ||
            path.indexOf('\u0000') >= 0 ||
            path.startsWith("/") ||
            path.startsWith("\\") ||
            path.contains("..") ||
            File(path).isAbsolute
        ) {
            return null
        }
        return try {
            val canonicalRoot = restoreDir.canonicalFile.path
            val rootPrefix = if (canonicalRoot.endsWith(File.separator)) canonicalRoot else canonicalRoot + File.separator
            val dest = File(restoreDir, path)
            val canonicalDest = dest.canonicalFile.path
            if (!canonicalDest.startsWith(rootPrefix)) null else dest
        } catch (_: IOException) {
            null
        }
    }

    private fun importFromJson(context: Context, rawJson: String): ImportResult {
        val document = JSONObject(rawJson)
        if (document.optString("format") != FORMAT || document.optInt("version") != FORMAT_VERSION) {
            return ImportResult.Error("This file is not a supported MikuBox backup.")
        }

        val nativeBackup = document.optString("mihomo").takeIf { it.isNotBlank() }
        if (com.miku.ray.MikuProfiles.impl != null && nativeBackup == null) {
            return ImportResult.Error("This backup does not contain mihomo profiles.")
        }
        nativeBackup?.let { com.miku.ray.MikuProfiles.impl?.validateBackup(it) }
        val files = document.optJSONArray("files") ?: JSONArray()
        if (files.length() == 0) {
            return ImportResult.Error("Backup contains no data.")
        }

        val restoreDir = File(context.cacheDir, "mikubackup_restore_${System.nanoTime()}").also { it.mkdirs() }
        var snapshotDir: File? = null
        try {
            val validatedEntries = mutableListOf<Pair<File, String>>()
            for (i in 0 until files.length()) {
                val entry = files.optJSONObject(i) ?: continue
                val dest = resolveSafeRestoreDestination(restoreDir, entry.optString("path"))
                    ?: return ImportResult.Error("Backup contains an invalid file path.")
                val encoded = entry.optString("base64")
                if (encoded.isBlank()) continue
                validatedEntries.add(dest to encoded)
            }

            for ((dest, encoded) in validatedEntries) {
                val bytes = try {
                    Base64.decode(encoded, Base64.DEFAULT).takeIf { it.size <= MAX_ENTRY_BYTES }
                } catch (_: IllegalArgumentException) {
                    null
                } ?: return ImportResult.Error("The backup contains a corrupt or oversized file.")

                dest.parentFile?.mkdirs()
                dest.writeBytes(bytes)
            }

            val fontsDir = File(restoreDir, "fonts")
            val invalidFont = fontsDir.takeIf { it.exists() }
                ?.listFiles()
                ?.firstOrNull { it.isFile && !isRestorableFontFile(it) }
            if (invalidFont != null) {
                return ImportResult.Error("The backup contains an invalid custom font.")
            }

            // Snapshot MMKV, native SharedPreferences, and custom font state
            // before mutating anything so a failure during SP, banner, font,
            // sound, or post-restore setup rolls back cleanly.
            val snapDir = File(context.cacheDir, "mikubackup_snapshot_${System.nanoTime()}").also { it.mkdirs() }
            snapshotDir = snapDir
            val mmkvSnapDir = File(snapDir, "mmkv").also { it.mkdirs() }
            val fontSnapDir = File(snapDir, "font").also { it.mkdirs() }
            val previousNativeBackup = com.miku.ray.MikuProfiles.impl?.let { impl ->
                runCatching { impl.exportBackup() }
                    .onFailure { LogUtil.e(AppConfig.TAG, "Native backup snapshot before restore failed", it) }
                    .getOrNull()
            }
            val previousFontEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false)
            val previousFontName = CustomFontManager.getFontDisplayName()
            val existingFont = CustomFontManager.getFontFile(context)?.takeIf { it.isFile }
            val previousFontOriginalName = existingFont?.name
            val previousFontBackup = existingFont?.let { current ->
                val copy = File(fontSnapDir, current.name)
                runCatching {
                    current.copyTo(copy, overwrite = true)
                    copy
                }.onFailure {
                    LogUtil.e(AppConfig.TAG, "Font snapshot before restore failed", it)
                }.getOrNull()
            }
            // backupAllToDirectory reports the number of instances it persisted,
            // so "taken" means at least one store made it into the snapshot.
            val snapshotTaken: Boolean = try {
                MMKV.backupAllToDirectory(mmkvSnapDir.absolutePath) > 0
            } catch (error: Throwable) {
                LogUtil.e(AppConfig.TAG, "MMKV snapshot before restore failed; continuing without rollback", error)
                false
            }

            val count = MMKV.restoreAllFromDirectory(restoreDir.absolutePath)
            if (count <= 0) return ImportResult.Error("MMKV restore produced no data.")

            var nativeRestoreAttempted = false
            val installedBanners = mutableListOf<File>()
            val installedSounds = mutableListOf<File>()
            try {
                if (nativeBackup != null) {
                    nativeRestoreAttempted = true
                    com.miku.ray.MikuProfiles.impl?.restoreBackup(nativeBackup)
                }

                installedBanners += restoreBannerImages(context, restoreDir)
                SettingsManager.preloadAllBanners(context)
                if (!restoreCustomFont(context, restoreDir)) {
                    throw IOException("The backup contains an invalid custom font.")
                }
                val (restoredSounds, obsoleteSoundUris) = restoreCustomSounds(context, restoreDir)
                installedSounds += restoredSounds

                SettingsChangeManager.makeSetupGroupTab()
                SettingsChangeManager.makeRestartService()

                applyRestoredUi(context)
                SettingsManager.initApp(context)
                obsoleteSoundUris.forEach { deleteManagedSoundFile(context, it) }
                return ImportResult.Success(count.toInt())
            } catch (error: Exception) {
                installedBanners.forEach { runCatching { it.delete() } }
                installedSounds.forEach { runCatching { it.delete() } }
                if (snapshotTaken) {
                    runCatching { MMKV.restoreAllFromDirectory(mmkvSnapDir.absolutePath) }
                        .onFailure { LogUtil.e(AppConfig.TAG, "MMKV rollback after failed restore also failed", it) }
                }
                if (nativeRestoreAttempted && previousNativeBackup != null) {
                    runCatching { com.miku.ray.MikuProfiles.impl?.restoreBackup(previousNativeBackup) }
                        .onFailure { LogUtil.e(AppConfig.TAG, "Native profile rollback after failed restore also failed", it) }
                }
                runCatching {
                    if (previousFontBackup != null && previousFontBackup.exists()) {
                        val restored = CustomFontManager.restoreFontFile(context, previousFontBackup, previousFontName)
                        if (restored == null && previousFontOriginalName != null) {
                            val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
                            fontDir.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
                            previousFontBackup.copyTo(File(fontDir, previousFontOriginalName), overwrite = true)
                        }
                    } else {
                        CustomFontManager.clearFont(context)
                    }
                }.onFailure {
                    LogUtil.e(AppConfig.TAG, "Font file rollback after failed restore also failed", it)
                }
                runCatching {
                    MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_USE_CUSTOM, previousFontEnabled)
                    MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, previousFontName ?: "")
                    if (previousFontEnabled) {
                        CustomFontManager.applyGlobalOverride(context)
                    } else {
                        CustomFontManager.restoreGlobalOverride()
                    }
                }.onFailure {
                    LogUtil.e(AppConfig.TAG, "Font state rollback after failed restore also failed", it)
                }
                runCatching { SettingsManager.preloadAllBanners(context) }
                throw error
            }
        } finally {
            restoreDir.deleteRecursively()
            snapshotDir?.deleteRecursively()
        }
    }


    private fun collectFilesAsBase64(dir: File, prefix: String, out: JSONArray) {
        dir.listFiles()?.forEach { file ->
            val relative = if (prefix.isEmpty()) file.name else "$prefix/${file.name}"
            if (file.isFile) {
                if (file.length() > MAX_ENTRY_BYTES) return@forEach
                val bytes = file.readBytes()
                out.put(JSONObject().apply {
                    put("path", relative)
                    put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                })
            } else if (file.isDirectory) {
                collectFilesAsBase64(file, relative, out)
            }
        }
    }


    private fun applyRestoredUi(context: Context) {
        try {
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false)) {
                CustomFontManager.getFontFile(context)?.let {
                    CustomFontManager.applyGlobalOverride(context)
                }
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to re-apply custom font after restore", e)
        }

        try {
            LauncherAliasSwitcher.applyAliases(
                context,
                LauncherAliasSwitcher.currentIconVariant(),
                LauncherAliasSwitcher.currentNameVariant()
            )
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to apply launcher aliases after restore", e)
        }

        try {
            SettingsChangeManager.notifyUiCustomizationChanged()
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to notify UI customization after restore", e)
        }

        try {
            SelectedProfileBannerController.notifyChanged(context)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to notify selected profile banner after restore", e)
        }
    }

    private fun backupBannerImages(context: Context, backupDir: File) {
        val bannerKeys = listOf(
            AppConfig.PREF_CUSTOM_HOME_BANNER_URI,
            AppConfig.PREF_CUSTOM_SHEET_BANNER_URI,
            AppConfig.PREF_PROFILE_BANNER_URI,
            AppConfig.PREF_SELECTED_BANNER_URI,
            AppConfig.PREF_CUSTOM_THEME_BANNER_URI,
            AppConfig.PREF_CUSTOM_BANNER_SETTINGS_CHARACTER_URI,
        )
        val bannersDir = File(backupDir, "banners").also { it.mkdirs() }
        for (key in bannerKeys) {
            val uriString = MmkvManager.decodeSettingsString(key) ?: continue
            if (uriString.isBlank()) continue
            var tmp: File? = null
            try {
                val uri = Uri.parse(uriString)
                val srcFile = if (uri.scheme == "file") {
                    File(uri.path!!)
                } else {
                    val tmpFile = File(context.cacheDir, "banner_backup_tmp_$key.jpg")
                    tmp = tmpFile
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        tmpFile.outputStream().use { input.copyTo(it) }
                    }
                    tmpFile
                }
                if (srcFile.exists()) {
                    srcFile.copyTo(File(bannersDir, "$key.jpg"), overwrite = true)
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to backup banner for key $key", e)
            } finally {
                tmp?.delete()
            }
        }
    }

    private fun backupCustomSounds(context: Context, backupDir: File) {
        val soundsDir = File(backupDir, "sounds").also { it.mkdirs() }
        val soundKeys = listOf(
            AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI,
            AppConfig.PREF_CUSTOM_DISCONNECT_SOUND_URI
        )
        for (key in soundKeys) {
            val uriString = MmkvManager.decodeSettingsString(key).orEmpty()
            if (uriString.isBlank()) continue
            var tmp: File? = null
            try {
                val uri = Uri.parse(uriString)
                val srcFile = if (uri.scheme == "file") {
                    File(uri.path.orEmpty())
                } else {
                    val tmpFile = File(context.cacheDir, "sound_backup_tmp_$key")
                    tmp = tmpFile
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        tmpFile.outputStream().use { input.copyTo(it) }
                    }
                    tmpFile
                }
                if (srcFile.exists()) {
                    srcFile.copyTo(File(soundsDir, "$key.bin"), overwrite = true)
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to backup sound for key $key", e)
            } finally {
                tmp?.delete()
            }
        }
    }

    private fun backupCustomFont(context: Context, backupDir: File) {
        val srcFile = CustomFontManager.getFontFile(context) ?: return
        try {
            val fontsDir = File(backupDir, "fonts").also { it.mkdirs() }
            srcFile.copyTo(File(fontsDir, srcFile.name), overwrite = true)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to backup custom font", e)
        }
    }

    private fun isRestorableFontFile(file: File): Boolean {
        if (!file.isFile || file.length() > ManagedAssetFiles.MAX_FONT_BYTES) return false
        if (!CustomFontManager.isValidFontFile(file)) return false
        val typeface = runCatching { Typeface.createFromFile(file) }.getOrNull()
        return typeface != null && typeface != Typeface.DEFAULT
    }

    private fun restoreBannerImages(context: Context, backupDir: File): List<File> {
        val bannerKeys = listOf(
            AppConfig.PREF_CUSTOM_HOME_BANNER_URI,
            AppConfig.PREF_CUSTOM_SHEET_BANNER_URI,
            AppConfig.PREF_PROFILE_BANNER_URI,
            AppConfig.PREF_SELECTED_BANNER_URI,
            AppConfig.PREF_CUSTOM_THEME_BANNER_URI,
            AppConfig.PREF_CUSTOM_BANNER_SETTINGS_CHARACTER_URI,
        )
        val bannersDir = File(backupDir, "banners")
        if (!bannersDir.exists()) return emptyList()

        val installed = mutableListOf<File>()
        for (key in bannerKeys) {
            val srcFile = File(bannersDir, "$key.jpg")
            if (!srcFile.exists()) {
                MmkvManager.encodeSettings(key, "")
                continue
            }
            try {
                val bannersOutDir = File(context.filesDir, "banners").apply { mkdirs() }
                var destFile = File(bannersOutDir, "${key}_${System.currentTimeMillis()}.jpg")
                if (destFile.exists()) {
                    destFile = File(bannersOutDir, "${key}_${System.nanoTime()}.jpg")
                }
                srcFile.copyTo(destFile, overwrite = true)
                installed += destFile
                MmkvManager.encodeSettings(key, Uri.fromFile(destFile).toString())
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to restore banner for key $key", e)
                MmkvManager.encodeSettings(key, "")
            }
        }
        return installed
    }

    private fun restoreCustomFont(context: Context, backupDir: File): Boolean {
        val fontsDir = File(backupDir, "fonts")
        val srcFile = fontsDir.takeIf { it.exists() }
            ?.listFiles()
            ?.filter { it.isFile }
            ?.minByOrNull { it.name }

        if (srcFile == null) {
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false)) {
                MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_USE_CUSTOM, false)
            }
            return true
        }

        val existingDisplayName = MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT_CUSTOM_NAME)
        val restored = CustomFontManager.restoreFontFile(context, srcFile, existingDisplayName ?: srcFile.name)
        if (restored == null) {
            LogUtil.e(AppConfig.TAG, "Restored custom font file was invalid, falling back to default")
            return false
        }
        return true
    }

    private fun restoreCustomSounds(context: Context, backupDir: File): Pair<List<File>, List<String>> {
        val soundsDir = File(backupDir, "sounds")
        val soundsOutDir = File(context.filesDir, "sounds").apply { mkdirs() }
        val soundKeys = listOf(
            AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI,
            AppConfig.PREF_CUSTOM_DISCONNECT_SOUND_URI
        )
        val installed = mutableListOf<File>()
        val obsoleteUris = mutableListOf<String>()
        for (key in soundKeys) {
            val srcFile = File(soundsDir, "$key.bin")
            val oldUri = MmkvManager.decodeSettingsString(key)
            if (!srcFile.exists()) {
                if (!oldUri.isNullOrBlank()) {
                    obsoleteUris += oldUri
                }
                MmkvManager.encodeSettings(key, "")
                continue
            }
            try {
                var destFile = File(soundsOutDir, "${key}_${System.currentTimeMillis()}.bin")
                if (destFile.exists()) {
                    destFile = File(soundsOutDir, "${key}_${System.nanoTime()}.bin")
                }
                srcFile.copyTo(destFile, overwrite = true)
                installed += destFile
                MmkvManager.encodeSettings(key, Uri.fromFile(destFile).toString())
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to restore sound for key $key", e)
                MmkvManager.encodeSettings(key, "")
            }
        }
        return installed to obsoleteUris
    }

    private fun deleteManagedSoundFile(context: Context, uriString: String?) {
        ManagedAssetFiles.deleteManagedFile(context, uriString, ManagedAssetFiles.SOUNDS)
    }
}
