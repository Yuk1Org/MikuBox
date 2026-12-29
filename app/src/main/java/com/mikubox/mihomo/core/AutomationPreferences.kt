package com.mikubox.mihomo.core

import android.graphics.Typeface
import android.text.InputType
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miku.ray.R
import com.miku.ray.ui.dialog.CappedNestedScrollView
import com.miku.ray.ui.server.dialogPreferredPaddingPx
import com.miku.ray.ui.server.outlinedDialogEditText
import com.miku.ray.ui.server.outlinedDialogInputLayout
import com.miku.ray.util.showBlur
import kotlinx.coroutines.*
import com.mikubox.mihomo.profile.MihomoProfileStore

object AutomationPreferences {
    internal fun scriptEditorFilters(): Array<android.text.InputFilter> =
        arrayOf(android.text.InputFilter.LengthFilter(ScriptLibrary.MAX_SCRIPT_BYTES))

    fun bindScript(fragment: PreferenceFragmentCompat) {
        val ctx = fragment.requireContext()
        fragment.findPreference<SwitchPreferenceCompat>("script.enabled")!!.apply {
            isPersistent = false
            isChecked = CoreOverrides.extra(ctx, "script.enabled") == "true"
            setOnPreferenceChangeListener { _, value ->
                if (value == true && CoreOverrides.extra(ctx, "script.source").isBlank()) {
                    editScript(fragment, enableOnSave = true); false
                } else {
                    val before = ScriptLibrary.source(ctx, MihomoProfileStore.selected(ctx)?.id)
                    CoreOverrides.setExtra(ctx, "script.enabled", value.toString())
                    if (before != ScriptLibrary.source(ctx, MihomoProfileStore.selected(ctx)?.id)) com.mikubox.mihomo.service.VpnController.restart(ctx)
                    true
                }
            }
        }
        fragment.findPreference<Preference>("script.source")!!.setOnPreferenceClickListener { editScript(fragment); true }
        fragment.findPreference<Preference>("script.library")!!.setOnPreferenceClickListener { showLibrary(fragment); true }
        fragment.findPreference<Preference>("script.bindings")!!.setOnPreferenceClickListener { showBindings(fragment); true }
    }

    private fun editScript(
        fragment: PreferenceFragmentCompat,
        enableOnSave: Boolean = false,
        initialSource: String? = null,
        saveLibrary: ((String) -> Unit)? = null,
        previewProfileId: String? = null,
    ) {
        val ctx = fragment.requireContext()
        val previewProfile = MihomoProfileStore.profiles(ctx).firstOrNull { it.id == previewProfileId } ?: MihomoProfileStore.selected(ctx)
        val config = previewProfile?.config
        if (config.isNullOrBlank()) { Toast.makeText(ctx, R.string.mihomo_script_select_profile, Toast.LENGTH_LONG).show(); return }
        val editor = outlinedDialogEditText(ctx) {
            typeface = Typeface.MONOSPACE
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            gravity = android.view.Gravity.TOP
            setHorizontallyScrolling(true)
            minLines = 8; maxLines = 16
            setText((initialSource ?: CoreOverrides.extra(ctx, "script.source")).ifBlank { "function main(config) {\n  // config.rules.unshift(\"DOMAIN,example.com,DIRECT\");\n  return config;\n}" })
            filters = scriptEditorFilters()
        }
        val padding = ctx.dialogPreferredPaddingPx()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(outlinedDialogInputLayout(ctx).apply { addView(editor) })
        }
        val dialog = MaterialAlertDialogBuilder(ctx).setTitle(R.string.mihomo_script)
            .setMessage(ctx.getString(R.string.mihomo_script_hint) + "\n" + ctx.getString(R.string.mihomo_script_preview_profile, previewProfile?.name.orEmpty())).setView(container)
            .setPositiveButton(R.string.mihomo_script_save, null)
            .setNeutralButton(R.string.mihomo_script_test, null)
            .setNegativeButton(android.R.string.cancel, null)
            .showBlur()
            fun evaluate(save: Boolean) {
                val source = editor.text.toString()
                val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                val neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                positive.isEnabled = false; neutral.isEnabled = false
                fragment.lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { MihomoCore.evaluateScript(config, source) } }
                    if (!dialog.isShowing || !fragment.isAdded) return@launch
                    positive.isEnabled = true; neutral.isEnabled = true
                    result.fold(onSuccess = { output ->
                        if (save) {
                            val before = ScriptLibrary.source(ctx, MihomoProfileStore.selected(ctx)?.id)
                            val saved = runCatching {
                                if (saveLibrary != null) saveLibrary(source)
                                else CoreOverrides.setExtra(ctx, "script.source", source)
                            }
                            if (saved.isFailure) {
                                showScriptOutput(ctx, R.string.mihomo_script_error, saved.exceptionOrNull()?.message.orEmpty())
                                return@fold
                            }
                            if (enableOnSave) {
                                CoreOverrides.setExtra(ctx, "script.enabled", "true")
                                fragment.findPreference<SwitchPreferenceCompat>("script.enabled")?.isChecked = true
                            }
                            if (before != ScriptLibrary.source(ctx, MihomoProfileStore.selected(ctx)?.id)) com.mikubox.mihomo.service.VpnController.restart(ctx)
                            dialog.dismiss()
                        } else showScriptOutput(ctx, R.string.mihomo_script_result, output.toString(2).take(16000))
                    }, onFailure = { error ->
                        showScriptOutput(ctx, R.string.mihomo_script_error, error.message.orEmpty())
                    })
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { evaluate(true) }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { evaluate(false) }
    }
    private fun showLibrary(fragment: PreferenceFragmentCompat) {
        val ctx = fragment.requireContext()
        val scripts = ScriptLibrary.read(ctx).scripts
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.mihomo_script_library)
            .setItems(scripts.map { it.name }.toTypedArray()) { _, index ->
                val script = scripts[index]
                MaterialAlertDialogBuilder(ctx).setTitle(script.name)
                    .setItems(arrayOf(ctx.getString(R.string.mihomo_script_edit), ctx.getString(R.string.mihomo_script_rename), ctx.getString(R.string.mihomo_script_delete))) { _, action ->
                        when (action) {
                            0 -> editScript(fragment, initialSource = script.source,
                                previewProfileId = ScriptLibrary.read(ctx).bindings.entries.firstOrNull { it.value == script.id }?.key,
                                saveLibrary = { source ->
                                val current = ScriptLibrary.read(ctx).scripts.firstOrNull { it.id == script.id }
                                    ?: error(ctx.getString(R.string.mihomo_script_deleted))
                                ScriptLibrary.save(ctx, current.id, current.name, source)
                            })
                            1 -> nameScript(fragment, script)
                            2 -> MaterialAlertDialogBuilder(ctx).setTitle(R.string.mihomo_script_delete)
                                .setMessage(ctx.getString(R.string.mihomo_script_delete_hint, script.name))
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(android.R.string.ok) { _, _ ->
                                    val before = ScriptLibrary.source(ctx, MihomoProfileStore.selected(ctx)?.id)
                                    ScriptLibrary.delete(ctx, script.id)
                                    if (before != ScriptLibrary.source(ctx, MihomoProfileStore.selected(ctx)?.id)) com.mikubox.mihomo.service.VpnController.restart(ctx)
                                    showLibrary(fragment)
                                }.showBlur()
                        }
                    }.setNegativeButton(android.R.string.cancel, null).showBlur()
            }
            .setPositiveButton(R.string.mihomo_script_add) { _, _ -> nameScript(fragment, null) }
            .setNegativeButton(android.R.string.cancel, null).showBlur()
    }

    private fun nameScript(fragment: PreferenceFragmentCompat, script: ScriptLibrary.Script?) {
        val ctx = fragment.requireContext()
        val input = outlinedDialogEditText(ctx) {
            isSingleLine = true
            filters = arrayOf(android.text.InputFilter.LengthFilter(80))
            setText(script?.name.orEmpty())
        }
        val padding = ctx.dialogPreferredPaddingPx()
        val box = outlinedDialogInputLayout(ctx, ctx.getString(R.string.mihomo_script_name)).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(ctx).setTitle(R.string.mihomo_script_name).setView(box)
            .setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null)
            .showBlur()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                if (name.isBlank() || ScriptLibrary.read(ctx).scripts.any { it.id != script?.id && it.name == name }) {
                    box.error = ctx.getString(R.string.mihomo_script_name_invalid)
                } else if (script != null) {
                    ScriptLibrary.save(ctx, script.id, name, script.source)
                    dialog.dismiss(); showLibrary(fragment)
                } else {
                    dialog.dismiss()
                    editScript(fragment, initialSource = "", saveLibrary = { source -> ScriptLibrary.save(ctx, null, name, source) })
                }
            }
    }

    private fun showBindings(fragment: PreferenceFragmentCompat) {
        val ctx = fragment.requireContext()
        val profiles = MihomoProfileStore.profiles(ctx)
        if (profiles.isEmpty()) { Toast.makeText(ctx, R.string.mihomo_script_select_profile, Toast.LENGTH_LONG).show(); return }
        val library = ScriptLibrary.read(ctx)
        fun label(profile: com.mikubox.mihomo.profile.MihomoProfileStore.Profile): String {
            val binding = library.bindings[profile.id]
            val script = when (binding) {
                null -> ctx.getString(R.string.mihomo_script_inherit)
                ScriptLibrary.NONE -> ctx.getString(R.string.mihomo_script_none)
                else -> library.scripts.first { it.id == binding }.name
            }
            return "${profile.name} · $script"
        }
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.mihomo_script_bindings)
            .setItems(profiles.map(::label).toTypedArray()) { _, index ->
                val profile = profiles[index]
                val current = ScriptLibrary.read(ctx)
                val ids = listOf(null, ScriptLibrary.NONE) + current.scripts.map { it.id }
                val labels = listOf(ctx.getString(R.string.mihomo_script_inherit), ctx.getString(R.string.mihomo_script_none)) + current.scripts.map { it.name }
                MaterialAlertDialogBuilder(ctx).setTitle(profile.name)
                    .setSingleChoiceItems(labels.toTypedArray(), ids.indexOf(current.bindings[profile.id])) { dialog, choice ->
                        val before = ScriptLibrary.source(ctx, profile.id)
                        ScriptLibrary.bind(ctx, profile.id, ids[choice])
                        if (MihomoProfileStore.selected(ctx)?.id == profile.id && before != ScriptLibrary.source(ctx, profile.id)) com.mikubox.mihomo.service.VpnController.restart(ctx)
                        dialog.dismiss()
                    }.setNegativeButton(android.R.string.cancel, null).showBlur()
            }.setNegativeButton(android.R.string.cancel, null).showBlur()
    }

    private fun showScriptOutput(ctx: android.content.Context, title: Int, message: String) {
        val padding = ctx.dialogPreferredPaddingPx()
        val output = android.widget.TextView(ctx).apply {
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setTextIsSelectable(true)
            text = message
            setPadding(padding, padding / 2, padding, padding / 2)
        }
        val scroll = CappedNestedScrollView(ctx).apply { addView(output) }
        MaterialAlertDialogBuilder(ctx).setTitle(title).setView(scroll)
            .setPositiveButton(android.R.string.ok, null).showBlur()
    }

}
