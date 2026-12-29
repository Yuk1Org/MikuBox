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
import java.util.WeakHashMap

object WindowBlurUtils {

    private const val BLUR_OVERLAY_ID = 2100000000
    const val SYSTEM_BLUR_DIM_AMOUNT = 0.24f

    private class BlurSession(
        val dialogDecor: View,
        val hostDecor: ViewGroup,
        val listener: View.OnAttachStateChangeListener,
    ) {
        var active = false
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
                removeFallbackBlurOverlay(window)
                return
            }

            val activity = window.context.getActivity() ?: return
            val hostDecor = activity.window?.decorView as? ViewGroup ?: return
            val dialogDecor = window.decorView

            val existing = synchronized(sessions) { sessions[dialogDecor] }
            if (existing != null && existing.hostDecor === hostDecor) {
                if (dialogDecor.isAttachedToWindow) {
                    activateSession(existing, blurRadius)
                }
                return
            }

            if (existing != null) {
                deactivateSession(existing)
                dialogDecor.removeOnAttachStateChangeListener(existing.listener)
            }

            lateinit var session: BlurSession
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    activateSession(session, blurRadius)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    detachSession(session)
                }
            }
            session = BlurSession(dialogDecor, hostDecor, listener)
            synchronized(sessions) { sessions[dialogDecor] = session }
            dialogDecor.addOnAttachStateChangeListener(listener)

            if (dialogDecor.isAttachedToWindow) {
                activateSession(session, blurRadius)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.attributes?.dimAmount = 0.6f
        }
    }

    private fun activateSession(session: BlurSession, blurRadius: Float) {
        if (session.active) return
        try {
            val hostDecor = session.hostDecor
            val state = obtainOverlayState(hostDecor, session.dialogDecor.context, blurRadius)
            synchronized(state) {
                if (!session.active) {
                    state.tokens.add(session)
                    session.active = true
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun deactivateSession(session: BlurSession) {
        if (!session.active) return
        session.active = false
        val hostDecor = session.hostDecor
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

    private fun detachSession(session: BlurSession) {
        deactivateSession(session)
        session.dialogDecor.removeOnAttachStateChangeListener(session.listener)
        synchronized(sessions) {
            if (sessions[session.dialogDecor] === session) {
                sessions.remove(session.dialogDecor)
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
