package com.mikubox.mihomo.service

import android.content.Context
import java.util.concurrent.Executors
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.MihomoCoreSettings
import com.mikubox.mihomo.core.MihomoTrafficDelta

/** Both Android services share one native core and one process-wide work queue. */
internal object CoreServiceRuntime {
    val executor = Executors.newSingleThreadExecutor()
    private val ownership = CoreOwnership()
    private var finishCurrent: () -> Unit = {}
    internal var stopCore: () -> Unit = { MihomoCore.stop() }
    internal var resetTrafficDelta: () -> Unit = { MihomoTrafficDelta.reset() }
    internal var startCore: (Context, String, Int, String, String, String) -> Result<Unit> =
        { context, config, tunFd, dnsOverride, overridesJson, homeName ->
            MihomoCore.start(context, config, tunFd, dnsOverride, overridesJson, homeName)
        }
    internal var attachTun: (Int) -> Result<Unit> = { fd -> MihomoCore.attachTun(fd) }
    internal var traffic: () -> MihomoCore.Traffic = { MihomoCore.traffic() }

    // Called only on executor; a destroyed service cannot stop its successor.
    fun start(owner: Any, beforeStop: () -> Unit = {}, action: () -> Result<Unit>): Result<Unit> {
        ownership.releaseCurrent(::stopCurrent)
        // Each successful launch begins a fresh native session with counters at
        // zero. Reset before the core starts so the first sample belongs to the
        // new session instead of being swallowed by the old baseline.
        resetTrafficDelta()
        return action().also {
            if (it.isSuccess) {
                ownership.claim(owner)
                finishCurrent = beforeStop
            } else {
                MihomoCoreSettings.clearSessionMixedPort()
            }
        }
    }

    fun stop(owner: Any) {
        ownership.release(owner, ::stopCurrent)
    }

    private fun stopCurrent() {
        try {
            finishCurrent()
        } finally {
            finishCurrent = {}
            try {
                stopCore()
            } finally {
                MihomoCoreSettings.clearSessionMixedPort()
                // A stopped core starts its next session from zero; drop the
                // baseline after the native stop so bytes during the request or
                // debounce window are still attributed to the old session.
                resetTrafficDelta()
            }
        }
    }
}

internal class CoreOwnership {
    private var current: Any? = null

    fun claim(owner: Any) { current = owner }

    fun release(owner: Any, stop: () -> Unit) {
        if (current !== owner) return
        current = null
        stop()
    }

    fun releaseCurrent(stop: () -> Unit) {
        current?.let { release(it, stop) }
    }
}
