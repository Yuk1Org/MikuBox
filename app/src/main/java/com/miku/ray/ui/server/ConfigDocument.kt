package com.miku.ray.ui.server

import com.miku.ray.AppConfig
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.util.IdentityHashMap
import java.util.Locale

/** Full YAML parsing, including flow collections, quoted values and aliases. */
object ConfigDocument {
    private const val MAX_NORMALIZE_DEPTH = 64
    private const val MAX_NORMALIZED_NODES = 100_000
    private val RULE_FLAGS = setOf("no-resolve", "src")

    fun loaderOptions(allowDuplicateKeys: Boolean = false): LoaderOptions = LoaderOptions().apply {
        isAllowDuplicateKeys = allowDuplicateKeys
        maxAliasesForCollections = 50
        codePointLimit = AppConfig.MAX_SUBSCRIPTION_BYTES.toInt()
    }

    fun parse(text: String, allowDuplicateKeys: Boolean = false): MutableMap<String, Any?> {
        val value = Yaml(SafeConstructor(loaderOptions(allowDuplicateKeys = allowDuplicateKeys))).load<Any?>(text)
        require(value is Map<*, *> && value.keys.all { it is String }) { "配置必须是 YAML 对象" }
        @Suppress("UNCHECKED_CAST")
        return value.normalizeKeys(NormalizationState(allowDuplicateKeys), depth = 0).value as MutableMap<String, Any?>
    }

    private class MemoEntry(val normalized: Any, val subtreeHeight: Int)
    private class NormalizeResult(val value: Any?, val height: Int)

    private class NormalizationState(val allowDuplicateKeys: Boolean) {
        val inProgress = IdentityHashMap<Any, Boolean>()
        val memo = IdentityHashMap<Any, MemoEntry>()
        var nodeCount = 0

        fun countNode() {
            nodeCount++
            if (nodeCount > MAX_NORMALIZED_NODES) {
                throw IllegalArgumentException("YAML document exceeds maximum node count ($MAX_NORMALIZED_NODES)")
            }
        }
    }

    /**
     * YAML 1.1 reads `on:`/`yes:` as a Boolean key, `1.5:` as a number and `~:`
     * as null. The visual editor addresses nested fields by String key or list
     * index, so a non-string key below the top level crashed it; stringifying
     * them matches how mihomo's own parser reads such a key.
     *
     * Tracks active containers to reject cyclic YAML anchors, memoizes shared
     * alias DAG nodes to prevent exponential expansion, enforces depth (including
     * cached subtree height) and node caps, and detects key collisions introduced
     * by stringification.
     */
    private fun Any?.normalizeKeys(state: NormalizationState, depth: Int): NormalizeResult {
        if (depth > MAX_NORMALIZE_DEPTH) {
            throw IllegalArgumentException("YAML document exceeds maximum nesting depth ($MAX_NORMALIZE_DEPTH)")
        }
        state.countNode()
        return when (this) {
            is Map<*, *> -> {
                if (state.inProgress.containsKey(this)) {
                    throw IllegalArgumentException("Cyclic YAML anchor")
                }
                state.memo[this]?.let { entry ->
                    if (depth + entry.subtreeHeight > MAX_NORMALIZE_DEPTH) {
                        throw IllegalArgumentException("YAML document exceeds maximum nesting depth ($MAX_NORMALIZE_DEPTH)")
                    }
                    return NormalizeResult(entry.normalized, entry.subtreeHeight)
                }
                state.inProgress[this] = true
                try {
                    val out = LinkedHashMap<String, Any?>(size)
                    var maxChildHeight = 0
                    for ((k, v) in this) {
                        val key = k?.toString() ?: "null"
                        if (!state.allowDuplicateKeys && out.containsKey(key)) {
                            throw IllegalArgumentException("Duplicate key: $key")
                        }
                        val child = v.normalizeKeys(state, depth + 1)
                        out[key] = child.value
                        if (child.height > maxChildHeight) maxChildHeight = child.height
                    }
                    val height = if (isEmpty()) 0 else 1 + maxChildHeight
                    state.memo[this] = MemoEntry(out, height)
                    NormalizeResult(out, height)
                } finally {
                    state.inProgress.remove(this)
                }
            }
            is List<*> -> {
                if (state.inProgress.containsKey(this)) {
                    throw IllegalArgumentException("Cyclic YAML anchor")
                }
                state.memo[this]?.let { entry ->
                    if (depth + entry.subtreeHeight > MAX_NORMALIZE_DEPTH) {
                        throw IllegalArgumentException("YAML document exceeds maximum nesting depth ($MAX_NORMALIZE_DEPTH)")
                    }
                    return NormalizeResult(entry.normalized, entry.subtreeHeight)
                }
                state.inProgress[this] = true
                try {
                    val out = ArrayList<Any?>(size)
                    var maxChildHeight = 0
                    for (item in this) {
                        val child = item.normalizeKeys(state, depth + 1)
                        out.add(child.value)
                        if (child.height > maxChildHeight) maxChildHeight = child.height
                    }
                    val height = if (isEmpty()) 0 else 1 + maxChildHeight
                    state.memo[this] = MemoEntry(out, height)
                    NormalizeResult(out, height)
                } finally {
                    state.inProgress.remove(this)
                }
            }
            else -> NormalizeResult(this, 0)
        }
    }

    fun dump(value: Any?): String = Yaml(DumperOptions().apply {
        defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
        isPrettyFlow = true
    }).dump(value)

    fun policy(rule: String): String {
        val parts = rule.split(',').map(String::trim)
        val effective = if (parts.size > 3) {
            parts.dropLastWhile { it.lowercase(Locale.ROOT) in RULE_FLAGS }
                .let { if (it.size >= 3) it else parts.take(3) }
        } else {
            parts
        }
        return effective.lastOrNull().orEmpty()
    }

    fun rules(document: Map<String, Any?>): List<String> {
        val rules = document["rules"] ?: return emptyList()
        require(rules is List<*> && rules.all { it is String }) { "rules 必须是规则字符串列表" }
        return rules.filterIsInstance<String>()
    }
}
