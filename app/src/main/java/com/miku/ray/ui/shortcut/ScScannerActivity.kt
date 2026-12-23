package com.miku.ray.ui.shortcut
import com.miku.ray.ui.base.HelperBaseActivity
import com.miku.ray.ui.main.MainActivity

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.miku.ray.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.miku.ray.R
import com.miku.ray.handler.AngConfigManager
import com.miku.ray.util.LogUtil
import com.miku.ray.util.requestSubscriptionImportName

class ScScannerActivity : HelperBaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_none)
        importQRcode()
    }

    private fun importQRcode() {
        launchQRCodeScanner { scanResult ->
            if (scanResult != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val (count, countSub) = try {
                        AngConfigManager.importBatchConfig(
                            scanResult,
                            "",
                            false
                        ) { suggested, existing ->
                            requestSubscriptionImportName(suggested, existing)
                        }
                    } catch (e: Exception) {
                        LogUtil.e(AppConfig.TAG, "Failed to import scanned QR config", e)
                        0 to 0
                    }
                    withContext(Dispatchers.Main) {
                        val messageRes = if (count + countSub > 0) R.string.toast_success else R.string.toast_failure
                        val message = getString(messageRes)
                        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
                        startActivity(Intent(this@ScScannerActivity, MainActivity::class.java))
                        finish()
                    }
                }
            } else {
                finish()
            }
        }
    }
}
