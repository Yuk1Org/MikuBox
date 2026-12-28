package com.mikubox.mihomo.service

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import com.miku.ray.ui.main.MainActivity
import java.util.Locale

/**
 * Exported relay for [Intent.ACTION_VIEW] imports of `.mikubackup` and
 * `.mikutheme` files so [MainActivity] stays non-exported.
 *
 * Only the validated URI and safe launch flags are forwarded; [MainActivity]
 * still requires explicit confirmation before reading or applying the file.
 */
class FileImportActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent
        val uri = incoming
            ?.takeIf { it.action == Intent.ACTION_VIEW }
            ?.data
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        if (uri == null || scheme !in ALLOWED_SCHEMES) {
            finish()
            return
        }
        val forward = Intent(Intent.ACTION_VIEW, uri).apply {
            setClass(this@FileImportActivity, MainActivity::class.java)
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
            // Forward only the validated URI (never arbitrary caller clipData items)
            // when a content:// grant needs propagation to MainActivity.
            if (scheme == "content" && incoming.clipData != null) {
                clipData = ClipData.newRawUri(null, uri)
            }
        }
        startActivity(forward)
        finish()
    }

    private companion object {
        val ALLOWED_SCHEMES = setOf("content", "file")
    }
}
