package com.miku.ray.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.qmdeve.blurview.widget.BlurView
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import java.lang.ref.WeakReference
import java.util.WeakHashMap

object WindowBlurUtils {

    private const val BLUR_OVERLAY_ID = 2100000000
    const val SYSTEM_BLUR_DIM_AMOUNT = 0.24f

    // Drops a pending pre-show fallback session registered for this same dialog window only;
    // pending sessions for other windows stay alive so pre-show dialog A survives another
    // window B's native-blur takeover. Called when a later applyWindowBlur(window) chooses
    // disabled or native blur, so the stale attach listener cannot activate fallback on show()
    // and override the later mode.
    private fun cancelPendingFallbackSession(window: Window) {
        val dialogDecor = window.decorView
        val pending = synchronized(sessions) {
            val session = sessions[dialogDecor] ?: return
            if (session.everAttached) return
            sessions.remove(dialogDecor)
            session
        }
        dialogDecor.removeOnAttachStateChangeListener(pending.listener)
    }

    // A WeakHashMap key is only weakly reachable, so no field of this value may strongly
    // reference the dialog decor, its window, or the host decor; otherwise an unshown
    // dialog dropped by the caller keeps its decor and listener alive through the map.
    private class BlurSession(
        dialogDecor: View,
        hostDecor: ViewGroup,
        dialogWindow: Window,
        val listener: View.OnAttachStateChangeListener,
    ) {
        val dialogDecorRef = WeakReference(dialogDecor)
        val hostDecorRef = WeakReference(hostDecor)
        val dialogWindowRef = WeakReference(dialogWindow)

        @Volatile
        var active = false

        // Distinguishes a session registered before show() (pending its first attach)
        // from one whose dialog was attached and has since detached, so native-blur
        // takeover does not discard pending attach listeners.
        @Volatile
        var everAttached = false
        var blurRadius = 0f
        var clearedDimFlag = false
        var clearedBlurFlag = false
    }

    private class OverlayState(
        val blurView: BlurView,
    ) {
        val tokens = mutableSetOf<Any>()
    }

    private val sessions = WeakHashMap<View, BlurSession>()
    private val overlays = WeakHashMap<ViewGroup, OverlayState>()

    fun applyWindowBlur(window: Window?) {
        if (window == null) return

        val isBlurEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_ENABLE_BLUR, false)
        if (!isBlurEnabled) {
            cancelPendingFallbackSession(window)
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.attributes?.dimAmount = 0.6f
            return
        }

        try {
            val blurRadius = MmkvManager.decodeSettingsInt(
                AppConfig.PREF_BLUR_RADIUS,
                AppConfig.DEFAULT_BLUR_RADIUS
            ).toFloat()
            if (shouldUseSystemBlur() && tryApplyNativeWindowBlur(window, blurRadius)) {
                cancelPendingFallbackSession(window)
                removeFallbackBlurOverlay(window)
                return
            }

            val activity = window.context.getActivity() ?: return
            val hostDecor = activity.window?.decorView as? ViewGroup ?: return
            val dialogDecor = window.decorView

            val existing = synchronized(sessions) { sessions[dialogDecor] }
            if (existing != null && existing.hostDecorRef.get() === hostDecor) {
                existing.blurRadius = blurRadius
                if (dialogDecor.isAttachedToWindow) {
                    existing.everAttached = true
                    activateSession(existing)
                }
                return
            }

            if (existing != null) {
                deactivateSession(existing)
                existing.dialogDecorRef.get()?.removeOnAttachStateChangeListener(existing.listener)
            }

            lateinit var session: BlurSession
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    // An earlier listener can cancel or replace this session while View
                    // is dispatching the same snapshot of attach listeners.
                    synchronized(sessions) {
                        if (sessions[v] !== session) return
                        session.everAttached = true
                    }
                    activateSession(session)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    detachSession(session)
                }
            }
            session = BlurSession(dialogDecor, hostDecor, window, listener)
            session.blurRadius = blurRadius
            synchronized(sessions) { sessions[dialogDecor] = session }
            dialogDecor.addOnAttachStateChangeListener(listener)

            if (dialogDecor.isAttachedToWindow) {
                // Callers such as BaseActivity.onStart, BaseBottomSheetFragment and
                // ThemeColorDialog apply blur after the dialog is already attached.
                session.everAttached = true
                activateSession(session)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.attributes?.dimAmount = 0.6f
        }
    }

    private fun activateSession(session: BlurSession) {
        if (session.active) return
        try {
            val hostDecor = session.hostDecorRef.get() ?: return
            val dialogDecor = session.dialogDecorRef.get() ?: return
            val state = obtainOverlayState(hostDecor, dialogDecor.context, session.blurRadius)
            synchronized(state) {
                if (!session.active) {
                    state.tokens.add(session)
                    session.active = true
                }
            }
            // The fallback BlurView carries its own scrim. Material dialog themes set
            // backgroundDimEnabled=true, so leaving FLAG_DIM_BEHIND set double-scrims the
            // modal; only clear it once the overlay is actually shown, and remember whether
            // this window owned the flag so removal can put it back. Likewise drop
            // FLAG_BLUR_BEHIND when returning from system blur to fallback, remembering
            // whether this window had it so removal can restore it.
            session.dialogWindowRef.get()?.let { sessionWindow ->
                val flags = sessionWindow.attributes?.flags ?: 0
                session.clearedDimFlag =
                    flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0
                sessionWindow.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                session.clearedBlurFlag =
                    flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND != 0
                sessionWindow.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun deactivateSession(session: BlurSession) {
        if (!session.active) return
        session.active = false
        restoreWindowFlags(session)
        val hostDecor = session.hostDecorRef.get() ?: return
        val state = synchronized(overlays) { overlays[hostDecor] } ?: return
        val shouldRemove: Boolean
        synchronized(state) {
            state.tokens.remove(session)
            shouldRemove = state.tokens.isEmpty()
        }
        if (shouldRemove) {
            synchronized(overlays) {
                if (overlays[hostDecor] === state) overlays.remove(hostDecor)
            }
            hostDecor.removeView(state.blurView)
        }
    }

    private fun restoreWindowFlags(session: BlurSession) {
        val sessionWindow = session.dialogWindowRef.get() ?: return
        if (session.clearedDimFlag) {
            session.clearedDimFlag = false
            sessionWindow.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        if (session.clearedBlurFlag) {
            session.clearedBlurFlag = false
            sessionWindow.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        }
    }

    private fun detachSession(session: BlurSession) {
        deactivateSession(session)
        val dialogDecor = session.dialogDecorRef.get() ?: return
        dialogDecor.removeOnAttachStateChangeListener(session.listener)
        synchronized(sessions) {
            if (sessions[dialogDecor] === session) {
                sessions.remove(dialogDecor)
            }
        }
    }

    private fun obtainOverlayState(
        hostDecor: ViewGroup,
        context: Context,
        blurRadius: Float,
    ): OverlayState {
        synchronized(overlays) {
            val existing = overlays[hostDecor]
            if (existing != null) {
                existing.blurView.setBlurRadius(blurRadius)
                existing.blurView.setBlurRounds(
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_ROUNDS, AppConfig.DEFAULT_BLUR_ROUNDS)
                )
                return existing
            }
            hostDecor.findViewById<View>(BLUR_OVERLAY_ID)?.let(hostDecor::removeView)

            val blurView = BlurView(context, null).apply {
                id = BLUR_OVERLAY_ID
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )

                val blurRounds = MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_ROUNDS, AppConfig.DEFAULT_BLUR_ROUNDS)
                setBlurRadius(blurRadius)
                setBlurRounds(blurRounds)
                setOverlayColor(Color.argb(120, 0, 0, 0))

                isClickable = false
                isFocusable = false
                elevation = 0f
                outlineProvider = null
            }
            hostDecor.addView(blurView)
            val state = OverlayState(blurView)
            overlays[hostDecor] = state
            return state
        }
    }

    fun updateWindowBlur(window: Window?, radius: Float, rounds: Int) {
        if (window == null) return
        if (shouldUseSystemBlur() && tryApplyNativeWindowBlur(window, radius)) {
            removeFallbackBlurOverlay(window)
            return
        }
        try {
            val activity = window.context.getActivity() ?: return
            val decorView = activity.window?.decorView as? ViewGroup ?: return
            val blurView = decorView.findViewById<BlurView>(BLUR_OVERLAY_ID) ?: return

            blurView.setBlurRadius(radius)
            blurView.setBlurRounds(rounds)

            blurView.invalidate()
            decorView.invalidate()

        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun isSystemBlurAvailable(context: Context): Boolean {
        if (!shouldUseSystemBlur() || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return try {
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return false
            windowManager.isCrossWindowBlurEnabled
        } catch (_: Exception) {
            false
        }
    }

    private fun shouldUseSystemBlur(): Boolean =
    MmkvManager.decodeSettingsBool(AppConfig.PREF_USE_SYSTEM_BLUR, false)

    private fun tryApplyNativeWindowBlur(window: Window, radius: Float): Boolean {
        if (!isSystemBlurAvailable(window.context)) return false
        return try {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply {
                blurBehindRadius = radius.toInt().coerceAtLeast(0)
                dimAmount = SYSTEM_BLUR_DIM_AMOUNT
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun removeFallbackBlurOverlay(window: Window) {
        try {
            val decorView = window.context.getActivity()?.window?.decorView as? ViewGroup ?: return
            val state = synchronized(overlays) { overlays.remove(decorView) }
            if (state != null) {
                synchronized(state) {
                    state.tokens.clear()
                    decorView.removeView(state.blurView)
                }
            } else {
                decorView.findViewById<View>(BLUR_OVERLAY_ID)?.let(decorView::removeView)
            }

            // The shared fallback overlay is gone. Every fallback session on this host
            // must lose its active token; otherwise a still-attached dialog keeps
            // active=true and can never re-attach fallback blur on its next applyWindowBlur.
            // Migrate still-attached sessions to native blur when possible, and keep them
            // registered as inactive so a later applyWindowBlur() can reactivate fallback
            // blur if system blur becomes unavailable.
            val blurRadius = MmkvManager.decodeSettingsInt(
                AppConfig.PREF_BLUR_RADIUS,
                AppConfig.DEFAULT_BLUR_RADIUS
            ).toFloat()
            synchronized(sessions) {
                val iterator = sessions.values.iterator()
                while (iterator.hasNext()) {
                    val session = iterator.next()
                    val host = session.hostDecorRef.get()
                    val dialogDecor = session.dialogDecorRef.get()
                    if (host == null || dialogDecor == null) {
                        iterator.remove()
                        continue
                    }
                    if (host !== decorView) continue
                    val attached = dialogDecor.isAttachedToWindow
                    if (attached && !session.everAttached) {
                        // The attach listener has not fired yet (the dialog is being
                        // attached right now); do not discard its pending registration.
                        continue
                    }
                    if (session.active) {
                        session.active = false
                        // Restore the flags the fallback overlay had cleared, then try
                        // to migrate the still-attached dialog to system blur so it is not
                        // left blur-less after the shared overlay disappears. If native
                        // blur cannot be applied, reactivate the fallback overlay instead.
                        restoreWindowFlags(session)
                        val sessionWindow = session.dialogWindowRef.get()
                        if (attached) {
                            if (sessionWindow == null ||
                                !tryApplyNativeWindowBlur(sessionWindow, blurRadius)
                            ) {
                                activateSession(session)
                            }
                        }
                    }
                    if (!attached && session.everAttached) {
                        // Only purge sessions that have already detached; sessions that
                        // called applyWindowBlur() before show() are still pending their
                        // first attach and must keep their listener and registration.
                        dialogDecor.removeOnAttachStateChangeListener(session.listener)
                        iterator.remove()
                    }
                }
            }
        } catch (_: Exception) {
        }
    }
}

tailrec fun Context.getActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.getActivity()
    else -> null
}

fun MaterialAlertDialogBuilder.showBlur(): androidx.appcompat.app.AlertDialog {
    val dialog = this.create()
    WindowBlurUtils.applyWindowBlur(dialog.window)
    dialog.show()
    return dialog
}

fun AlertDialog.Builder.showBlur(): AlertDialog {
    val dialog = this.create()
    WindowBlurUtils.applyWindowBlur(dialog.window)
    dialog.show()
    return dialog
}
