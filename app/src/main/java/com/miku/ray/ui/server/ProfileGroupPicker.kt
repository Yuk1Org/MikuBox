package com.miku.ray.ui.server

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.miku.ray.MikuProfiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object ProfileGroupPicker {
    private fun Context.findActivity(): Activity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    private fun Context.findLifecycleOwner(): LifecycleOwner? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is LifecycleOwner) return current
            current = current.baseContext
        }
        return null
    }

    private fun Context.isUiDestroyed(): Boolean {
        val activity = findActivity() ?: return false
        return activity.isFinishing || activity.isDestroyed
    }

    private fun Context.launchUi(block: suspend CoroutineScope.() -> Unit) {
        val owner = findLifecycleOwner()
        if (owner != null) {
            owner.lifecycleScope.launch(block = block)
        } else {
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch(block = block)
        }
    }

    fun create(context: Context, done: (MikuProfiles.Group) -> Unit) {
        val input = TextInputEditText(context).apply { setSingleLine() }
        val box = TextInputLayout(context).apply {
            hint = context.getString(com.miku.ray.R.string.mihomo_group_name_hint)
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(com.miku.ray.R.string.mihomo_group_create_title))
            .setView(box).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null).create()
        var creating = false
        dialog.setOnShowListener {
            val positive = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            positive.setOnClickListener {
                if (creating) return@setOnClickListener
                val name = input.text?.toString().orEmpty()
                creating = true
                positive.isEnabled = false
                context.launchUi {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { requireNotNull(MikuProfiles.impl).createGroup(name) }
                    }
                    creating = false
                    if (context.isUiDestroyed()) return@launchUi
                    positive.isEnabled = true
                    result
                        .onSuccess { dialog.dismiss(); done(it) }
                        .onFailure { box.error = it.message }
                }
            }
        }
        dialog.show()
    }

    fun manage(context: Context, done: () -> Unit) {
        val store = MikuProfiles.impl ?: return
        context.launchUi {
            val entries = withContext(Dispatchers.IO) {
                val groups = store.groups().filter { it.id != com.miku.ray.AppConfig.DEFAULT_SUBSCRIPTION_ID }
                val counts = store.list().groupingBy { it.groupId }.eachCount()
                groups.map { it to (counts[it.id] ?: 0) }
            }
            if (context.isUiDestroyed()) return@launchUi
            val builder = MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(com.miku.ray.R.string.mihomo_group_manage_title))
                .setNeutralButton(context.getString(com.miku.ray.R.string.mihomo_group_create_title)) { _, _ -> create(context) { done() } }
                .setNegativeButton(android.R.string.cancel, null)
            if (entries.isEmpty()) {
                builder.setMessage(context.getString(com.miku.ray.R.string.mihomo_group_manage_empty))
            } else {
                builder.setItems(entries.map { (group, count) ->
                    context.getString(
                        com.miku.ray.R.string.mihomo_group_entry_count,
                        group.name,
                        count,
                    )
                }.toTypedArray()) { _, index -> confirmDelete(context, entries[index].first, done) }
            }
            builder.show()
        }
    }

    fun confirmDelete(context: Context, group: MikuProfiles.Group, done: () -> Unit) {
        if (group.id == com.miku.ray.AppConfig.DEFAULT_SUBSCRIPTION_ID) { manage(context, done); return }
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(com.miku.ray.R.string.mihomo_group_delete_title, group.name))
            .setMessage(context.getString(com.miku.ray.R.string.mihomo_group_delete_message))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(context.getString(com.miku.ray.R.string.mihomo_group_delete_action)) { _, _ ->
                context.launchUi {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { requireNotNull(MikuProfiles.impl).deleteGroup(group.id) }
                    }
                    if (context.isUiDestroyed()) return@launchUi
                    result
                        .onSuccess { done() }
                        .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                }
            }.show()
    }

    fun choose(context: Context, selected: String, done: (MikuProfiles.Group) -> Unit) {
        context.launchUi {
            val groups = withContext(Dispatchers.IO) { MikuProfiles.impl?.groups().orEmpty() }
            if (context.isUiDestroyed()) return@launchUi
            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(com.miku.ray.R.string.mihomo_group_choose_title))
                .setSingleChoiceItems(groups.map { it.name }.toTypedArray(), groups.indexOfFirst { it.id == selected }) { dialog, index ->
                    dialog.dismiss()
                    done(groups[index])
                }
                .setNeutralButton(context.getString(com.miku.ray.R.string.mihomo_group_new_action)) { _, _ -> create(context, done) }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }
}
