package com.miku.ray.ui.userasset

import com.miku.ray.ui.base.BaseActivity
import android.os.Bundle
import android.text.TextUtils
import android.view.Menu
import android.view.MenuItem
import com.miku.ray.util.showDeleteConfirmDialog
import com.google.android.material.appbar.MaterialToolbar
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.databinding.ActivityUserAssetUrlBinding
import com.miku.ray.dto.entities.AssetUrlItem
import com.miku.ray.extension.applyEdgeToEdgeListInsets
import com.miku.ray.extension.snackbarError
import com.miku.ray.extension.snackbarSuccess
import com.miku.ray.extension.toastSuccess
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.LogUtil
import com.miku.ray.util.Utils
import java.io.File

class UserAssetUrlActivity : BaseActivity() {
    companion object {
        const val ASSET_URL_QRCODE = "ASSET_URL_QRCODE"
    }

    private val binding by lazy { ActivityUserAssetUrlBinding.inflate(layoutInflater) }

    private var del_config: MenuItem? = null
    private var save_config: MenuItem? = null

    private val extDir by lazy { File(Utils.userAssetPath(this)) }
    private val editAssetId by lazy { intent.getStringExtra("assetId").orEmpty() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(binding.root)

        binding.userAssetUrlScrollContent.applyEdgeToEdgeListInsets()

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setupToolbar(toolbar, showHomeAsUp = true, title = getString(R.string.title_user_asset_add_url), subtitle = getString(R.string.subtitle_user_asset_url))

        val assetItem = MmkvManager.decodeAsset(editAssetId)
        val assetUrlQrcode = intent.getStringExtra(ASSET_URL_QRCODE)
        val assetNameQrcode = assetUrlQrcode?.let {
            runCatching { android.net.Uri.parse(it).lastPathSegment }.getOrNull()
                ?.let(UserAssetViewModel::sanitizeAssetFileName)
        }

        when {
            assetItem != null -> bindingAsset(assetItem)
            assetUrlQrcode != null -> {
                binding.etRemarks.setText(assetNameQrcode)
                binding.etUrl.setText(assetUrlQrcode)
            }
            else -> clearAsset()
        }
    }

    private fun bindingAsset(assetItem: AssetUrlItem): Boolean {
        binding.etRemarks.setText(Utils.getEditable(assetItem.remarks))
        binding.etUrl.setText(Utils.getEditable(assetItem.url))
        return true
    }

    private fun clearAsset(): Boolean {
        binding.etRemarks.text = null
        binding.etUrl.text = null
        return true
    }

    private fun saveServer(): Boolean {
        val existingItem = MmkvManager.decodeAsset(editAssetId)
        val rawRemarks = binding.etRemarks.text?.toString().orEmpty()
        val safeRemarks = UserAssetViewModel.sanitizeAssetFileName(rawRemarks)
        if (safeRemarks == null) {
            snackbarError(
                getString(R.string.sub_setting_remarks),
                title = getString(R.string.title_alerter_error)
            )
            return false
        }
        if (existingItem?.locked == true || (existingItem == null && UserAssetViewModel.isBuiltInGeoAssetName(safeRemarks))) {
            snackbarError(
                getString(R.string.toast_action_not_allowed),
                title = getString(R.string.title_alerter_error)
            )
            return false
        }

        val url = binding.etUrl.text?.toString().orEmpty().trim()
        if (TextUtils.isEmpty(url)) {
            snackbarError(
                getString(R.string.title_url),
                title = getString(R.string.title_alerter_error)
            )
            return false
        }

        val assetId = if (existingItem != null) editAssetId else Utils.getUuid()
        val assetList = MmkvManager.decodeAssetUrls()
        if (assetList.any { it.assetUrl.remarks == safeRemarks && it.guid != assetId }) {
            snackbarError(
                getString(R.string.msg_remark_is_duplicate),
                title = getString(R.string.title_alerter_error)
            )
            return false
        }

        val previousRemarks = existingItem?.remarks
        val assetItem = (existingItem ?: AssetUrlItem()).apply {
            remarks = safeRemarks
            this.url = url
        }

        if (!MmkvManager.encodeAsset(assetId, assetItem)) {
            snackbarError(
                getString(R.string.toast_failure),
                title = getString(R.string.title_alerter_error)
            )
            return false
        }
        if (existingItem != null && previousRemarks != safeRemarks) {
            deleteAssetFileIfSafe(previousRemarks)
        }
        toastSuccess(R.string.toast_success)
        finish()
        return true
    }

    private fun deleteAssetFileIfSafe(remarks: String?) {
        val safeName = UserAssetViewModel.sanitizeAssetFileName(remarks) ?: return
        runCatching {
            val canonicalDir = extDir.canonicalFile
            val file = File(extDir, safeName)
            if (file.canonicalFile.parentFile == canonicalDir && file.exists()) {
                file.delete()
            }
        }.onFailure { e ->
            LogUtil.e(AppConfig.TAG, "Failed to delete asset file: $safeName", e)
        }
    }

    private fun deleteServer(): Boolean {
        if (editAssetId.isNotEmpty()) {
            if (MmkvManager.decodeAsset(editAssetId)?.locked == true) return false
            showDeleteConfirmDialog(context = this, messageRes = R.string.del_file_asset_dialog_comfirm_message) {
                val existingItem = MmkvManager.decodeAsset(editAssetId)
                if (existingItem?.locked == true) return@showDeleteConfirmDialog
                deleteAssetFileIfSafe(existingItem?.remarks)
                MmkvManager.removeAssetUrl(editAssetId)
                finish()
            }
        }
        return true
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.action_server, menu)
        del_config = menu.findItem(R.id.del_config)
        save_config = menu.findItem(R.id.save_config)

        if (editAssetId.isEmpty()) {
            del_config?.isVisible = false
        }

        return super.onCreateOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {
        R.id.del_config -> {
            deleteServer()
            true
        }

        R.id.save_config -> {
            saveServer()
            true
        }

        else -> super.onOptionsItemSelected(item)
    }

}
