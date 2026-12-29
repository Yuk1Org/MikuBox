package com.miku.ray.ui.bottomsheet

import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.IndicatorStyle
import com.miku.ray.util.IndicatorStyleAdapter

class IndicatorStyleBottomSheet() : BaseBottomSheetFragment() {

    private var hostContext: Context? = null
    private var onSelected: (() -> Unit)? = null

    constructor(
        context: Context,
        onSelected: () -> Unit,
    ) : this() {
        hostContext = context
        this.onSelected = onSelected
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        return inflater.inflate(R.layout.uwu_layout_bottom_sheet_indicator_style, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val recycler = view.findViewById<RecyclerView>(R.id.recyclerStyle)
        val currentStyleName = MmkvManager.decodeSettingsString(
            AppConfig.PREF_INDICATOR_STYLE,
            IndicatorStyle.STYLE_0.name,
        ) ?: IndicatorStyle.STYLE_0.name
        val selectedStyle = runCatching { IndicatorStyle.valueOf(currentStyleName) }
            .getOrDefault(IndicatorStyle.STYLE_0)

        recycler.layoutManager = LinearLayoutManager(requireContext())
        recycler.adapter = IndicatorStyleAdapter(requireContext(), selectedStyle) { style ->
            MmkvManager.encodeSettings(AppConfig.PREF_INDICATOR_STYLE, style.name)
            onSelected?.invoke()
            dismiss()
        }
    }

    override fun onStart() {
        super.onStart()
        view?.layoutParams = view?.layoutParams?.apply {
            width = ViewGroup.LayoutParams.MATCH_PARENT
            height = ViewGroup.LayoutParams.WRAP_CONTENT
        }
    }

    fun show() {
        val activity = hostContext?.findFragmentActivity() ?: return
        val fragmentManager = activity.supportFragmentManager
        if (fragmentManager.findFragmentByTag(TAG) != null) return
        show(fragmentManager, TAG)
        fragmentManager.executePendingTransactions()
    }

    companion object {
        const val TAG = "IndicatorStyleBottomSheet"
    }
}

private fun Context.findFragmentActivity(): FragmentActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is FragmentActivity) return current
        current = current.baseContext
    }
    return current as? FragmentActivity
}
