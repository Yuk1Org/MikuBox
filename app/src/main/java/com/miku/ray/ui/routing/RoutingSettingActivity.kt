package com.miku.ray.ui.routing

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textview.MaterialTextView
import com.miku.ray.MikuProfiles
import com.miku.ray.MikuCoreBridge
import com.miku.ray.R
import com.miku.ray.extension.applyEdgeToEdgeListInsets
import com.miku.ray.ui.base.BaseActivity
import com.miku.ray.ui.server.ConfigDocument

/** File switches own policy switches; original YAML and rule order are retained. */
class RoutingSettingActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_routing_setting)
        setupToolbar(
            findViewById<MaterialToolbar>(R.id.toolbar),
            showHomeAsUp = true,
            title = getString(R.string.mihomo_routing_title),
        )
        findViewById<View>(R.id.routing_scroll_content).applyEdgeToEdgeListInsets()
        findViewById<MaterialButton>(R.id.routing_apply_now).setOnClickListener {
            // CONNECTING counts as live: the bridge queues the reload and the
            // service replays it once the tunnel is up, exactly like the
            // settings pages that consume SettingsChangeManager.
            val message = if (!MikuCoreBridge.isRunning() && !MikuCoreBridge.isConnecting()) getString(R.string.mihomo_routing_saved_next_connect)
                else if (MikuCoreBridge.restart()) getString(R.string.mihomo_routing_reconnecting)
                else getString(R.string.mihomo_routing_reconnect_failed)
            Toast.makeText(this@RoutingSettingActivity, message, Toast.LENGTH_SHORT).show()
        }
        val content = findViewById<LinearLayout>(R.id.routing_profile_container)
        val store = MikuProfiles.impl ?: return
        lifecycleScope.launch {
            val parsed = withContext(Dispatchers.IO) {
                store.list().map { profile -> profile to runCatching { ConfigDocument.rules(ConfigDocument.parse(profile.config)) } }
            }
            if (parsed.isEmpty()) content.addView(MaterialTextView(this@RoutingSettingActivity).apply {
                text = getString(R.string.mihomo_routing_empty)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            })
            parsed.forEach { (profile, rules) ->
                val card = profileCard()
                val cardContent = LinearLayout(this@RoutingSettingActivity).apply {
                    orientation = LinearLayout.VERTICAL
                }
                val section = LinearLayout(this@RoutingSettingActivity).apply { orientation = LinearLayout.VERTICAL }
                val fileSwitch = MaterialSwitch(this@RoutingSettingActivity).apply {
                    text = profile.name
                    isChecked = store.routingEnabled(profile.id)
                    minimumHeight = dp(48)
                }
                cardContent.addView(fileSwitch)
                cardContent.addView(profileDivider())
                cardContent.addView(section)
                card.addView(cardContent)
                content.addView(card)
                rules.onSuccess { entries ->
                    val disabled = store.disabledPolicies(profile.id)
                    entries.groupBy(ConfigDocument::policy).forEach { (policy, matching) ->
                        section.addView(MaterialSwitch(this@RoutingSettingActivity).apply {
                            // The count is a plurals so word order survives
                            // translation (Russian needs a different form).
                            text = "$policy · " + resources.getQuantityString(
                                R.plurals.mihomo_routing_rule_count, matching.size, matching.size,
                            )
                            setPaddingRelative(dp(24), 0, 0, 0)
                            minimumHeight = dp(48)
                            isChecked = policy !in disabled
                            isEnabled = fileSwitch.isChecked
                            setOnCheckedChangeListener { _, checked -> store.setPolicyEnabled(profile.id, policy, checked) }
                        })
                    }
                    if (entries.isEmpty()) section.addView(MaterialTextView(this@RoutingSettingActivity).apply {
                        text = getString(R.string.mihomo_routing_no_rules)
                        setPaddingRelative(dp(8), dp(8), dp(8), dp(4))
                    })
                }.onFailure { error ->
                    fileSwitch.isEnabled = false
                    section.addView(MaterialTextView(this@RoutingSettingActivity).apply {
                        text = getString(R.string.mihomo_routing_parse_failed, error.message.orEmpty())
                        setPaddingRelative(dp(8), dp(8), dp(8), dp(4))
                    })
                }
                fileSwitch.setOnCheckedChangeListener { _, checked ->
                    store.setRoutingEnabled(profile.id, checked)
                    for (index in 0 until section.childCount) section.getChildAt(index).isEnabled = checked
                }
            }
        }
    }

    private fun profileCard(): MaterialCardView =
        MaterialCardView(this).apply {
            radius = dp(18).toFloat()
            strokeWidth = 0
            cardElevation = 0f
            setCardBackgroundColor(MaterialColors.getColor(this, R.attr.colorCard))
            setContentPadding(dp(16), dp(16), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
        }

    private fun profileDivider(): View =
        View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1),
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
            setBackgroundColor(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant),
            )
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
