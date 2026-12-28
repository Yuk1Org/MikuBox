package com.mikubox.mihomo.service

import android.app.Activity
import android.content.ActivityNotFoundException
import android.os.Bundle
import android.net.VpnService
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.miku.ray.AppConfig
import com.miku.ray.util.LogUtil
import com.miku.ray.util.MessageUtil

/**
 * Invisible activity that performs the [VpnService.prepare] consent handshake
 * and then starts [MikuVpnService]. It has no UI of its own (translucent theme)
 * and finishes immediately, so it can be triggered from the real UI — or from
 * `adb shell am start` for testing — without disturbing the app's screens.
 */
class VpnRequestActivity : AppCompatActivity() {

    private var consentHandled = false

    private val consent = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        consentHandled = true
        if (result.resultCode == Activity.RESULT_OK) {
            startRequestedMode()
        } else {
            reportStartFailure(message = null)
        }
        finish()
    }

    private fun reportStartFailure(message: String?, error: Throwable? = null) {
        if (message != null) {
            if (error != null) LogUtil.e(message = message, throwable = error)
            else LogUtil.e(message = message)
        }
        if (!MikuVpnService.running) {
            ConnectionStatus.update(this, ConnectionStatus.Phase.DISCONNECTED)
        }
        MessageUtil.sendMsg2UI(this, AppConfig.MSG_STATE_START_FAILURE, "")
    }

    private fun startRequestedMode() {
        // IllegalStateException covers ForegroundServiceStartNotAllowedException on API 31+
        // without referencing API-31-only classes on older releases.
        val accepted = try {
            MikuVpnService.start(this, source = "consent")
        } catch (error: ActivityNotFoundException) {
            reportStartFailure("VPN start request failed after consent", error)
            return
        } catch (error: SecurityException) {
            reportStartFailure("VPN start request failed after consent", error)
            return
        } catch (error: IllegalStateException) {
            reportStartFailure("VPN start request failed after consent", error)
            return
        }
        if (!accepted) {
            reportStartFailure("VPN start request was refused after consent")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val prepare = try {
            VpnService.prepare(this)
        } catch (error: SecurityException) {
            reportStartFailure("VPN consent check failed", error)
            finish()
            return
        } catch (error: IllegalStateException) {
            reportStartFailure("VPN consent check failed", error)
            finish()
            return
        }
        if (prepare != null) {
            // Some TV and locked-down ROMs ship no VPN consent dialog, so the
            // intent resolves to nothing and launching it throws.
            try {
                consent.launch(prepare)
            } catch (error: ActivityNotFoundException) {
                consentHandled = true
                reportStartFailure("Failed to launch VPN consent dialog", error)
                finish()
            } catch (error: SecurityException) {
                consentHandled = true
                reportStartFailure("Failed to launch VPN consent dialog", error)
                finish()
            } catch (error: IllegalStateException) {
                consentHandled = true
                reportStartFailure("Failed to launch VPN consent dialog", error)
                finish()
            }
        } else {
            consentHandled = true
            startRequestedMode()
            finish()
        }
    }

    override fun onDestroy() {
        if (!isChangingConfigurations &&
            !consentHandled &&
            !MikuVpnService.running &&
            ConnectionStatus.phase.value == ConnectionStatus.Phase.CONNECTING
        ) {
            ConnectionStatus.update(this, ConnectionStatus.Phase.DISCONNECTED)
        }
        super.onDestroy()
    }
}
