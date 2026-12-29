package com.miku.ray.ui.preference.activity

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miku.ray.remixicon.R as RemixR
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.extension.applyEdgeToEdgeListInsets
import com.miku.ray.extension.snackbarSuccess
import com.miku.ray.extension.toastError
import com.miku.ray.extension.toastSuccess
import com.miku.ray.util.LogUtil
import com.miku.ray.util.ManagedAssetFiles
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsManager
import com.miku.ray.helper.MmkvPreferenceDataStore
import com.miku.ray.ui.base.BaseActivity
import com.miku.ray.ui.checkupdate.CheckUpdateActivity
import com.miku.ray.ui.preference.CustomBannerPreference
import com.miku.ray.ui.preference.CategoryStyleHelper
import com.miku.ray.ui.preference.SearchPreferenceHighlighter
import com.miku.ray.util.AppNameHelper
import com.miku.ray.util.showBlur
import com.yalantis.ucrop.UCrop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** About the app and its updates: version banner, update entry, launch auto-check. */
class AboutUpdateActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setupToolbar(toolbar, showHomeAsUp = true, title = getString(R.string.title_about_update), subtitle = getString(R.string.subtitle_about_update))

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
            .replace(R.id.settings_container, AboutUpdateFragment())
            .commit()
        }
    }

    class AboutUpdateFragment : PreferenceFragmentCompat() {

        private val navigateCheckUpdate by lazy { findPreference<CustomBannerPreference>(AppConfig.PREF_NAVIGATE_CHECK_UPDATE) }

        private val pickThemeBannerImage =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) startCropThemeBannerActivity(uri)
        }

        private val cropThemeBannerImage =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                val cacheUri = UCrop.getOutput(result.data!!) ?: run {
                    showImageError()
                    return@registerForActivityResult
                }
                val appContext = requireContext().applicationContext
                lifecycleScope.launch {
                    try {
                        val oldUri = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_THEME_BANNER_URI)
                        val savedUri = saveBannerFile(appContext, cacheUri, "theme_banner_")
                        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_THEME_BANNER_URI, savedUri.toString())
                        if (oldUri != savedUri.toString()) {
                            deleteOldFile(appContext, oldUri)
                        }
                        SettingsManager.preloadBanner(appContext, savedUri.toString())
                        if (!isUiAlive()) return@launch
                        navigateCheckUpdate?.refresh()
                        val ctx = context ?: return@launch
                        ctx.toastSuccess(getString(R.string.theme_banner_updated))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        showImageError(e)
                    }
                }
            } else if (result.resultCode == UCrop.RESULT_ERROR) {
                showImageError(result.data?.let { UCrop.getError(it) })
            }
        }

        override fun onCreatePreferences(bundle: Bundle?, s: String?) {
            preferenceManager.preferenceDataStore = MmkvPreferenceDataStore(triggersServiceRestart = false)
            addPreferencesFromResource(R.xml.pref_about_update)
            updateCheckUpdateSummary()
            CategoryStyleHelper.applyToFragment(this)

            navigateCheckUpdate?.setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), CheckUpdateActivity::class.java))
                true
            }

            navigateCheckUpdate?.onImageClick = {
                pickThemeBannerImage.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            }

            navigateCheckUpdate?.onImageLongClick = {
                val savedUri = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_THEME_BANNER_URI)
                if (!savedUri.isNullOrEmpty()) {
                    MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.theme_banner_delete_title)
                    .setIcon(RemixR.drawable.rmx_delete_bin_line)
                    .setMessage(R.string.theme_banner_delete_summary)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val appContext = context?.applicationContext ?: return@setPositiveButton
                        lifecycleScope.launch {
                            deleteOldFile(appContext, savedUri)
                            MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_THEME_BANNER_URI, "")
                            if (!isAdded) return@launch
                            val ctx = context ?: return@launch
                            navigateCheckUpdate?.refresh()
                            ctx.snackbarSuccess(getString(R.string.theme_banner_delete_summary), title = getString(R.string.title_alerter_success))
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .showBlur()
                }
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            SearchPreferenceHighlighter.applyFromIntent(this)
            applyEdgeToEdgeListInsets()
        }

        override fun onResume() {
            super.onResume()
            // The display name is set on the appearance page; re-reading here
            // keeps the banner's greeting honest after a round trip.
            updateCheckUpdateSummary()
        }

        private fun updateCheckUpdateSummary() {
            val appName = AppNameHelper.getDisplayName(requireContext())
            navigateCheckUpdate?.summary = getString(R.string.uwu_update_summary, appName)
        }

        private fun startCropThemeBannerActivity(sourceUri: Uri) {
            val destFile = File(requireContext().cacheDir, "cropped_theme_banner_temp.jpg")
            val destUri = Uri.fromFile(destFile)

            val displayMetrics = resources.displayMetrics
            val screenWidthPx = displayMetrics.widthPixels.toFloat()
            val screenHeightPx = displayMetrics.heightPixels.toFloat()

            val uCrop = UCrop.of(sourceUri, destUri)
            .withAspectRatio(screenWidthPx, screenHeightPx)
            .withMaxResultSize(896, 1984)

            try {
                uCrop.withOptions(UCrop.Options().apply {
                        setDimmedLayerColor(Color.parseColor("#CC000000"))
                        setCircleDimmedLayer(false)
                        setShowCropGrid(true)
                        setFreeStyleCropEnabled(true)
                })
            } catch (e: Exception) { e.printStackTrace() }
            cropThemeBannerImage.launch(uCrop.getIntent(requireContext()))
        }

        private fun isUiAlive(): Boolean =
            isAdded && activity?.let { !it.isFinishing && !it.isDestroyed } == true

        private fun showImageError(error: Throwable? = null) {
            if (error != null) LogUtil.e(AppConfig.TAG, "Failed to update theme banner image", error)
            if (!isUiAlive()) return
            val ctx = context ?: return
            val message = error?.message?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.toast_failure)
            ctx.toastError(message)
        }

        @Throws(IOException::class)
        private suspend fun saveBannerFile(context: Context, sourceUri: Uri, fileNamePrefix: String, ext: String = "jpg"): Uri = withContext(Dispatchers.IO) {
            val bannersDir = File(context.filesDir, "banners").apply { mkdirs() }
            val destFile = File(bannersDir, "${fileNamePrefix}${System.currentTimeMillis()}.$ext")
            val tempFile = File(bannersDir, "${destFile.name}.tmp")
            try {
                val input = context.contentResolver.openInputStream(sourceUri)
                    ?: throw IOException("Unable to open image stream")
                input.use { stream ->
                    tempFile.outputStream().use { output ->
                        ManagedAssetFiles.copyBounded(
                            stream,
                            output,
                            ManagedAssetFiles.MAX_IMAGE_BYTES,
                            "Image",
                        )
                    }
                }
                if (!tempFile.renameTo(destFile)) {
                    throw IOException("Failed to finalize banner image")
                }
            } finally {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
            }
            try {
                if (sourceUri.scheme == "file") {
                    val srcPath = sourceUri.path
                    if (srcPath != null) {
                        val srcFile = File(srcPath)
                        if (srcFile.exists() && srcFile.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator)) {
                            srcFile.delete()
                        }
                    }
                }
            } catch (_: Exception) {}
            return@withContext Uri.fromFile(destFile)
        }

        private suspend fun deleteOldFile(uriString: String?) {
            val appContext = context?.applicationContext ?: return
            deleteOldFile(appContext, uriString)
        }

        private suspend fun deleteOldFile(context: Context, uriString: String?) = withContext(Dispatchers.IO) {
            ManagedAssetFiles.deleteManagedFile(context, uriString, ManagedAssetFiles.BANNERS)
        }
    }
}
