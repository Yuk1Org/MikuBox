package com.miku.ray.ui.bottomsheet

import android.content.DialogInterface
import android.graphics.Bitmap
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.miku.ray.R
import com.miku.ray.util.QrCodeExportDialog
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class QrCodeExportBottomSheet : BaseBottomSheetFragment() {

    private var requestToken: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestToken = arguments?.getString(ARG_TOKEN).orEmpty()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        return inflater.inflate(R.layout.uwu_bottom_sheet_qr_export, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val request = QrCodeExportRequests.get(requestToken)
        val host = request?.activity?.get()
        val current = activity as? AppCompatActivity
        if (request == null || host == null || current == null || host !== current ||
            host.isFinishing || host.isDestroyed
        ) {
            QrCodeExportRequests.release(requestToken)
            dismissAllowingStateLoss()
            return
        }

        val nameView = view.findViewById<TextView>(R.id.tv_qr_name)
        val displayName = request.name.trim()
        if (displayName.isEmpty()) {
            nameView.visibility = View.GONE
        } else {
            nameView.visibility = View.VISIBLE
            nameView.text = displayName
        }

        view.findViewById<ImageView>(R.id.iv_qcode).apply {
            setImageBitmap(request.bitmap)
            contentDescription = getString(R.string.qr_code_description)
        }

        view.findViewById<View>(R.id.qr_save_image).setOnClickListener {
            val fileName = QrCodeExportDialog.suggestedFileName(request.name)
            request.onSaveRequested(request.bitmap, fileName)
            dismiss()
        }
        view.findViewById<View>(R.id.qr_share_image).setOnClickListener {
            QrCodeExportDialog.shareImage(current, request.bitmap, request.name)
            dismiss()
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        releaseIfNotChangingConfigurations()
    }

    override fun onDestroy() {
        releaseIfNotChangingConfigurations()
        super.onDestroy()
    }

    private fun releaseIfNotChangingConfigurations() {
        if (activity?.isChangingConfigurations == true) return
        QrCodeExportRequests.release(requestToken)
    }

    companion object {
        const val TAG = "QrCodeExportBottomSheet"
        private const val ARG_TOKEN = "arg_qr_export_token"

        fun newInstance(token: String): QrCodeExportBottomSheet {
            return QrCodeExportBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_TOKEN, token)
                }
            }
        }
    }
}

internal object QrCodeExportRequests {
    data class Request(
        val bitmap: Bitmap,
        val name: String,
        val activity: WeakReference<AppCompatActivity>,
        val onSaveRequested: (Bitmap, String) -> Unit,
    )

    private val requests = ConcurrentHashMap<String, Request>()

    fun register(
        activity: AppCompatActivity,
        bitmap: Bitmap,
        name: String,
        onSaveRequested: (Bitmap, String) -> Unit,
    ): String {
        val token = UUID.randomUUID().toString()
        requests[token] = Request(
            bitmap = bitmap,
            name = name,
            activity = WeakReference(activity),
            onSaveRequested = onSaveRequested,
        )
        return token
    }

    fun get(token: String): Request? = requests[token]

    fun release(token: String) {
        if (token.isNotEmpty()) {
            requests.remove(token)
        }
    }

    fun pendingCount(): Int = requests.size
}
