package com.miku.ray.util

import android.app.Activity
import android.net.Uri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miku.ray.R
import java.util.Locale

/**
 * The question asked before a link that another app handed us is imported.
 *
 * The deep-link entry points are reachable from any installed app or web page,
 * and an imported profile carries its own rules and DNS, so a link must not
 * change what the tunnel does without the user agreeing to it.
 */
object ImportConfirmation {

    private val OPAQUE_SCHEMES = setOf("vmess", "ssr")
    private const val MAX_HOST_LENGTH = 64

    fun isWrapperLink(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return (scheme == "clash" && host == "install-config") ||
            (scheme == "sn" && host == "subscription") ||
            (scheme == "v2rayng" && (host == "install-config" || host == "install-sub"))
    }

    private fun sanitizeHost(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            val isBidi = ch in '\u202A'..'\u202E' ||
                ch in '\u2066'..'\u2069' ||
                ch == '\u200E' || ch == '\u200F' || ch == '\u061C'
            if (!Character.isISOControl(ch) && !isBidi) {
                append(ch)
            }
        }
    }

    /**
     * Names where [text] comes from without echoing anything secret: only the
     * scheme and host are shown, never the userinfo, path, query or a Base64
     * payload. A multi-line paste shows its first link and how many follow it.
     */
    fun describe(text: String): String {
        val links = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        if (links.isEmpty()) return ""
        val first = describeOne(links.first())
        return if (links.size > 1) "$first (+${links.size - 1})" else first
    }

    private fun describeOne(link: String): String {
        val uri = runCatching { Uri.parse(link) }.getOrNull() ?: return "?"
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return "?"
        // clash://install-config?url=https://provider/sub names the provider, not
        // the wrapper.
        val target = if (isWrapperLink(uri)) {
            uri.getQueryParameter("url")
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
                ?.takeIf { it.scheme != null && !it.host.isNullOrEmpty() }
                ?: uri
        } else uri
        val targetScheme = target.scheme?.lowercase(Locale.ROOT) ?: scheme
        val isOpaque = targetScheme in OPAQUE_SCHEMES ||
            (targetScheme == "ss" && target.encodedAuthority?.contains('@') != true)
        val host = if (isOpaque) {
            null
        } else {
            target.host
                ?.let(::sanitizeHost)
                ?.takeIf { it.isNotEmpty() && it.length <= MAX_HOST_LENGTH }
        }
        return "$targetScheme://${host ?: "…"}"
    }

    /** Reports the decision once, whichever way the dialog is closed. */
    fun ask(activity: Activity, text: String, onDecision: (Boolean) -> Unit) {
        var decided = false
        fun decide(accepted: Boolean) {
            if (decided) return
            decided = true
            onDecision(accepted)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.import_confirm_title)
            .setMessage(activity.getString(R.string.import_confirm_message, describe(text)))
            .setPositiveButton(R.string.import_confirm_positive) { _, _ -> decide(true) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> decide(false) }
            .setOnCancelListener { decide(false) }
            // A rotation tears the dialog down with the activity; the recreated
            // instance asks again, so that dismissal is not an answer.
            .setOnDismissListener { if (!activity.isChangingConfigurations) decide(false) }
            .showBlur()
    }
}
