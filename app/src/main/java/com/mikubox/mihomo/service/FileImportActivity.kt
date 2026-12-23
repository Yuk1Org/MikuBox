package com.mikubox.mihomo.service

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.miku.ray.ui.main.MainActivity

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
        if (uri == null) {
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
            incoming.clipData?.let { clipData = it }
        }
        startActivity(forward)
        finish()
    }
}
