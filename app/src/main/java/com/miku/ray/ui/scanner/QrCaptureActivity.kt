package com.miku.ray.ui.scanner

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.ImageView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.Result
import com.king.camera.scan.analyze.Analyzer
import com.king.camera.scan.AnalyzeResult
import com.king.camera.scan.CameraScan
import com.king.zxing.BarcodeCameraScanActivity
import com.king.zxing.analyze.QRCodeAnalyzer

class QrCaptureActivity : BarcodeCameraScanActivity() {

    override fun initCameraScan(cameraScan: CameraScan<Result>) {
        super.initCameraScan(cameraScan)
        cameraScan.setPlayBeep(false)
    }

    override fun createAnalyzer(): Analyzer<Result> {
        return QRCodeAnalyzer()
    }

    override fun initUI() {
        super.initUI()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val flashlightId = resources.getIdentifier("ivFlashlight", "id", packageName)
        val flashlight = findViewById<ImageView>(flashlightId)
        val overlay = flashlight?.parent as? android.view.View ?: return
        flashlight?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#99000000"))
            setStroke((resources.displayMetrics.density).toInt().coerceAtLeast(1), Color.parseColor("#66FFFFFF"))
        }
        ViewCompat.setOnApplyWindowInsetsListener(overlay) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(overlay)
    }

    override fun onScanResultCallback(result: AnalyzeResult<Result>) {
        cameraScan.setAnalyzeImage(false)
        val intent = Intent().putExtra(CameraScan.SCAN_RESULT, result.result.text)
        setResult(RESULT_OK, intent)
        finish()
    }
}
