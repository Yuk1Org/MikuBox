package com.miku.ray.util

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

object SoundPlayer {

    private val lock = Any()
    private val playExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "miku-sound-player").apply { isDaemon = true }
    }
    private val requestSeq = AtomicLong(0L)
    @Volatile
    private var player: MediaPlayer? = null

    fun playConnect(context: Context) {
        playSound(context.applicationContext ?: context, AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI, R.raw.connect_sound)
    }

    fun playDisconnect(context: Context) {
        playSound(context.applicationContext ?: context, AppConfig.PREF_CUSTOM_DISCONNECT_SOUND_URI, R.raw.disconnect_sound)
    }

    private fun playSound(appContext: Context, preferenceKey: String, fallbackResId: Int) {
        val token = requestSeq.incrementAndGet()
        val customUri = runCatching { MmkvManager.decodeSettingsString(preferenceKey).orEmpty() }.getOrDefault("")
        playExecutor.execute {
            if (requestSeq.get() != token) return@execute
            release()
            val prepared = if (customUri.isNotBlank()) {
                createCustomPlayer(appContext, customUri) ?: createFallbackPlayer(appContext, fallbackResId)
            } else {
                createFallbackPlayer(appContext, fallbackResId)
            } ?: return@execute
            val shouldRelease = synchronized(lock) {
                if (requestSeq.get() != token) {
                    true
                } else {
                    player = prepared
                    runCatching { prepared.start() }.isFailure && player === prepared
                }
            }
            if (shouldRelease) {
                synchronized(lock) {
                    if (player === prepared) player = null
                }
                releasePlayer(prepared)
            }
        }
    }

    private fun createCustomPlayer(appContext: Context, customUri: String): MediaPlayer? {
        val candidate = MediaPlayer()
        return try {
            candidate.setDataSource(appContext, Uri.parse(customUri))
            candidate.setOnCompletionListener { releaseIfCurrent(candidate) }
            candidate.setOnErrorListener { _, _, _ -> releaseIfCurrent(candidate); true }
            candidate.prepare()
            candidate
        } catch (_: Throwable) {
            releasePlayer(candidate)
            null
        }
    }

    private fun createFallbackPlayer(appContext: Context, fallbackResId: Int): MediaPlayer? =
        runCatching {
            MediaPlayer.create(appContext, fallbackResId)?.apply {
                setOnCompletionListener { releaseIfCurrent(this) }
                setOnErrorListener { _, _, _ -> releaseIfCurrent(this); true }
            }
        }.getOrNull()

    private fun releaseIfCurrent(target: MediaPlayer) {
        val shouldRelease = synchronized(lock) {
            if (player === target) {
                player = null
                true
            } else {
                false
            }
        }
        if (shouldRelease) releasePlayer(target)
    }

    private fun release() {
        val active = synchronized(lock) {
            val current = player
            player = null
            current
        } ?: return
        releasePlayer(active)
    }

    private fun releasePlayer(target: MediaPlayer) {
        target.runCatching { stop() }
        target.runCatching { release() }
    }
}
