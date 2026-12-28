package com.mikubox.mihomo.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exports/imports every MikuBox preference store (profiles, app settings, VPN
 * settings, per-profile traffic) as a single JSON document, so a full backup
 * survives a reinstall or moves to another device.
 */
object BackupManager {

    private const val VERSION = 1
    private val STORES = listOf(
        "mihomo_profiles",
        "miku_app_settings",
        "mihomo_vpn_settings",
        "mihomo_traffic",
        "mihomo_core_settings",
        "mihomo_routing_choices",
        "miku_core_overrides",
        "miku_android_routes",
        "miku_dns_settings",
        "miku_dns_overrides",
    )

    fun export(context: Context): String {
        val stores = JSONObject()
        for (name in STORES) {
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val entries = JSONObject()
            for ((key, value) in prefs.all) {
                val entry = JSONObject()
                when (value) {
                    is String -> entry.put("t", "s").put("v", value)
                    is Int -> entry.put("t", "i").put("v", value)
                    is Long -> entry.put("t", "l").put("v", value)
                    is Boolean -> entry.put("t", "b").put("v", value)
                    is Float -> entry.put("t", "f").put("v", value.toDouble())
                    is Set<*> -> entry.put("t", "ss").put("v", JSONArray(value.map { it.toString() }))
                    else -> continue
                }
                entries.put(key, entry)
            }
            stores.put(name, entries)
        }
        return JSONObject().put("version", VERSION).put("stores", stores).toString(2)
    }

    fun validate(context: Context, json: String) { parse(context, json) }

    fun import(context: Context, json: String) {
        val editors = parse(context, json)
        val previous = export(context)
        var committedCount = 0
        try {
            for (editor in editors) {
                check(editor.commit()) { "Could not persist restored settings" }
                committedCount += 1
            }
        } catch (error: Throwable) {
            if (committedCount > 0) {
                val rollbackEditors = runCatching { parse(context, previous, validate = false) }.getOrNull()
                rollbackEditors?.take(committedCount)?.forEach { rollbackEditor ->
                    runCatching { rollbackEditor.commit() }
                }
            }
            throw error
        }
    }

    private fun parse(
        context: Context,
        json: String,
        validate: Boolean = true,
    ): List<android.content.SharedPreferences.Editor> {
        val root = JSONObject(json)
        require(root.getInt("version") == VERSION) { "Unsupported backup version" }
        val stores = root.getJSONObject("stores")
        // Parse every store before applying any editor. A malformed later store
        // must not leave earlier stores overwritten by a failed import. Iterate
        // STORES so any store omitted from the backup JSON is cleared instead of
        // leaking pre-restore state.
        val editors = mutableListOf<android.content.SharedPreferences.Editor>()
        for (name in STORES) {
            val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            if (stores.has(name)) {
                val entries = stores.getJSONObject(name)
                for (key in entries.keys()) {
                    val entry = entries.getJSONObject(key)
                    val type = entry.getString("t")
                    if (validate) {
                        requireKnownType(name, key, type)
                    }
                    when (type) {
                        "s" -> {
                            val value = entry.getString("v")
                            if (validate) {
                                if (name == "miku_core_overrides") {
                                    when (key) {
                                        "extra.${ScriptLibrary.KEY}" -> ScriptLibrary.decode(value)
                                        "extra.hosts", "extra.dns.nameserver-policy" ->
                                            if (value.isNotBlank()) JSONObject(value)
                                    }
                                }
                                if (name == "mihomo_profiles") {
                                    when (key) {
                                        "profiles" -> com.mikubox.mihomo.profile.MihomoProfileStore.validateBackupContent(value)
                                        "groups" -> com.mikubox.mihomo.profile.ProfileGroups.validateBackupContent(value)
                                    }
                                }
                            }
                            editor.putString(key, value)
                        }
                        "i" -> {
                            val raw = entry.get("v")
                            val intValue = when (raw) {
                                is Int -> raw
                                is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) {
                                    raw.toInt()
                                } else {
                                    error("Backup Int value for $name/$key is out of range")
                                }
                                else -> error("Backup Int value for $name/$key must be an integer")
                            }
                            editor.putInt(key, intValue)
                        }
                        "l" -> editor.putLong(key, entry.getLong("v"))
                        "b" -> editor.putBoolean(key, entry.getBoolean("v"))
                        "f" -> editor.putFloat(key, entry.getDouble("v").toFloat())
                        "ss" -> {
                            val arr = entry.getJSONArray("v")
                            val set = HashSet<String>()
                            for (i in 0 until arr.length()) set.add(arr.getString(i))
                            editor.putStringSet(key, set)
                        }
                        else -> error("Unknown backup value type")
                    }
                }
            }
            editors += editor
        }
        return editors
    }

    private fun requireKnownType(store: String, key: String, type: String) {
        val expected = when (store) {
            "mihomo_profiles" -> when {
                key in setOf("profiles", "groups", "selected") -> "s"
                key.startsWith("routing:") -> "b"
                key.startsWith("routing-policies:") -> "ss"
                else -> null
            }
            "mihomo_traffic" -> when {
                key.endsWith(".upload") || key.endsWith(".download") -> "l"
                key.endsWith(".proxy") -> "s"
                else -> null
            }
            "mihomo_core_settings" -> when (key) {
                "log_level", "mode", "tun_stack" -> "s"
                "allow_lan", "ipv6", "unified_delay", "tcp_concurrent" -> "b"
                else -> null
            }
            "mihomo_routing_choices" -> if (
                key.startsWith("group:") || key.startsWith("exit:") || key.startsWith("cache:")
            ) "s" else null
            "miku_core_overrides" -> when {
                key.startsWith("extra.") -> "s"
                key in setOf(
                    "dns_hijack",
                    "find_process",
                    "geodata_loader",
                    "client_fingerprint",
                    "controller_address",
                    "controller_secret",
                ) -> "s"
                else -> null
            }
            "miku_dns_settings" -> when (key) {
                "dns_source", "override_yaml" -> "s"
                "override_enabled" -> "b"
                else -> null
            }
            "miku_dns_overrides" -> if (key in setOf("enhanced_mode", "cache_algorithm")) "s" else null
            "miku_android_routes" -> if (key == "addresses") "s" else null
            else -> null
        }
        if (expected != null) {
            check(type == expected) {
                "Backup value for $store/$key must have type $expected"
            }
        }
    }
}
