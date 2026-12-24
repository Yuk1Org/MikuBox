package com.miku.ray.ui.server.fields

import android.view.View
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.EditText
import com.google.android.material.textfield.TextInputLayout
import com.miku.ray.R
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.NetworkType
import com.miku.ray.util.Utils

class TransportFields(private val view: View) {

    companion object {
        fun hideSection(view: View) {
            hideFormSection(view.findViewById(R.id.til_network))
        }
    }

    private val networks: Array<out String> = view.resources.getStringArray(R.array.networks)
    private val tcpTypes: Array<out String> = view.resources.getStringArray(R.array.header_type_tcp)
    private val kcpAndQuicTypes: Array<out String> = view.resources.getStringArray(R.array.header_type_kcp_and_quic)
    private val grpcModes: Array<out String> = view.resources.getStringArray(R.array.mode_type_grpc)
    private val xhttpMode: Array<out String> = view.resources.getStringArray(R.array.xhttp_mode)

    private val spNetwork: AutoCompleteTextView? = view.findViewById(R.id.sp_network)
    private val spHeaderType: AutoCompleteTextView? = view.findViewById(R.id.sp_header_type)
    private val tilHeaderType: TextInputLayout? = view.findViewById(R.id.til_header_type)
    private val tilRequestHost: TextInputLayout? = view.findViewById(R.id.til_request_host)
    private val tilPath: TextInputLayout? = view.findViewById(R.id.til_path)
    private val etRequestHost: EditText? = view.findViewById(R.id.et_request_host)
    private val etPath: EditText? = view.findViewById(R.id.et_path)
    private val layoutKcp: View? = view.findViewById(R.id.layout_kcp)
    private val layoutExtra: View? = view.findViewById(R.id.layout_extra)
    private val layoutFm: View? = view.findViewById(R.id.layout_fm)
    private val layoutBrowserDialer: View? = view.findViewById(R.id.layout_browser_dialer)

    init {
        hideUnsupportedControls()
    }

    private fun hideUnsupportedControls() {
        listOf(layoutKcp, layoutExtra, layoutFm, layoutBrowserDialer)
            .forEach { it?.visibility = View.GONE }
    }

    fun setOnNetworkChanged(onChanged: (network: String) -> Unit) {
        spNetwork?.setOnItemClickListener { parent, _, position, _ ->
            onChanged(parent.getItemAtPosition(position).toString())
        }
    }

    private fun transportTypes(network: String?): Array<out String> = when (network) {
        NetworkType.TCP.type -> tcpTypes
        NetworkType.KCP.type -> kcpAndQuicTypes
        NetworkType.GRPC.type -> grpcModes
        NetworkType.XHTTP.type -> xhttpMode
        else -> arrayOf("---")
    }

    fun updateForNetwork(network: String, config: ProfileItem?) {
        val types = transportTypes(network)
        spHeaderType?.isEnabled = types.size > 1

        val adapter = ArrayAdapter(view.context, android.R.layout.simple_dropdown_item_1line, types)
        spHeaderType?.setAdapter(adapter)

        tilHeaderType?.hint = when (network) {
            NetworkType.GRPC.type -> view.context.getString(R.string.server_lab_mode_type)
            NetworkType.XHTTP.type -> view.context.getString(R.string.server_lab_xhttp_mode)
            else -> view.context.getString(R.string.server_lab_head_type)
        }

        val headerTypeStr = when (network) {
            NetworkType.GRPC.type -> config?.mode
            NetworkType.XHTTP.type -> config?.xhttpMode
            else -> config?.headerType
        }.orEmpty()

        val typePos = Utils.arrayFind(types, headerTypeStr)
        val finalTypeIndex = if (typePos >= 0) typePos else 0
        spHeaderType?.setText(if (types.isNotEmpty()) types[finalTypeIndex] else "", false)

        etRequestHost?.text = Utils.getEditable(
            when (network) {
                NetworkType.GRPC.type -> config?.authority
                else -> config?.host
            }.orEmpty()
        )
        etPath?.text = Utils.getEditable(
            when (network) {
                NetworkType.KCP.type -> config?.seed
                NetworkType.GRPC.type -> config?.serviceName
                else -> config?.path
            }.orEmpty()
        )

        tilRequestHost?.hint = view.context.getString(
            when (network) {
                NetworkType.TCP.type -> R.string.server_lab_request_host_http
                NetworkType.WS.type -> R.string.server_lab_request_host_ws
                NetworkType.HTTP_UPGRADE.type -> R.string.server_lab_request_host_httpupgrade
                NetworkType.XHTTP.type -> R.string.server_lab_request_host_xhttp
                NetworkType.H2.type -> R.string.server_lab_request_host_h2
                NetworkType.GRPC.type -> R.string.server_lab_request_host_grpc
                else -> R.string.server_lab_request_host
            }
        )

        tilPath?.hint = view.context.getString(
            when (network) {
                NetworkType.KCP.type -> R.string.server_lab_path_kcp
                NetworkType.WS.type -> R.string.server_lab_path_ws
                NetworkType.HTTP_UPGRADE.type -> R.string.server_lab_path_httpupgrade
                NetworkType.XHTTP.type -> R.string.server_lab_path_xhttp
                NetworkType.H2.type -> R.string.server_lab_path_h2
                NetworkType.GRPC.type -> R.string.server_lab_path_grpc
                else -> R.string.server_lab_path
            }
        )

        hideUnsupportedControls()
    }

    fun bind(config: ProfileItem) {
        val network = Utils.arrayFind(networks, config.network.orEmpty())
        if (network >= 0) {
            spNetwork?.setText(networks[network], false)
            updateForNetwork(networks[network], config)
        } else {
            updateForNetwork("", config)
        }
    }

    fun clear() {
        if (networks.isNotEmpty()) {
            spNetwork?.setText(networks[0], false)
            updateForNetwork(networks[0], null)
        }
    }

    fun save(profileItem: ProfileItem): Boolean {
        val networkPos = Utils.arrayFind(networks, spNetwork?.text.toString())
        if (networkPos < 0) return false

        val types = transportTypes(networks[networkPos])
        val typePos = Utils.arrayFind(types, spHeaderType?.text.toString())
        if (typePos < 0) return false

        val requestHost = etRequestHost?.text?.toString()?.trim() ?: return false
        val path = etPath?.text?.toString()?.trim() ?: return false

        profileItem.network = networks[networkPos]
        profileItem.headerType = types[typePos]
        profileItem.host = requestHost
        profileItem.path = path
        profileItem.seed = path
        profileItem.quicSecurity = requestHost
        profileItem.quicKey = path
        profileItem.mode = types[typePos]
        profileItem.serviceName = path
        profileItem.authority = requestHost
        profileItem.xhttpMode = types[typePos]

        return true
    }
}
