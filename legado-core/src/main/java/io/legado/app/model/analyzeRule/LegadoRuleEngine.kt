package io.legado.app.model.analyzeRule

import com.google.gson.Gson
import com.google.gson.JsonElement

/**
 * webhtv 对 Legado 规则内核的薄封装。
 *
 * 这里不重新实现规则语法：HTML 走 AnalyzeByJSoup，JSON 走 AnalyzeByJSonPath，
 * 两者都是 Legado 的原实现。调用方只负责 JS 后缀和 {{}} 模板。
 */
object LegadoRuleEngine {

    @JvmStatic
    fun htmlNodes(document: Any, rule: String): List<Any> {
        if (rule.isEmpty()) return emptyList()
        return AnalyzeByJSoup(document).getElements(rule).toList()
    }

    @JvmStatic
    fun htmlString(document: Any, rule: String): String {
        if (rule.isEmpty()) return ""
        return AnalyzeByJSoup(document).getString(rule) ?: ""
    }

    @JvmStatic
    fun jsonNodes(raw: String, rule: String): List<Any> {
        if (raw.isEmpty() || rule.isEmpty()) return emptyList()
        val path = if (rule.startsWith("$")) rule else "$.$rule"
        return try {
            val value = AnalyzeByJSonPath(raw).getObject(path)
            val gson = Gson()
            when (value) {
                is List<*> -> value.map { gson.toJsonTree(it) }
                else -> listOf(gson.toJsonTree(value))
            }
        } catch (e: Throwable) {
            emptyList()
        }
    }

    @JvmStatic
    fun jsonString(raw: String, rule: String): String {
        if (raw.isEmpty() || rule.isEmpty()) return ""
        val path = if (rule.startsWith("$")) rule else "$.$rule"
        return try {
            val analyzer = AnalyzeByJSonPath(raw)
            val value = analyzer.getObject(path)
            val gson = Gson()
            when (value) {
                is List<*> -> value.joinToString("\n") { item ->
                    when (item) { is JsonElement -> item.asString; else -> gson.toJson(item) }
                }
                null -> ""
                is JsonElement -> if (value.isJsonPrimitive) value.asString else gson.toJson(value)
                else -> gson.toJson(value)
            }
        } catch (e: Throwable) {
            ""
        }
    }
}
