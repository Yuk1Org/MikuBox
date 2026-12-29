package com.miku.ray.util

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.LayoutInflater
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.databinding.ItemQrcodeBinding
import com.miku.ray.extension.snackbarError
import com.miku.ray.extension.snackbarSuccess
import com.miku.ray.remixicon.R as RemixR
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared QR code preview and export dialog used by MainActivity and SubSettingActivity.
 * Supports sharing the rendered QR image as a PNG via FileProvider and saving it to
 * a user-chosen document URI via ACTION_CREATE_DOCUMENT.
 */
object QrCodeExportDialog {
    private const val SHARED_QR_DIR = "shared_qr"
    private const val MAX_FILE_NAME_LENGTH = 48
    @androidx.annotation.VisibleForTesting
    const val SHARE_FILE_RETENTION_MS = 3_600_000L

    internal fun pruneExpiredShareFiles(shareDir: File, nowMs: Long = System.currentTimeMillis()) {
        val cutoff = nowMs - SHARE_FILE_RETENTION_MS
        shareDir.listFiles()?.forEach { existing ->
            if (existing.isFile && existing.lastModified() < cutoff) {
                existing.delete()
            }
        }
    }

    fun suggestedFileName(rawName: String): String {
        val safe = rawName.trim()
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_', '.', '-')
            .take(MAX_FILE_NAME_LENGTH)
            .ifBlank { "config" }
        return "MikuBox_qr_$safe.png"
    }

    fun writeShareFile(context: Context, bitmap: Bitmap, rawName: String): File {
        val shareDir = File(context.cacheDir, SHARED_QR_DIR).apply { mkdirs() }
        pruneExpiredShareFiles(shareDir)
        val file = File(shareDir, suggestedFileName(rawName))
        file.outputStream().use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                "Failed to encode QR PNG"
            }
        }
        return file
    }

    fun writeToUri(context: Context, bitmap: Bitmap, uri: Uri): Boolean {
        return runCatching {
            val stream = context.contentResolver.openOutputStream(uri) ?: return false
            stream.use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    "Failed to encode QR PNG"
                }
            }
            true
        }.getOrElse { error ->
            LogUtil.e(AppConfig.TAG, "Failed to save QR image", error)
            false
        }
    }

    fun showForResult(
        activity: AppCompatActivity,
        result: com.miku.ray.handler.AngConfigManager.QrShareResult,
        onSaveRequested: (Bitmap, String) -> Unit,
    ) {
        when (result) {
            is com.miku.ray.handler.AngConfigManager.QrShareResult.Ready -> {
                show(activity, result.bitmap, result.name, onSaveRequested)
            }
            is com.miku.ray.handler.AngConfigManager.QrShareResult.TooLarge -> {
                activity.snackbarError(
                    activity.getString(R.string.qr_too_large, result.byteCount, result.maxBytes),
                    title = activity.getString(R.string.title_alerter_error),
                )
            }
            com.miku.ray.handler.AngConfigManager.QrShareResult.Unavailable -> {
                activity.snackbarError(
                    activity.getString(R.string.toast_failure),
                    title = activity.getString(R.string.title_alerter_error),
                )
            }
        }
    }

    fun show(
        activity: AppCompatActivity,
        bitmap: Bitmap,
        name: String,
        onSaveRequested: (Bitmap, String) -> Unit,
    ) {
        val fileName = suggestedFileName(name)
        val binding = ItemQrcodeBinding.inflate(LayoutInflater.from(activity))
        binding.ivQcode.setImageBitmap(bitmap)
        binding.ivQcode.contentDescription = activity.getString(R.string.qr_code_description)

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.title_qr_code)
            .setIcon(RemixR.drawable.rmx_qr_code_line)
            .setView(binding.root)
            .setPositiveButton(R.string.qr_save_image) { _, _ ->
                onSaveRequested(bitmap, fileName)
            }
            .setNeutralButton(R.string.qr_share_image) { _, _ ->
                shareImage(activity, bitmap, name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .showBlur()
    }

    private fun shareImage(activity: AppCompatActivity, bitmap: Bitmap, name: String) {
        activity.lifecycleScope.launch {
            val shared = withContext(Dispatchers.IO) {
                runCatching {
                    val file = writeShareFile(activity, bitmap, name)
                    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.cache", file)
                    uri to file.name
                }.getOrElse { error ->
                    LogUtil.e(AppConfig.TAG, "Failed to prepare QR share image", error)
                    null
                }
            }
            if (shared == null) {
                activity.snackbarError(
                    activity.getString(R.string.toast_failure),
                    title = activity.getString(R.string.title_alerter_error),
                )
                return@launch
            }
            val (uri, fileName) = shared
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, fileName)
                putExtra(Intent.EXTRA_TITLE, fileName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newUri(activity.contentResolver, fileName, uri)
            }
            activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.qr_share_image)))
        }
    }

    fun handleSaveResult(activity: AppCompatActivity, bitmap: Bitmap?, uri: Uri?) {
        if (bitmap == null || uri == null) return
        activity.lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                writeToUri(activity, bitmap, uri)
            }
            if (saved) {
                activity.snackbarSuccess(
                    activity.getString(R.string.qr_saved_success),
                    title = activity.getString(R.string.title_alerter_success),
                )
            } else {
                activity.snackbarError(
                    activity.getString(R.string.toast_failure),
                    title = activity.getString(R.string.title_alerter_error),
                )
            }
        }
    }
}
