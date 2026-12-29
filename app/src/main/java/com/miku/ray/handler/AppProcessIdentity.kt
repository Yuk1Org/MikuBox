package com.miku.ray.handler

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File

/**
 * One definition of which process this app instance is running in.
 *
 * `Application.getProcessName()` (API 28+) asks the platform for the process
 * name directly; on API 24-27 the kernel-provided `/proc/self/cmdline` is the
 * equivalent. The ActivityManager `runningAppProcesses` list is consulted only
 * as a last resort on those older releases, because it may be empty or omit the
 * current pid. An unresolved name is never treated as the main process: every
 * caller fails closed (non-main).
 */
object AppProcessIdentity {
    private const val PROBE_DELAY_SUFFIX = ":probe_delay"
    private const val PROBE_COUNTRY_SUFFIX = ":probe_country"

    fun currentProcessName(context: Context): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val name = runCatching { Application.getProcessName() }.getOrNull()
            if (!name.isNullOrBlank()) return name
            return readCmdline() ?: legacyProcessName(context)
        }
        return readCmdline() ?: legacyProcessName(context)
    }

    fun isMainProcess(context: Context): Boolean {
        val packageName = context.packageName
        if (packageName.isBlank()) return false
        val name = currentProcessName(context) ?: return false
        return name == packageName
    }

    fun isProbeProcess(context: Context): Boolean {
        val name = currentProcessName(context) ?: return false
        return name.endsWith(PROBE_DELAY_SUFFIX) || name.endsWith(PROBE_COUNTRY_SUFFIX)
    }

    private fun readCmdline(): String? = runCatching {
        val raw = File("/proc/self/cmdline").readText(Charsets.UTF_8)
        raw.substringBefore('\u0000').trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun legacyProcessName(context: Context): String? = runCatching {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
        manager.runningAppProcesses
            ?.firstOrNull { it.pid == Process.myPid() }
            ?.processName
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
