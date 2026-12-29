package com.mikubox.mihomo.profile

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.miku.ray.util.LogUtil
import com.miku.ray.util.ProxyAuthenticator
import com.mikubox.mihomo.R
import com.mikubox.mihomo.core.CoreOverrides
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.service.VpnController
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.MalformedURLException
import java.net.Proxy
import java.net.URL
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Periodically updates native Mihomo subscription profiles, including after reboot. */
object MihomoSubscriptionUpdater {

    internal const val MAX_SUBSCRIPTION_BYTES = com.miku.ray.AppConfig.MAX_SUBSCRIPTION_BYTES
    private const val WORK_NAME = "mihomo-subscription-update"
    private const val CHANNEL_ID = "mihomo_subscription"
    private const val NOTIFICATION_ID = 2

    internal class SizeLimitExceededException(message: String) : IllegalStateException(message)

    internal fun validateSubscriptionScheme(url: URL) {
        val scheme = url.protocol.lowercase(Locale.ROOT)
        check(scheme == "http" || scheme == "https") {
            "Unsupported subscription protocol: $scheme"
        }
        check(!url.host.isNullOrBlank()) {
            "Subscription URL must include a host"
        }
    }

    internal fun resolveRedirectTarget(current: URL, location: String): URL {
        check(location.isNotBlank()) { "Subscription redirect Location header is blank" }
        val next = try {
            URL(current, location)
        } catch (e: MalformedURLException) {
            throw IllegalStateException("Invalid subscription redirect URL", e)
        }
        val currentScheme = current.protocol.lowercase(Locale.ROOT)
        val nextScheme = next.protocol.lowercase(Locale.ROOT)
        check(nextScheme == "http" || nextScheme == "https") {
            "Subscription redirect to unsupported scheme: $nextScheme"
        }
        check(!next.host.isNullOrBlank()) {
            "Subscription redirect URL must include a host"
        }
        check(!(currentScheme == "https" && nextScheme == "http")) {
            "Refusing insecure subscription redirect from https to http"
        }
        return next
    }

    internal fun readUtf8WithLimit(input: InputStream, maxBytes: Long, errorMessage: String): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val toRead = minOf(buffer.size.toLong(), (maxBytes - total) + 1L).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw SizeLimitExceededException(errorMessage)
            }
            output.write(buffer, 0, read)
        }
        return String(output.toByteArray(), Charsets.UTF_8)
    }

    data class UpdateResult(
        val added: List<String>,
        val deleted: List<String>,
    )

    /**
     * Schedules the periodic update for whatever subscriptions exist.
     *
     * Best effort: this runs from every path that changes a profile — adding a
     * subscription, editing one, restoring a backup — so it must not be the reason
     * one of those fails. A process where WorkManager is not up (an early start,
     * or a test) simply gets no schedule; the next change schedules it again.
     */
    fun reconfigure(context: Context) {
        synchronized(MihomoProfileStore) {
            runCatching {
                val manager = WorkManager.getInstance(context)
                val profiles = MihomoProfileStore.profiles(context).filter { it.isSubscription && it.updateIntervalMinutes > 0 }
                if (profiles.isEmpty()) {
                    manager.cancelUniqueWork(WORK_NAME)
                    return
                }

                val interval = profiles.minOf { it.updateIntervalMinutes.coerceAtLeast(15) }
                val request = PeriodicWorkRequestBuilder<UpdateWorker>(interval, TimeUnit.MINUTES).build()
                manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
            }.onFailure { error ->
                LogUtil.w(message = "subscription updates not scheduled: ${error.message}")
            }
        }
    }

    /**
     * The user asked for this subscription to be fetched only while the tunnel
     * is up ("the provider is never contacted directly"). Raised by [update]
     * when a fetch would have to go out directly; callers surface it as a
     * failed update instead of silently contacting the provider.
     */
    class BlockedWhileDisconnected(message: String) : IllegalStateException(message)

    /** True when this subscription must not be contacted in the current state. */
    fun blockedWhileDisconnected(profile: MihomoProfileStore.Profile): Boolean =
        profile.updateWhenConnectedOnly && !VpnController.isRunning

    fun update(context: Context, profile: MihomoProfileStore.Profile): UpdateResult {
        // The gate lives at the entry, not only in the worker loop: the
        // editor's save (including a first fetch), the subscription list's
        // update, the home-screen refresh and the importer all funnel through
        // here, and the flag promises the provider is never contacted
        // directly. Skipping is a failure the caller can show, not a silent
        // direct fetch.
        val safeEndpoint = profile.subscriptionUrl?.let { raw ->
            runCatching {
                val parsed = URL(raw)
                "${parsed.protocol}://${parsed.host}"
            }.getOrDefault("invalid-url")
        } ?: "invalid-url"
        if (blockedWhileDisconnected(profile)) {
            throw BlockedWhileDisconnected(
                "updateWhenConnectedOnly is set and the tunnel is down; not contacting $safeEndpoint",
            )
        }
        val url = requireNotNull(profile.subscriptionUrl)
        val routeThroughProxy = profile.updateThroughProxy &&
            (profile.config.isNotBlank() || VpnController.isRunning)
        val startedAt = System.nanoTime()
        LogUtil.d(message = "[Sub] update begin id=${profile.id} endpoint=$safeEndpoint throughProxy=$routeThroughProxy")
        // A first download cannot depend on the configuration it is downloading.
        // Preserve the preference: only an empty subscription may bootstrap directly.
        return try {
            val body = fetch(context, url, routeThroughProxy)
            val config = MihomoSubscriptionDecoder.toMihomoConfig(context, body)
            val previous = proxyNames(profile.config)
            val current = proxyNames(config)
            MihomoProfileStore.updateSubscription(context, profile, config)
            val added = current.filterNot(previous::contains)
            val deleted = previous.filterNot(current::contains)
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            LogUtil.i(
                message = "[Sub] update ok id=${profile.id} bodyBytes=${body.toByteArray(Charsets.UTF_8).size} " +
                    "proxies=${current.size} added=${added.size} deleted=${deleted.size} elapsedMs=$elapsedMs",
            )
            UpdateResult(added = added, deleted = deleted)
        } catch (error: Exception) {
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            LogUtil.w(
                message = "[Sub] update failed id=${profile.id} endpoint=$safeEndpoint elapsedMs=$elapsedMs: ${error.javaClass.simpleName}: ${error.message}",
            )
            throw error
        }
    }

    /** Extracts named proxy entries from the top-level Mihomo YAML proxy list. */
    internal fun proxyNames(config: String): List<String> {
        if (config.isBlank()) return emptyList()
        val root = runCatching {
            org.yaml.snakeyaml.Yaml(
                org.yaml.snakeyaml.constructor.SafeConstructor(
                    com.miku.ray.ui.server.ConfigDocument.loaderOptions(allowDuplicateKeys = true),
                ),
            ).load<Any>(config) as? Map<*, *>
        }.getOrNull() ?: return emptyList()
        val proxies = root["proxies"] as? List<*> ?: return emptyList()
        require(proxies.all { it is Map<*, *> }) { "Subscription proxies entries must be mappings" }
        return proxies.mapNotNull { entry ->
            (entry as? Map<*, *>)?.get("name")?.toString()?.trim()?.takeIf(String::isNotEmpty)
        }
    }

    private val subscriptionClient = okhttp3.OkHttpClient()

    /**
     * OkHttp follows cross-scheme redirects automatically when enabled, which
     * bypasses [resolveRedirectTarget]; disable it and follow redirects manually.
     */
    internal fun fetch(
        context: Context,
        initialUrl: String,
        throughProxy: Boolean = false,
        maxRedirects: Int = 5,
        baseClient: okhttp3.OkHttpClient = subscriptionClient,
    ): String {
        var target = URL(initialUrl)
        validateSubscriptionScheme(target)
        // Through the tunnel: the core's mixed port is what the update is sent to
        // when the user asks for a proxied refresh — and only while it is up,
        // because there is no proxy to route through otherwise.
        val proxy = if (throughProxy) {
            check(VpnController.isRunning) { "Connect before updating through the proxy" }
            val port = com.miku.ray.handler.SettingsManager.getHttpPort()
            require(port in 1..65535) { "Invalid proxy port" }
            Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port))
        } else {
            Proxy.NO_PROXY
        }
        val basicAuth = if (throughProxy) {
            CoreOverrides.proxyCredentials(context)
                ?.takeIf { (user, pass) -> user.isNotEmpty() || pass.isNotEmpty() }
                ?.let { (user, pass) -> okhttp3.Credentials.basic(user, pass, Charsets.UTF_8) }
        } else {
            null
        }
        val client = baseClient.newBuilder()
            .connectTimeout(15_000, TimeUnit.MILLISECONDS)
            .readTimeout(30_000, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .proxy(proxy)
            .apply {
                if (basicAuth != null) {
                    proxyAuthenticator(ProxyAuthenticator.basic(basicAuth))
                }
            }
            .build()
        repeat(maxRedirects + 1) {
            validateSubscriptionScheme(target)
            val requestBuilder = okhttp3.Request.Builder()
                .url(target)
                .get()
                .header("User-Agent", subscriptionUserAgent(context))
            // Only send preemptive Proxy-Authorization on plain http:// hops; on
            // https:// OkHttp would forward Request headers inside the TLS tunnel
            // to the origin server, so HTTPS relies solely on proxyAuthenticator.
            if (basicAuth != null && target.protocol.equals("http", ignoreCase = true)) {
                requestBuilder.header("Proxy-Authorization", basicAuth)
            }
            client.newCall(requestBuilder.build()).execute().use { response ->
                val code = response.code
                if (code in 300..399) {
                    val location = response.header("Location")
                        ?: error(context.getString(R.string.error_subscription_http, code))
                    target = resolveRedirectTarget(target, location)
                    return@repeat
                }
                check(code in 200..299) {
                    context.getString(R.string.error_subscription_http, code)
                }
                val sizeLimitError = "Subscription exceeds size limit (${MAX_SUBSCRIPTION_BYTES / (1024 * 1024)} MiB)"
                val body = response.body ?: return ""
                if (body.contentLength() > MAX_SUBSCRIPTION_BYTES) {
                    throw SizeLimitExceededException(sizeLimitError)
                }
                return body.byteStream().use { input ->
                    readUtf8WithLimit(input, MAX_SUBSCRIPTION_BYTES, sizeLimitError)
                }
            }
        }
        error(context.getString(R.string.error_subscription_http, 310))
    }

    /** POST_NOTIFICATIONS is runtime-granted on Android 13+; skip posting if denied. */
    private fun canPostNotifications(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun subscriptionUserAgent(context: Context): String {
        val appVersion = context.packageManager
            .getPackageInfo(context.packageName, 0)
            .versionName
            ?.removePrefix("UwU-")
            ?: "unknown"
        // Optional version metadata must not prevent downloading a subscription.
        val coreVersion = runCatching { MihomoCore.version() }.getOrDefault("unknown")
        return "MikuBox/$appVersion mihomo/$coreVersion android/${Build.VERSION.RELEASE}"
    }

    class UpdateWorker(
        appContext: Context,
        parameters: WorkerParameters,
    ) : CoroutineWorker(appContext, parameters) {

        // doWork only posts through NotificationManagerCompat after
        // canPostNotifications, which lint cannot trace through the lambdas.
        @android.annotation.SuppressLint("MissingPermission")
        override suspend fun doWork(): Result {
            ensureChannel(applicationContext)
            try {
                val profiles = MihomoProfileStore.profiles(applicationContext).filter { it.isSubscription && it.updateIntervalMinutes > 0 }
                var attempted = false
                var updated = false
                // One broken subscription must not stop the others, and the
                // ongoing notification has to leave even when some fail.
                profiles.forEach { profile ->
                    if (blockedWhileDisconnected(profile)) return@forEach
                    if (profile.updateThroughProxy && profile.config.isNotBlank() && !VpnController.isRunning) {
                        return@forEach
                    }
                    val intervalMs = profile.updateIntervalMinutes.coerceAtLeast(15) * 60_000L
                    val graceMs = minOf(60_000L, intervalMs / 10)
                    val age = System.currentTimeMillis() - profile.updatedAtMillis
                    if (age < intervalMs - graceMs) return@forEach
                    attempted = true
                    if (canPostNotifications(applicationContext)) {
                        // The grant can be pulled while the worker waits; a
                        // revoked notification must not fail the update.
                        runCatching {
                            NotificationManagerCompat.from(applicationContext).notify(
                                NOTIFICATION_ID,
                                NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                                    .setSmallIcon(R.mipmap.ic_launcher_monochrome)
                                    .setContentTitle(applicationContext.getString(R.string.subscription_update_title))
                                    .setContentText(profile.name)
                                    .setOngoing(true)
                                    .build(),
                            )
                        }
                    }
                    runCatching { update(applicationContext, profile) }.onSuccess { updated = true }
                }
                if (updated) {
                    runCatching { com.mikubox.mihomo.core.MikuRayProfileSync.sync(applicationContext) }
                }
                return if (!attempted || updated) Result.success() else Result.retry()
            } finally {
                NotificationManagerCompat.from(applicationContext).cancel(NOTIFICATION_ID)
            }
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.subscription_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }
}
