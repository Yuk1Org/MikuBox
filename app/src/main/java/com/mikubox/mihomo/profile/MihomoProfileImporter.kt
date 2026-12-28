package com.mikubox.mihomo.profile

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.mikubox.mihomo.R

/** Entry points for file, YAML, URI and subscription imports; intentionally UI-free. */
object MihomoProfileImporter {

    fun importConfig(context: Context, name: String, yaml: String, groupId: String = com.miku.ray.AppConfig.DEFAULT_SUBSCRIPTION_ID): MihomoProfileStore.Profile =
        MihomoProfileStore.create(context, name, MihomoSubscriptionDecoder.toMihomoConfig(context, yaml), groupId)

    fun importSubscription(
        context: Context,
        name: String,
        url: String,
        intervalMinutes: Long = 24 * 60,
        updateWhenConnectedOnly: Boolean = false,
        groupId: String = com.miku.ray.AppConfig.DEFAULT_SUBSCRIPTION_ID,
    ): MihomoProfileStore.Profile {
        val parsedUrl = try {
            java.net.URL(url)
        } catch (e: java.net.MalformedURLException) {
            throw IllegalArgumentException("Invalid subscription URL", e)
        }
        MihomoSubscriptionUpdater.validateSubscriptionScheme(parsedUrl)
        val profile = MihomoProfileStore.createSubscription(context, name, url, intervalMinutes, updateWhenConnectedOnly, groupId = groupId)
        // First fetch is an import operation, independent of the periodic schedule.
        // A failed fetch deliberately keeps the shell subscription: the user can
        // retry it from the edit page, and a blank-config profile cannot hold the
        // tunnel up nor route another subscription's proxied fetch through itself
        // (a first fetch always bootstraps directly), so it stays inert until it
        // finally downloads.
        MihomoSubscriptionUpdater.update(context, profile)
        return MihomoProfileStore.profiles(context).first { it.id == profile.id }
    }

    fun importUri(context: Context, uri: Uri, groupId: String = com.miku.ray.AppConfig.DEFAULT_SUBSCRIPTION_ID): MihomoProfileStore.Profile {
        val subscriptionUrl = if (com.miku.ray.util.ImportConfirmation.isWrapperLink(uri)) {
            uri.getQueryParameter("url")
        } else {
            null
        }
        if (!subscriptionUrl.isNullOrBlank()) {
            return importSubscription(
                context,
                uri.getQueryParameter("name") ?: context.getString(R.string.profile_subscription_default_name),
                subscriptionUrl,
                groupId = groupId,
            )
        }
        if (uri.scheme?.lowercase(java.util.Locale.ROOT) in setOf("ss", "ssr", "vmess", "vless", "trojan",
                "socks", "socks5", "hysteria", "hysteria2", "hy2", "tuic", "anytls", "wireguard", "ssh")) {
            return importConfig(context, uri.fragment ?: context.getString(R.string.profile_imported_default_name), uri.toString(), groupId)
        }
        // Any other URI is a document pointing at the YAML itself; the URI string
        // is not the content, so read it through the resolver.
        val content = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                MihomoSubscriptionUpdater.readUtf8WithLimit(
                    input,
                    MihomoSubscriptionUpdater.MAX_SUBSCRIPTION_BYTES,
                    "Import file exceeds size limit (${MihomoSubscriptionUpdater.MAX_SUBSCRIPTION_BYTES / (1024 * 1024)} MiB)",
                )
            }.orEmpty()
        } catch (e: MihomoSubscriptionUpdater.SizeLimitExceededException) {
            throw e
        } catch (_: Exception) {
            ""
        }
        if (content.isBlank()) {
            throw IllegalArgumentException(context.getString(R.string.error_import_file_empty))
        }
        return importConfig(context, displayName(context, uri), content, groupId)
    }

    /** The document's display name when the provider offers one, else its last segment. */
    private fun displayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0 && cursor.moveToFirst()) {
                        cursor.getString(column)?.takeIf { it.isNotBlank() }?.let { return it }
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: context.getString(R.string.profile_imported_default_name)
    }
}
