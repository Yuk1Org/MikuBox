package com.miku.ray.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.miku.ray.AppConfig
import com.miku.ray.util.LogUtil

/**
 * App-update hook only.
 *
 * The tunnel never starts on its own: there is no boot start, no sticky
 * restart and no recovery alarm. This receiver survives for the one piece of
 * housekeeping an update needs — re-arming the subscription schedule — and
 * does not touch the VPN.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        if (context == null) return
        if (action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        LogUtil.i(AppConfig.TAG, "BootReceiver: app updated, refreshing subscription schedule")
        val handler = onPackageReplaced
        if (handler != null) {
            handler(context)
        } else {
            // Fallback for test/non-MikuApp processes where MikuApp.onCreate has not wired the hook.
            runCatching {
                val clazz = Class.forName("com.mikubox.mihomo.profile.MihomoSubscriptionUpdater")
                val instance = clazz.getField("INSTANCE").get(null)
                clazz.getMethod("reconfigure", Context::class.java).invoke(instance, context)
            }.onFailure { error ->
                LogUtil.w(AppConfig.TAG, "BootReceiver: failed to reconfigure subscriptions: ${error.message}")
            }
        }
    }

    companion object {
        @Volatile
        var onPackageReplaced: ((Context) -> Unit)? = null
    }
}
