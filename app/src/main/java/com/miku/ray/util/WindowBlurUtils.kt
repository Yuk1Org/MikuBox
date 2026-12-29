package com.miku.ray.util

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.graphics.Color
import android.os.Build
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.qmdeve.blurview.widget.BlurView
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import java.util.concurrent.atomic.AtomicBoolean

object WindowBlurUtils {

    private const val BLUR_OVERLAY_ID = 2100000000
    const val SYSTEM_BLUR_DIM_AMOUNT = 0.24f

    fun applyWindowBlur(window: Window?) {
        applyWindowBlurWithCleanup(window, unwrapDialog(window?.callback))
    }

    fun applyWindowBlurWithCleanup(window: Window?, dialog: Dialog? = null): () -> Unit {
        if (window == null) return {}

        val isBlurEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_ENABLE_BLUR, false)
        if (!isBlurEnabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.attributes?.dimAmount = 0.6f
            return {}
        }

        return try {
            val context = window.context
            val blurRadius = MmkvManager.decodeSettingsInt(
                AppConfig.PREF_BLUR_RADIUS,
                AppConfig.DEFAULT_BLUR_RADIUS
            ).toFloat()
            if (shouldUseSystemBlur() && tryApplyNativeWindowBlur(window, blurRadius)) {
                removeFallbackBlurOverlay(window)
                return {}
            }

            val activity = context.getActivity() ?: return {}
            val decorView = activity.window?.decorView as? ViewGroup ?: return {}

            decorView.findViewById<View>(BLUR_OVERLAY_ID)?.let {
                decorView.removeView(it)
            }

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

            decorView.addView(blurView)
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)

            val dialogDecor = window.decorView
            var attachListener: View.OnAttachStateChangeListener? = null
            val removed = AtomicBoolean(false)
            val removeOverlay: () -> Unit = {
                if (removed.compareAndSet(false, true)) {
                    decorView.removeView(blurView)
                    attachListener?.let { listener ->
                        dialogDecor.removeOnAttachStateChangeListener(listener)
                        attachListener = null
                    }
                }
            }

            attachListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) {
                    removeOverlay()
                }
            }
            dialogDecor.addOnAttachStateChangeListener(attachListener)

            val targetDialog = dialog ?: unwrapDialog(window.callback)
            if (targetDialog != null) {
                attachDismissCleanup(targetDialog, removeOverlay)
                decorView.post {
                    if (!targetDialog.isShowing) {
                        removeOverlay()
                    }
                }
            } else {
                decorView.post {
                    if (!dialogDecor.isAttachedToWindow) {
                        removeOverlay()
                    }
                }
            }
            removeOverlay
        } catch (e: Exception) {
            e.printStackTrace()
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.attributes?.dimAmount = 0.6f
            {}
        }
    }

    private fun unwrapDialog(callback: Window.Callback?): Dialog? {
        var current: Any? = callback
        var hops = 0
        while (current != null && hops++ < 8) {
            if (current is Dialog) return current
            val next = runCatching {
                current.javaClass.getMethod("getWrapped").invoke(current)
            }.getOrNull()
            if (next == null || next === current) break
            current = next
        }
        return null
    }

    private fun attachDismissCleanup(dialog: Dialog, removeOverlay: () -> Unit) {
        try {
            val field = Dialog::class.java.getDeclaredField("mDismissMessage")
            field.isAccessible = true
            val existingMsg = field.get(dialog) as? Message
            val existingListener = existingMsg?.obj as? DialogInterface.OnDismissListener
            if (existingMsg != null && existingListener == null) {
                return
            }
            dialog.setOnDismissListener { d ->
                removeOverlay()
                existingListener?.onDismiss(d)
            }
        } catch (_: Throwable) {
            dialog.setOnDismissListener {
                removeOverlay()
            }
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
            decorView.findViewById<View>(BLUR_OVERLAY_ID)?.let(decorView::removeView)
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
    val removeOverlay = WindowBlurUtils.applyWindowBlurWithCleanup(dialog.window, dialog)
    try {
        dialog.show()
    } catch (t: Throwable) {
        removeOverlay()
        throw t
    }
    return dialog
}

fun AlertDialog.Builder.showBlur(): AlertDialog {
    val dialog = this.create()
    val removeOverlay = WindowBlurUtils.applyWindowBlurWithCleanup(dialog.window, dialog)
    try {
        dialog.show()
    } catch (t: Throwable) {
        removeOverlay()
        throw t
    }
    return dialog
}
