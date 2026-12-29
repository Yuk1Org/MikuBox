package com.miku.ray.util

import android.content.Context
import android.content.DialogInterface
import android.content.res.Configuration
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.util.TypedValue
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miku.ray.R
import com.miku.ray.databinding.DialogUrlTestProgressBinding
import com.miku.ray.databinding.ItemUrlTestResultBinding
import com.miku.ray.dto.TestProgressInfo
import com.miku.ray.extension.vibrateOnError
import com.miku.ray.handler.MmkvManager

class TestProgressDialogController(
    private val context: Context,
    private val mode: Mode,
    private val onCancel: () -> Unit
) {
    enum class Mode { URL_TEST, COUNTRY_CODE }

    private var dialog: AlertDialog? = null
    private var binding: DialogUrlTestProgressBinding? = null
    private val adapter = ResultAdapter()

    val isShowing: Boolean
    get() = dialog?.isShowing == true

    fun show(total: Int, @StringRes titleResId: Int = defaultTitleResId()) {
        if (isShowing) {
            val b = binding ?: return
            adapter.clear()
            b.tvTitle.setText(titleResId)
            b.progressIndicator.visibility = View.VISIBLE
            b.progressIndicator.isIndeterminate = true
            b.tvCounter.text = context.getString(R.string.test_progress_counter, 0, total)
            dialog?.getButton(DialogInterface.BUTTON_NEGATIVE)?.visibility = View.VISIBLE
            dialog?.getButton(DialogInterface.BUTTON_POSITIVE)?.setText(R.string.action_minimize)
            capResultListHeight()
            return
        }

        val b = DialogUrlTestProgressBinding.inflate(LayoutInflater.from(context))
        binding = b
        b.tvTitle.setText(titleResId)
        b.tvCounter.text = context.getString(R.string.test_progress_counter, 0, total)
        b.progressIndicator.isIndeterminate = true
        b.listView.layoutManager = LinearLayoutManager(context)
        b.listView.adapter = adapter
        adapter.clear()

        val d = MaterialAlertDialogBuilder(context)
        .setView(b.root)
        .setCancelable(false)
        .setNegativeButton(android.R.string.cancel) { _, _ ->
            onCancel()
        }

        .setPositiveButton(R.string.action_minimize) { dialogInterface, _ ->
            dialogInterface.dismiss()
        }
        .create()

        WindowBlurUtils.applyWindowBlur(d.window)

        d.setOnDismissListener {
            dialog = null
            binding = null
        }
        d.show()
        dialog = d
        capResultListHeight()

        d.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
            d.dismiss()
        }
    }

    fun update(info: TestProgressInfo) {

        val b = binding ?: return
        val d = dialog ?: return
        if (!d.isShowing) return

        if (info.guid.isNotEmpty()) {
            val profile = MmkvManager.decodeServerConfig(info.guid)
            val rowContent = rowContentFor(info)
            adapter.append(
                ResultRow(
                    remarks = profile?.remarks.orEmpty(),
                    protocol = profile?.configType?.name.orEmpty(),
                    resultText = rowContent.text,
                    resultColor = rowContent.color
                )
            )
            b.listView.post {
                if (adapter.itemCount > 0) {
                    b.listView.smoothScrollToPosition(adapter.itemCount - 1)
                }
            }
        }
        capResultListHeight()

        if (b.progressIndicator.isIndeterminate) {
            b.progressIndicator.isIndeterminate = false
        }
        if (info.total > 0) {
            val pct = ((info.current.toFloat() / info.total.toFloat()) * 100f)
            .toInt()
            .coerceIn(0, 100)
            b.progressIndicator.setProgressCompat(pct, true)
        }
        b.tvCounter.text = context.getString(R.string.test_progress_counter, info.current, info.total)

        b.root.postInvalidate()
    }

    fun finish() {
        val b = binding ?: return
        b.progressIndicator.isIndeterminate = false
        b.progressIndicator.setProgressCompat(100, true)
        b.progressIndicator.visibility = View.GONE

        dialog?.getButton(DialogInterface.BUTTON_NEGATIVE)?.visibility = View.GONE
        dialog?.getButton(DialogInterface.BUTTON_POSITIVE)?.setText(android.R.string.ok)
        capResultListHeight()
    }

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
        binding = null
        adapter.clear()
    }

    private fun defaultTitleResId() = when (mode) {
        Mode.URL_TEST -> R.string.title_real_ping_all_server
        Mode.COUNTRY_CODE -> R.string.title_country_code_all_server
    }

    private data class RowContent(val text: String, val color: Int)

    private fun rowContentFor(info: TestProgressInfo): RowContent = when (mode) {
        Mode.URL_TEST -> {
            if (info.delayMillis > 0L) {
                RowContent(context.getString(R.string.test_progress_ping_ms, info.delayMillis), successColor())
            } else {
                context.vibrateOnError()
                RowContent(context.getString(R.string.connection_test_fail), failureColor())
            }
        }
        Mode.COUNTRY_CODE -> {
            val code = MmkvManager.decodeServerAffiliationInfo(info.guid)?.countryCode
            ?.trim()?.uppercase()?.takeIf { it.length == 2 }
            if (code == null) {
                context.vibrateOnError()
                RowContent(context.getString(R.string.connection_test_fail), failureColor())
            } else {
                val text = listOf(Utils.countryCodeToFlag(code), code)
                .filterNotNull()
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { context.getString(R.string.connection_test_fail) }
                RowContent(text, successColor())
            }
        }
    }

    private fun successColor(): Int {
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        return if (night) Color.parseColor("#3DDC97") else Color.parseColor("#007A50")
    }

    private fun failureColor(): Int {
        val typedValue = TypedValue()
        val resolved = context.theme.resolveAttribute(androidx.appcompat.R.attr.colorError, typedValue, true)
        if (!resolved) return Color.parseColor("#BA1A1A")
        return if (typedValue.resourceId != 0) {
            ContextCompat.getColor(context, typedValue.resourceId)
        } else {
            typedValue.data
        }
    }

    private fun capResultListHeight() {
        val list = binding?.listView ?: return
        val applyCap = {
            val metrics = context.resources.displayMetrics
            val density = metrics.density
            val screenHeight = metrics.heightPixels.coerceAtLeast(1)
            val reservedChrome = (176 * density).toInt()
            val minCap = (96 * density).toInt()
            val maxHeight = (screenHeight - reservedChrome)
                .coerceAtLeast(minCap)
                .coerceAtMost((screenHeight * 0.52f).toInt().coerceAtLeast(minCap))

            val width = when {
                list.width > 0 -> list.width
                list.measuredWidth > 0 -> list.measuredWidth
                else -> (metrics.widthPixels * 0.82f).toInt().coerceAtLeast(1)
            }
            list.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val contentHeight = when {
                adapter.itemCount == 0 -> 0
                list.measuredHeight > 0 -> list.measuredHeight
                else -> adapter.itemCount * (88 * density).toInt()
            }
            val targetHeight = if (adapter.itemCount == 0 || contentHeight <= maxHeight) {
                ViewGroup.LayoutParams.WRAP_CONTENT
            } else {
                maxHeight
            }
            val params = list.layoutParams ?: ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                targetHeight,
            )
            if (params.height != targetHeight) {
                params.height = targetHeight
                list.layoutParams = params
            }
        }
        applyCap()
        list.post(applyCap)
    }

    private data class ResultRow(
        val remarks: String,
        val protocol: String,
        val resultText: String,
        val resultColor: Int
    )

    private inner class ResultAdapter : RecyclerView.Adapter<ResultAdapter.RowHolder>() {
        private val rows = mutableListOf<ResultRow>()

        fun append(row: ResultRow) {
            rows.add(row)
            notifyItemInserted(rows.size - 1)
        }

        fun clear() {
            val size = rows.size
            if (size > 0) {
                rows.clear()
                notifyItemRangeRemoved(0, size)
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
            return RowHolder(ItemUrlTestResultBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: RowHolder, position: Int) = holder.bind(rows[position])
        override fun getItemCount() = rows.size

        inner class RowHolder(private val b: ItemUrlTestResultBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(row: ResultRow) {
                b.tvServerName.text = row.remarks
                b.tvProtocol.text = row.protocol
                b.tvPingResult.text = row.resultText
                b.tvPingResult.setTextColor(row.resultColor)
            }
        }
    }
}
