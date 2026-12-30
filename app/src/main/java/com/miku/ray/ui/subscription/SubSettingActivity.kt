package com.miku.ray.ui.subscription

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.miku.ray.MikuSubscriptions
import com.miku.ray.R
import com.miku.ray.extension.applyEdgeToEdgeListInsets
import com.miku.ray.ui.base.HelperBaseActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The subscription list: every Clash subscription this app has, with its URL, its
 * schedule and the actions that matter for one.
 *
 * MikuRay's screen manages its own subscription records; here the rows come from
 * [MikuSubscriptions], which is backed by this app's profile store — so the
 * switch, the refresh and the delete all act on the profile the tunnel will
 * actually use. Rows MikuRay shows that a Clash subscription cannot fill (traffic
 * quota and expiry, which the provider reports in response headers) stay hidden
 * rather than showing a placeholder number.
 */
class SubSettingActivity : HelperBaseActivity() {

    private lateinit var recycler: RecyclerView
    private lateinit var emptyState: View
    private lateinit var adapter: SubscriptionAdapter
    private var query: String = ""
    private var reloadJob: Job? = null
    private var reloadSeq: Long = 0L
    private var refreshing: Boolean = false
    private var pendingQrBitmap: android.graphics.Bitmap? = null

    private val saveQrImage = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("image/png"),
    ) { uri ->
        val bitmap = pendingQrBitmap
        pendingQrBitmap = null
        com.miku.ray.util.QrCodeExportDialog.handleSaveResult(this, bitmap, uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sub_setting)

        setupToolbar(
            findViewById<MaterialToolbar>(R.id.toolbar),
            showHomeAsUp = true,
            title = getString(R.string.title_sub_setting),
            subtitle = getString(R.string.subtitle_server_config),
        )

        recycler = findViewById(R.id.recycler_view)
        emptyState = findViewById(R.id.layout_empty_state)
        adapter = SubscriptionAdapter(
            onAutoUpdateChanged = { id, enabled -> setAutoUpdate(id, enabled) },
            onEdit = { id -> openEditor(id) },
            onRemove = { id, name -> confirmRemove(id, name) },
            onShare = { name, url -> share(name, url) },
        )
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter
        recycler.clipToPadding = false
        recycler.applyEdgeToEdgeListInsets()
        reload()
    }

    override fun onResume() {
        super.onResume()
        if (::recycler.isInitialized) reload()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.action_sub_setting, menu)
        menu.add(0, 0x6d01, 0, getString(R.string.mihomo_group_manage_title))
        (menu.findItem(R.id.search_view)?.actionView as? SearchView)?.setOnQueryTextListener(
            object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String?): Boolean = false
                override fun onQueryTextChange(newText: String?): Boolean {
                    this@SubSettingActivity.query = newText.orEmpty().trim()
                    reload()
                    return false
                }
            },
        )
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        0x6d01 -> {
            com.miku.ray.ui.server.ProfileGroupPicker.manage(this) {
                com.miku.ray.handler.SettingsChangeManager.makeSetupGroupTab()

            }
            true
        }
        R.id.add_config -> { openEditor(null); true }
        R.id.sub_update -> { refreshAll(); true }
        else -> super.onOptionsItemSelected(item)
    }

    private fun reload() {
        val requestedQuery = query
        val seq = ++reloadSeq
        reloadJob?.cancel()
        reloadJob = lifecycleScope.launch {
            val all = withContext(Dispatchers.IO) { MikuSubscriptions.list() }
            if (seq != reloadSeq || requestedQuery != query) return@launch
            val visible = if (requestedQuery.isEmpty()) {
                all
            } else {
                all.filter {
                    it.name.contains(requestedQuery, true) || it.url.contains(requestedQuery, true)
                }
            }
            adapter.submit(visible)
            emptyState.isVisible = all.isEmpty()
            recycler.isVisible = all.isNotEmpty()
        }
    }

    private fun openEditor(id: String?) {
        val intent = android.content.Intent(this, SubEditActivity::class.java)
        id?.let { intent.putExtra("subId", it) }
        startActivity(intent)
    }

    /** Off is stored as "no schedule", which is what the updater keys off. */
    private fun setAutoUpdate(id: String, enabled: Boolean) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val current = MikuSubscriptions.list().firstOrNull { it.id == id } ?: return@withContext
                MikuSubscriptions.upsert(
                    id = id,
                    name = current.name,
                    url = current.url,
                    autoUpdate = enabled,
                    intervalMinutes = if (enabled) current.intervalMinutes.coerceAtLeast(DEFAULT_INTERVAL_MINUTES) else 0L,
                    throughProxy = current.throughProxy,
                    updateWhenConnectedOnly = current.updateWhenConnectedOnly,
                )
            }
            reload()
        }
    }

    private fun confirmRemove(id: String, name: String) {
        // F17: keep the shared scrollable delete-confirm layout while showing the
        // subscription's own name as the dialog title when present.
        val binding = com.miku.ray.databinding.DialogDeleteConfirmBinding.inflate(LayoutInflater.from(this))
        binding.dialogIcon.setImageResource(com.miku.ray.remixicon.R.drawable.rmx_system_alert_line)
        binding.dialogTitle.text = name.ifBlank { getString(R.string.del_config_comfirm) }
        binding.dialogMessage.text = getString(R.string.del_config_dialog_comfirm_message)

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(binding.root)
            .setPositiveButton(R.string.del_button_dialog_comfirm) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { MikuSubscriptions.remove(id) }
                    reload()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        com.miku.ray.util.WindowBlurUtils.applyWindowBlur(dialog.window)
        dialog.show()
    }

    private fun share(name: String, url: String) {
        val options = arrayOf(
            getString(R.string.share_qrcode),
            getString(R.string.qr_share_link),
        )
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(name.ifBlank { getString(R.string.share_configuration) })
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        com.miku.ray.util.QrCodeExportDialog.showForResult(
                            activity = this,
                            result = com.miku.ray.handler.AngConfigManager.createQrCodeResult(url, name),
                            onSaveRequested = { bitmap, fileName ->
                                pendingQrBitmap = bitmap
                                saveQrImage.launch(fileName)
                            },
                        )
                    }
                    1 -> {
                        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, url)
                        }
                        runCatching { startActivity(android.content.Intent.createChooser(intent, null)) }
                    }
                }
            }
            .create()
        com.miku.ray.util.WindowBlurUtils.applyWindowBlur(dialog.window)
        dialog.show()
    }

    private fun refreshAll() {
        if (refreshing) return
        refreshing = true
        showLoading()
        lifecycleScope.launch {
            try {
                val ids = withContext(Dispatchers.IO) { MikuSubscriptions.list().map { it.id } }
                if (ids.isEmpty()) return@launch
                val results = withContext(Dispatchers.IO) { ids.map { MikuSubscriptions.refresh(it) } }
                val message = if (results.all { it }) {
                    R.string.title_alerter_success
                } else {
                    R.string.title_alerter_error
                }
                android.widget.Toast.makeText(this@SubSettingActivity, message, android.widget.Toast.LENGTH_SHORT).show()
                reload()
            } finally {
                refreshing = false
                hideLoading()
            }
        }
    }

    /** One subscription per row, in MikuRay's row layout. */
    private class SubscriptionAdapter(
        private val onAutoUpdateChanged: (String, Boolean) -> Unit,
        private val onEdit: (String) -> Unit,
        private val onRemove: (String, String) -> Unit,
        private val onShare: (String, String) -> Unit,
    ) : RecyclerView.Adapter<SubscriptionAdapter.Holder>() {

        private var items: List<MikuSubscriptions.Subscription> = emptyList()

        fun submit(list: List<MikuSubscriptions.Subscription>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_recycler_sub_setting, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            private val name: TextView = view.findViewById(R.id.tv_name)
            private val url: TextView = view.findViewById(R.id.tv_url)
            private val servers: TextView = view.findViewById(R.id.tv_server_count)
            private val updated: TextView = view.findViewById(R.id.tv_last_updated)
            private val autoUpdate: MaterialSwitch = view.findViewById(R.id.chk_enable)

            fun bind(item: MikuSubscriptions.Subscription) {
                val context = itemView.context
                name.text = item.name
                url.text = item.url
                // The row's "servers" slot carries the schedule: a Clash
                // subscription's own count is not known until it is parsed.
                servers.text = if (item.intervalMinutes > 0) "${item.intervalMinutes / 60}h" else ""
                updated.text = if (item.lastUpdatedMillis > 0) {
                    android.text.format.DateFormat.getDateFormat(context).format(item.lastUpdatedMillis)
                } else {
                    ""
                }

                // A Clash subscription has no quota or expiry of its own; those come
                // from provider headers this client does not read yet.
                itemView.findViewById<View>(R.id.tv_subscription_usage)?.isVisible = false
                itemView.findViewById<View>(R.id.tv_subscription_expire)?.isVisible = false

                autoUpdate.setOnCheckedChangeListener(null)
                autoUpdate.isChecked = item.autoUpdate
                autoUpdate.setOnCheckedChangeListener { _, checked -> onAutoUpdateChanged(item.id, checked) }

                itemView.findViewById<View>(R.id.layout_edit).setOnClickListener { onEdit(item.id) }
                itemView.findViewById<View>(R.id.layout_remove).setOnClickListener { onRemove(item.id, item.name) }
                itemView.findViewById<View>(R.id.layout_share).setOnClickListener { onShare(item.name, item.url) }
            }
        }
    }

    private companion object {
        const val DEFAULT_INTERVAL_MINUTES = 24L * 60
    }
}
