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
import com.miku.ray.R
import com.miku.ray.util.FontPickerAdapter

class FontPickerBottomSheet() : BaseBottomSheetFragment() {

    private var hostContext: Context? = null
    private var selectedValue: String = DEFAULT_FONT
    private var onSelected: ((value: String, label: String) -> Unit)? = null

    constructor(
        context: Context,
        selectedValue: String,
        onSelected: (value: String, label: String) -> Unit,
    ) : this() {
        hostContext = context
        this.selectedValue = selectedValue
        this.onSelected = onSelected
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedValue = arguments?.getString(ARG_SELECTED_VALUE) ?: selectedValue
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        return inflater.inflate(R.layout.uwu_layout_bottom_sheet_font_picker, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val recycler = view.findViewById<RecyclerView>(R.id.recyclerFont)
        val values = resources.getStringArray(R.array.app_font_values)
        val labels = resources.getStringArray(R.array.app_font_entries)

        recycler.layoutManager = LinearLayoutManager(requireContext())
        recycler.adapter = FontPickerAdapter(requireContext(), values, labels, selectedValue) { value, label ->
            onSelected?.invoke(value, label)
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
        if (arguments == null) {
            arguments = Bundle().apply {
                putString(ARG_SELECTED_VALUE, selectedValue)
            }
        }
        val fragmentManager = activity.supportFragmentManager
        if (fragmentManager.findFragmentByTag(TAG) != null) return
        show(fragmentManager, TAG)
        fragmentManager.executePendingTransactions()
    }

    companion object {
        const val TAG = "FontPickerBottomSheet"
        private const val ARG_SELECTED_VALUE = "selected_font"
        private const val DEFAULT_FONT = "default"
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
