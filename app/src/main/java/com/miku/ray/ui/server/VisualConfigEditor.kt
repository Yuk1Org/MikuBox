package com.miku.ray.ui.server

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.widget.PopupMenu
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import androidx.core.view.ViewCompat
import com.miku.ray.R
import com.miku.ray.util.showBlur
import androidx.appcompat.app.AlertDialog

/** Section cards and editable preference rows over the complete YAML document. */
class VisualConfigEditor(context: Context, private val changed: (String) -> Unit) : LinearLayout(context) {
    private var document = linkedMapOf<String, Any?>()
    private val path = mutableListOf<Any>()
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun color(attr: Int) = MaterialColors.getColor(this, attr)
    private fun text(id: Int) = context.getString(id)
    init { orientation = VERTICAL }

    fun load(text: String) {
        document = LinkedHashMap(ConfigDocument.parse(text))
        path.clear()
        render()
    }

    private fun current(): Any? {
        var value: Any? = document
        path.forEach { key -> value = if (key is Int) (value as List<*>)[key] else (value as Map<*, *>)[key] }
        return value
    }

    @Suppress("UNCHECKED_CAST")
    private fun cloneIfAliasedAlongPath(): Any? {
        val refCounts = java.util.IdentityHashMap<Any, Int>()
        val visited = java.util.IdentityHashMap<Any, Boolean>()
        fun countRefs(node: Any?) {
            if (node !is Map<*, *> && node !is List<*>) return
            refCounts[node] = (refCounts[node] ?: 0) + 1
            if (visited.put(node, true) != null) return
            when (node) {
                is Map<*, *> -> node.values.forEach(::countRefs)
                is List<*> -> node.forEach(::countRefs)
            }
        }
        countRefs(document)

        var parent: Any = document
        var currentNode: Any? = document
        var ancestorCloned = false
        for (segment in path) {
            val child = when (segment) {
                is Int -> (currentNode as List<*>)[segment]
                else -> (currentNode as Map<*, *>)[segment]
            }
            if ((child is Map<*, *> || child is List<*>) && (ancestorCloned || (refCounts[child] ?: 0) > 1)) {
                val copy: Any = when (child) {
                    is Map<*, *> -> LinkedHashMap<Any?, Any?>(child)
                    else -> ArrayList<Any?>(child as List<*>)
                }
                when (segment) {
                    is Int -> (parent as MutableList<Any?>)[segment] = copy
                    else -> (parent as MutableMap<Any?, Any?>)[segment] = copy
                }
                ancestorCloned = true
                currentNode = copy
            } else {
                currentNode = child
            }
            parent = currentNode ?: return null
        }
        return currentNode
    }

    @Suppress("UNCHECKED_CAST")
    private fun set(key: Any, value: Any?) {
        when (val parent = cloneIfAliasedAlongPath()) {
            is MutableMap<*, *> -> (parent as MutableMap<String, Any?>)[key as String] = value
            is MutableList<*> -> (parent as MutableList<Any?>)[key as Int] = value
        }
        changed(ConfigDocument.dump(document))
        render()
    }

    private fun label(value: String, title: Boolean = false) = MaterialTextView(context).apply {
        text = value
        setTextAppearance(if (title) com.google.android.material.R.style.TextAppearance_Material3_TitleMedium else com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        setTextColor(color(if (title) com.google.android.material.R.attr.colorOnSurface else com.google.android.material.R.attr.colorOnSurfaceVariant))
        maxLines = if (title) 1 else 2
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun section(title: String, entries: List<Pair<Any, Any?>>) {
        addView(label(title, true).apply {
            setTextColor(color(R.attr.colorPrimary))
            setPadding(dp(8), dp(16), dp(8), dp(12))
            // N12: programmatic section titles must still be headings, so
            // screen-reader users can jump between General/Configuration/etc.
            ViewCompat.setAccessibilityHeading(this, true)
        })
        val rows = LinearLayout(context).apply { orientation = VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        val card = MaterialCardView(context).apply {
            radius = dp(24).toFloat(); cardElevation = 0f; strokeWidth = 0
            setCardBackgroundColor(color(R.attr.colorCard))
            addView(rows, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (entries.isEmpty()) rows.addView(label(text(R.string.profile_editor_empty)).apply { setPadding(dp(20), dp(20), dp(20), dp(20)) })
        entries.forEach { (key, value) -> rows.addView(row(key, value)) }
    }

    private fun row(key: Any, value: Any?): View {
        val nested = value is Map<*, *> || value is List<*>
        val title = when {
            key is String -> labelFor(key)
            value is Map<*, *> -> value["name"]?.toString() ?: context.getString(R.string.profile_editor_item, (key as Int) + 1)
            path.lastOrNull() == "rules" -> value.toString().substringBefore(',')
            else -> value?.toString() ?: "null"
        }
        val summary = when {
            value is Map<*, *> -> listOfNotNull(value["type"], value["server"]).joinToString(" · ").ifBlank { context.resources.getQuantityString(R.plurals.profile_editor_fields, value.size, value.size) }
            value is List<*> -> context.resources.getQuantityString(R.plurals.profile_editor_items, value.size, value.size)
            path.lastOrNull() == "rules" -> value.toString().substringAfter(',')
            value is Boolean -> if (value) text(R.string.profile_editor_enabled) else text(R.string.profile_editor_disabled)
            key is String -> value?.toString() ?: "null"
            else -> context.getString(R.string.profile_editor_item, (key as Int) + 1)
        }
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(76)
            setPadding(dp(16), dp(8), dp(8), dp(8))
            val leadingIcon = ImageView(context).apply {
                setImageResource(iconFor(key.toString()))
                imageTintList = ColorStateList.valueOf(color(com.google.android.material.R.attr.colorOnPrimaryContainer))
                background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(color(com.google.android.material.R.attr.colorPrimaryContainer)) }
                setPadding(dp(10), dp(10), dp(10), dp(10))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            addView(leadingIcon, LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(14) })
            val copy = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(label(title, true))
                addView(label(summary).apply { setPadding(0, dp(3), 0, 0) })
            }
            addView(copy, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val action = { if (nested) { path.add(key); render() } else edit(key, value) }
            if (value is Boolean) {
                addView(MaterialSwitch(context).apply {
                    contentDescription = title
                    isChecked = value
                    setOnCheckedChangeListener { _, checked -> set(key, checked) }
                })
            } else {
                copy.isClickable = true
                copy.isFocusable = true
                copy.contentDescription = "$title, $summary"
                copy.setOnClickListener { action() }
                leadingIcon.setOnClickListener { action() }
                addView(ImageView(context).apply {
                    setImageResource(if (nested) R.drawable.rmx_arrows_arrow_right_s_line else R.drawable.rmx_edit_line)
                    imageTintList = ColorStateList.valueOf(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
                    // N29: this icon is itself clickable, so instead of hiding
                    // it from the tree it now carries a spoken edit action and
                    // a generated id, so audits can target it too.
                    id = View.generateViewId()
                    contentDescription = context.getString(R.string.profile_editor_edit_row, title)
                    setOnClickListener { action() }
                }, LayoutParams(dp(24), dp(24)))
            }
            addView(MaterialButton(context, null, R.attr.borderlessButtonStyle).apply {
                icon = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, R.drawable.rmx_more_2_line)
                iconTint = ColorStateList.valueOf(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
                iconPadding = 0; iconSize = dp(20)
                minWidth = 0; minimumWidth = 0; setPadding(dp(14), 0, dp(14), 0)
                contentDescription = context.getString(R.string.profile_editor_actions, title)
                setOnClickListener { showActions(this, key) }
            }, LayoutParams(dp(48), dp(48)))
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun showActions(anchor: View, key: Any) {
        val parent = current()
        PopupMenu(context, anchor).apply {
            if (parent is List<*>) {
                menu.add(0, 1, 0, R.string.profile_editor_move_up).isEnabled = (key as Int) > 0
                menu.add(0, 2, 1, R.string.profile_editor_move_down).isEnabled = key < parent.lastIndex
            }
            menu.add(0, 3, 2, R.string.profile_editor_remove)
            setOnMenuItemClickListener { item ->
                val targetParent = cloneIfAliasedAlongPath()
                if (targetParent is MutableList<*>) {
                    val list = targetParent as MutableList<Any?>
                    when (item.itemId) {
                        1 -> java.util.Collections.swap(list, key as Int, key - 1)
                        2 -> java.util.Collections.swap(list, key as Int, key + 1)
                        3 -> list.removeAt(key as Int)
                    }
                } else (targetParent as? MutableMap<*, *>)?.remove(key)
                changed(ConfigDocument.dump(document)); render(); true
            }
            show()
        }
    }

    private fun render() {
        removeAllViews()
        if (path.isNotEmpty()) {
            addView(MaterialButton(context, null, R.attr.borderlessButtonStyle).apply {
                text = path.joinToString(" / ") { if (it is Int) "${it + 1}" else labelFor(it.toString()) }
                icon = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, R.drawable.rmx_arrows_arrow_left_s_line)
                contentDescription = context.getString(R.string.profile_editor_back, text)
                isAllCaps = false; gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setOnClickListener { path.removeAt(path.lastIndex); render() }
            }, LayoutParams(LayoutParams.MATCH_PARENT, dp(52)))
        }
        val current = current()
        val entries: List<Pair<Any, Any?>> = when (current) {
            is Map<*, *> -> current.entries.map { it.key!! to it.value }
            is List<*> -> current.mapIndexed { index, value -> index to value }
            else -> emptyList()
        }
        if (path.isEmpty()) {
            val basic = entries.filter { it.second !is Map<*, *> && it.second !is List<*> }
            val sections = entries - basic.toSet()
            if (basic.isNotEmpty()) section(text(R.string.profile_editor_general), basic)
            section(text(R.string.profile_editor_sections), sections)
        } else section((current as? Map<*, *>)?.get("name")?.toString()
            ?: if (path.last() is Int) context.getString(R.string.profile_editor_item, (path.last() as Int) + 1)
            else labelFor(path.last().toString()), entries)
        addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = context.getString(if (current is List<*>) R.string.profile_editor_add_item else R.string.profile_editor_add_field)
            icon = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, R.drawable.rmx_system_add_line)
            isAllCaps = false
            setOnClickListener { addEntry() }
        }, LayoutParams(LayoutParams.MATCH_PARENT, dp(56)).apply { topMargin = dp(16) })
        if (path.isEmpty()) addView(label(text(R.string.profile_visual_summary)).apply { setPadding(dp(8), dp(12), dp(8), dp(16)); maxLines = 5 })
    }

    private fun iconFor(key: String): Int = when (key) {
        "proxies", "proxy-providers" -> R.drawable.rmx_device_server_line
        "proxy-groups" -> R.drawable.rmx_development_git_branch_line
        "rules", "rule-providers" -> R.drawable.rmx_route_line
        "dns" -> R.drawable.rmx_business_global_line
        else -> R.drawable.rmx_system_settings_3_line
    }

    private fun labelFor(key: String): String = when (key) {
        "proxies" -> text(R.string.profile_section_proxies)
        "proxy-groups" -> text(R.string.profile_section_groups)
        "rules" -> text(R.string.profile_section_rules)
        "dns" -> text(R.string.profile_section_dns)
        "proxy-providers" -> text(R.string.profile_section_providers)
        "rule-providers" -> text(R.string.profile_section_rule_providers)
        "mode" -> text(R.string.profile_editor_mode)
        "log-level" -> text(R.string.profile_editor_log_level)
        "mixed-port" -> text(R.string.profile_editor_mixed_port)
        "allow-lan" -> text(R.string.profile_editor_allow_lan)
        "ipv6" -> "IPv6"
        else -> key
    }

    private fun edit(key: Any, old: Any?) {
        if (path.lastOrNull() == "rules" && old is String) {
            editRule(old) { set(key, it) }
            return
        }
        val options = when (key.takeIf { path.isEmpty() }) {
            "mode" -> arrayOf("rule", "global", "direct")
            "log-level" -> arrayOf("silent", "error", "warning", "info", "debug")
            else -> null
        }
        if (options != null && old is String) {
            MaterialAlertDialogBuilder(context).setTitle(labelFor(key.toString()))
                .setSingleChoiceItems(options, options.indexOf(old)) { dialog, index -> set(key, options[index]); dialog.dismiss() }
                .setNegativeButton(android.R.string.cancel, null).showBlur()
            return
        }
        val input = outlinedDialogEditText(context) {
            setText(old?.toString().orEmpty())
            inputType = if (old is Number) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val padding = context.dialogPreferredPaddingPx()
        val box = outlinedDialogInputLayout(context, labelFor(key.toString())).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(context).setTitle(R.string.profile_editor_edit_field).setView(box)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null)
            .showBlur()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                runCatching {
                    val text = input.text.toString()
                    val value: Any = when (old) {
                        is Int -> text.toInt()
                        is Long -> text.toLong()
                        is java.math.BigInteger -> text.toBigInteger()
                        is Number -> text.toDouble().also { require(it.isFinite()) }
                        else -> text
                    }
                    set(key, value)
                }.onSuccess { dialog.dismiss() }.onFailure {
                    box.error = context.getString(R.string.profile_editor_invalid_value, it.message.orEmpty())
                }
        }
    }

    private fun editRule(source: String, save: (String) -> Unit) {
        val parts = source.split(',').map(String::trim)
        val rawFlags = if (parts.size > 3) {
            parts.takeLastWhile { it.lowercase(java.util.Locale.ROOT) in setOf("no-resolve", "src") }
                .let { trailing ->
                    if (parts.size - trailing.size >= 3) {
                        trailing
                    } else {
                        parts.drop(3).takeLastWhile { it.lowercase(java.util.Locale.ROOT) in setOf("no-resolve", "src") }
                    }
                }
        } else {
            emptyList()
        }
        val flags = rawFlags.map { it.lowercase(java.util.Locale.ROOT) }
        val rule = parts.dropLast(rawFlags.size)
        val fields = LinearLayout(context).apply {
            orientation = VERTICAL
            val padding = context.dialogPreferredPaddingPx()
            setPadding(padding, padding / 2, padding, 0)
        }
        fun field(label: String, value: String): TextInputEditText {
            val input = outlinedDialogEditText(context) { setSingleLine(); setText(value) }
            fields.addView(outlinedDialogInputLayout(context, label).apply { addView(input) })
            return input
        }
        val type = field(text(R.string.profile_editor_rule_type), rule.firstOrNull().orEmpty())
        val payload = field(text(R.string.profile_editor_rule_payload), rule.drop(1).dropLast(1).joinToString(","))
        val target = field(text(R.string.profile_editor_rule_target), rule.lastOrNull().orEmpty())
        val noResolve = MaterialSwitch(context).apply { text = "no-resolve"; isChecked = "no-resolve" in flags }
        fields.addView(noResolve)
        val dialog = MaterialAlertDialogBuilder(context).setTitle(R.string.profile_editor_edit_rule).setView(fields)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null)
            .showBlur()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val kind = type.text.toString().trim().uppercase()
                val value = payload.text.toString().trim()
                val destination = target.text.toString().trim()
                if (kind.isBlank() || ',' in kind) { type.error = text(R.string.profile_editor_rule_type_required); return@setOnClickListener }
                if (destination.isBlank() || ',' in destination) { target.error = text(R.string.profile_editor_rule_target_required); return@setOnClickListener }
                if (kind != "MATCH" && value.isBlank()) { payload.error = text(R.string.profile_editor_rule_payload_required); return@setOnClickListener }
                val result = if (kind == "MATCH") "$kind,$destination" else "$kind,$value,$destination"
                save(result + (if (noResolve.isChecked) ",no-resolve" else "") + (if ("src" in flags) ",src" else ""))
                dialog.dismiss()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun addEntry() {
        if (path.lastOrNull() == "rules" && current() is MutableList<*>) {
            editRule("DOMAIN-SUFFIX,example.com,DIRECT") { rule ->
                (cloneIfAliasedAlongPath() as MutableList<Any?>).add(rule)
                changed(ConfigDocument.dump(document)); render()
            }
            return
        }
        val padding = context.dialogPreferredPaddingPx()
        val container = LinearLayout(context).apply { orientation = VERTICAL; setPadding(padding, padding / 2, padding, 0) }
        val keyInput = outlinedDialogEditText(context)
        val valueInput = outlinedDialogEditText(context)
        if (current() is Map<*, *>) {
            container.addView(outlinedDialogInputLayout(context, text(R.string.profile_editor_field_name)).apply { addView(keyInput) })
        }
        container.addView(outlinedDialogInputLayout(context, text(R.string.profile_editor_field_value)).apply { addView(valueInput) })
        val dialog = MaterialAlertDialogBuilder(context).setTitle(R.string.profile_editor_add)
            .setView(container).setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null)
            .showBlur()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                runCatching {
                    val parsed = ConfigDocument.parse("value: ${valueInput.text}")
                    require(parsed.size == 1 && parsed.containsKey("value")) { text(R.string.profile_editor_value_extra_fields) }
                    val value = parsed["value"]
                    when (val parent = cloneIfAliasedAlongPath()) {
                        is MutableMap<*, *> -> {
                            val key = keyInput.text.toString().trim()
                            require(key.isNotEmpty() && !parent.containsKey(key)) { text(R.string.profile_editor_field_name_invalid) }
                            (parent as MutableMap<String, Any?>)[key] = value
                        }
                        is MutableList<*> -> (parent as MutableList<Any?>).add(value)
                    }
                    changed(ConfigDocument.dump(document)); render()
                }.onSuccess { dialog.dismiss() }.onFailure { valueInput.error = it.message }
        }
    }
}

fun Context.dialogPreferredPaddingPx(): Int {
    val typed = TypedValue()
    theme.resolveAttribute(android.R.attr.dialogPreferredPadding, typed, true)
    return TypedValue.complexToDimensionPixelSize(typed.data, resources.displayMetrics)
}

fun outlinedDialogInputLayout(context: Context, hint: CharSequence? = null): TextInputLayout =
    TextInputLayout(context, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
        this.hint = hint
        boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

fun outlinedDialogEditText(
    context: Context,
    configure: TextInputEditText.() -> Unit = {},
): TextInputEditText {
    val outlinedEditContext = ContextThemeWrapper(
        context,
        com.google.android.material.R.style.ThemeOverlay_Material3_TextInputEditText_OutlinedBox,
    )
    return TextInputEditText(outlinedEditContext).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        configure()
        background = null
    }
}
