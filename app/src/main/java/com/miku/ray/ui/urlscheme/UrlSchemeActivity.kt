package com.miku.ray.ui.urlscheme

import com.miku.ray.ui.base.BaseActivity
import com.miku.ray.ui.main.MainActivity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.AngConfigManager
import com.miku.ray.util.ImportConfirmation
import com.miku.ray.util.LogUtil
import com.miku.ray.util.requestSubscriptionImportName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class UrlSchemeActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_none)

        try {
            var link: String? = null
            // Any externally delivered intent (including explicit ACTION_SEND
            // from another installed app) must ask before importing.
            intent.apply {
                if (action == Intent.ACTION_SEND) {
                    if ("text/plain" == type) {
                        link = getStringExtra(Intent.EXTRA_TEXT)?.let { prepare(it, null) }
                    }
                } else if (action == Intent.ACTION_VIEW) {
                    when (data?.host?.lowercase(java.util.Locale.ROOT)) {
                        "install-config", "install-sub" -> {
                            val uri: Uri? = intent.data
                            val shareUrl = uri?.getQueryParameter("url").orEmpty()
                            link = prepare(shareUrl, uri?.fragment)
                        }

                        else -> {
                            Toast.makeText(applicationContext, getString(R.string.toast_failure), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }

            val pending = link
            if (pending == null) {
                openMain()
            } else {
                ImportConfirmation.ask(this, pending) { accepted ->
                    if (accepted) import(pending) else openMain()
                }
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Error processing URL scheme", e)
            Toast.makeText(applicationContext, getString(R.string.toast_failure), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    /** The text to import, or null when there is nothing usable in [uriString]. */
    private fun prepare(uriString: String?, fragment: String?): String? {
        if (uriString.isNullOrEmpty()) {
            return null
        }
        // Uri.getQueryParameter("url") already percent-decodes ACTION_VIEW once,
        // and ACTION_SEND delivers the literal text. Avoid URLDecoder.decode so
        // '+' and '%26' are preserved without double-decoding or form semantics.
        var prepared = uriString
        val uri = Uri.parse(prepared) ?: return null
        if (uri.fragment.isNullOrEmpty() && !fragment.isNullOrEmpty() && !prepared.contains('#')) {
            prepared += "#$fragment"
        }
        return prepared
    }

    private fun import(decodedUrl: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            // importBatchConfig throws on a failed fetch or an unparsable body;
            // an uncaught exception here would take the process down.
            val (count, countSub) = try {
                AngConfigManager.importBatchConfig(
                    decodedUrl,
                    "",
                    false
                ) { suggested, existing ->
                    requestSubscriptionImportName(suggested, existing)
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to import the shared link", e)
                0 to 0
            }
            withContext(Dispatchers.Main) {
                val messageRes = if (count + countSub > 0) {
                    R.string.import_subscription_success
                } else {
                    R.string.import_subscription_failure
                }
                val message = getString(messageRes)
                Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
                // Only now: finishing earlier cancels lifecycleScope and the
                // import with it.
                openMain()
            }
        }
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
