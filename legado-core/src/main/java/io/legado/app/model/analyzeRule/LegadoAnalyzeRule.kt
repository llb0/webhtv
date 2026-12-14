package io.legado.app.model.analyzeRule

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.parser.Parser
import java.net.URL
import java.util.regex.Pattern

/**
 * Legado AnalyzeRule 的 JVM 版本。
 *
 * 规则拆分、SourceRule、{{}}/@get/put/## 替换、Mode 判定和结果处理都按 Legado 原实现保留；
 * 只把 Android 的 TextUtils、协程刷新书籍等与解析无关的部分去掉。
 */
class LegadoAnalyzeRule {

    var content: Any? = null
        private set
    var baseUrl: String? = null
        private set
    var redirectUrl: URL? = null
        private set

    private var isJSON = false
    private var analyzeByXPath: AnalyzeByXPath? = null
    private var analyzeByJSoup: AnalyzeByJSoup? = null
    private var analyzeByJSonPath: AnalyzeByJSonPath? = null
    private val stringRuleCache = HashMap<String, List<SourceRule>>()
    private val variables = HashMap<String, String>()
    private val gson = Gson()

    /**
     * 每个 AnalyzeRule 实例持有自己的 JS 执行上下文。
     * Legado 的 JS 规则可以访问 source/book/keyword/page；这些值属于本次规则求值，
     * 不能用一个全局静态执行器，否则并发搜索/目录解析会互相串源、串书。
     */
    var jsEvaluator: JsEvaluator? = null

    fun setContent(content: Any?, baseUrl: String? = null): LegadoAnalyzeRule {
        requireNotNull(content) { "内容不可空（Content cannot be null）" }
        this.content = content
        this.isJSON = when (content) {
            is Node -> false
            else -> content.toString().trim().let { it.startsWith("{") || it.startsWith("[") }
        }
        setBaseUrl(baseUrl)
        analyzeByXPath = null
        analyzeByJSoup = null
        analyzeByJSonPath = null
        return this
    }

    fun setBaseUrl(baseUrl: String?): LegadoAnalyzeRule {
        this.baseUrl = baseUrl
        this.redirectUrl = try {
            if (baseUrl.isNullOrBlank()) null else URL(baseUrl)
        } catch (e: Throwable) {
            null
        }
        return this
    }

    fun setRedirectUrl(url: String): URL? {
        redirectUrl = try {
            URL(url)
        } catch (e: Throwable) {
            null
        }
        return redirectUrl
    }

    fun get(key: String): String = variables[key] ?: ""

    fun put(key: String, value: String): String {
        variables[key] = value
        return value
    }

    private fun getAnalyzeByXPath(o: Any): AnalyzeByXPath {
        return analyzeByXPath ?: AnalyzeByXPath(o).also { analyzeByXPath = it }
    }

    private fun getAnalyzeByJSoup(o: Any): AnalyzeByJSoup {
        return analyzeByJSoup ?: AnalyzeByJSoup(o).also { analyzeByJSoup = it }
    }

    private fun getAnalyzeByJSonPath(o: Any): AnalyzeByJSonPath {
        return analyzeByJSonPath ?: AnalyzeByJSonPath(o).also { analyzeByJSonPath = it }
    }

    fun getString(ruleStr: String?): String {
        if (ruleStr.isNullOrEmpty()) return ""
        val ruleList = splitSourceRuleCacheString(ruleStr)
        return getString(ruleList)
    }

    private fun getString(ruleList: List<SourceRule>): String {
        var result: Any? = null
        val content = this.content
        if (content != null && ruleList.isNotEmpty()) {
            result = content
            for (sourceRule in ruleList) {
                putRule(sourceRule.putMap)
                sourceRule.makeUpRule(result)
                result?.let {
                    result = when (sourceRule.mode) {
                        Mode.Js -> evalJS(sourceRule.rule, it)
                        Mode.Json -> getAnalyzeByJSonPath(it).getString(sourceRule.rule)
                        Mode.XPath -> getAnalyzeByXPath(it).getString(sourceRule.rule)
                        Mode.Default -> getAnalyzeByJSoup(it).getString(sourceRule.rule)
                        Mode.Regex -> sourceRule.rule
                    }
                    if (sourceRule.replaceRegex.isNotEmpty()) {
                        result = replaceRegex(result.toString(), sourceRule)
                    }
                }
            }
        }
        var resultStr = result?.toString() ?: ""
        if (resultStr.indexOf('&') > -1) {
            resultStr = Parser.unescapeEntities(resultStr, false)
        }
        return resultStr
    }

    fun getElement(ruleStr: String): Any? {
        if (ruleStr.isEmpty()) return null
        var result: Any? = null
        val content = this.content
        val ruleList = splitSourceRule(ruleStr, true)
        if (content != null && ruleList.isNotEmpty()) {
            result = content
            for (sourceRule in ruleList) {
                putRule(sourceRule.putMap)
                sourceRule.makeUpRule(result)
                result?.let {
                    result = when (sourceRule.mode) {
                        Mode.Regex -> AnalyzeByRegex.getElement(
                            result.toString(),
                            sourceRule.rule.split("&&").filter { part -> part.isNotBlank() }.toTypedArray()
                        )
                        Mode.Js -> evalJS(sourceRule.rule, it)
                        Mode.Json -> getAnalyzeByJSonPath(it).getObject(sourceRule.rule)
                        Mode.XPath -> getAnalyzeByXPath(it).getElements(sourceRule.rule)
                        else -> getAnalyzeByJSoup(it).getElements(sourceRule.rule)
                    }
                    if (sourceRule.replaceRegex.isNotEmpty()) {
                        result = replaceRegex(result.toString(), sourceRule)
                    }
                }
            }
        }
        return result
    }

    @Suppress("UNCHECKED_CAST")
    fun getElements(ruleStr: String): List<Any> {
        var result: Any? = null
        val content = this.content
        val ruleList = splitSourceRule(ruleStr, true)
        if (content != null && ruleList.isNotEmpty()) {
            result = content
            for (sourceRule in ruleList) {
                putRule(sourceRule.putMap)
                result?.let {
                    result = when (sourceRule.mode) {
                        Mode.Regex -> AnalyzeByRegex.getElements(
                            result.toString(),
                            sourceRule.rule.split("&&").filter { part -> part.isNotBlank() }.toTypedArray()
                        )
                        Mode.Js -> evalJS(sourceRule.rule, result)
                        Mode.Json -> getAnalyzeByJSonPath(it).getList(sourceRule.rule)
                        Mode.XPath -> getAnalyzeByXPath(it).getElements(sourceRule.rule)
                        else -> getAnalyzeByJSoup(it).getElements(sourceRule.rule)
                    }
                    if (sourceRule.replaceRegex.isNotEmpty()) {
                        result = replaceRegex(result.toString(), sourceRule)
                    }
                }
            }
        }
        return when (result) {
            is List<*> -> result as? List<Any> ?: ArrayList()
            // Rhino 的 JSON.stringify 结果会被 evalJS 解析成 JsonArray；Legado 里
            // 这是“多个节点”，不是单个字符串节点，必须展开后才能套 chapterName 等子规则。
            is JsonArray -> result.map { it as Any }
            is JsonElement -> arrayListOf(result as Any)
            else -> ArrayList()
        }
    }

    private fun putRule(map: Map<String, String>) {
        for ((key, value) in map) put(key, getString(value))
    }

    private fun splitPutRule(ruleStr: String, putMap: HashMap<String, String>): String {
        var vRuleStr = ruleStr
        val putMatcher = putPattern.matcher(vRuleStr)
        while (putMatcher.find()) {
            vRuleStr = vRuleStr.replace(putMatcher.group(), "")
            runCatching {
                val obj = gson.fromJson(putMatcher.group(1), JsonElement::class.java)
                if (obj != null && obj.isJsonObject) {
                    for ((key, value) in obj.asJsonObject.entrySet()) {
                        if (value.isJsonPrimitive) putMap[key] = value.asString
                    }
                }
            }
        }
        return vRuleStr
    }

    private fun replaceRegex(result: String, rule: SourceRule): String {
        if (rule.replaceRegex.isEmpty()) return result
        return if (rule.replaceFirst) {
            runCatching {
                val matcher = Pattern.compile(rule.replaceRegex).matcher(result)
                if (matcher.find()) {
                    matcher.group(0)!!.replaceFirst(rule.replaceRegex.toRegex(), rule.replacement)
                } else ""
            }.getOrElse { rule.replacement }
        } else {
            runCatching {
                result.replace(rule.replaceRegex.toRegex(), rule.replacement)
            }.getOrElse {
                result.replace(rule.replaceRegex, rule.replacement)
            }
        }
    }

    private fun splitSourceRuleCacheString(ruleStr: String?): List<SourceRule> {
        if (ruleStr.isNullOrEmpty()) return emptyList()
        return stringRuleCache.getOrPut(ruleStr) { splitSourceRule(ruleStr) }
    }

    fun splitSourceRule(ruleStr: String?, allInOne: Boolean = false): List<SourceRule> {
        if (ruleStr.isNullOrEmpty()) return emptyList()
        val ruleList = ArrayList<SourceRule>()
        var mode = Mode.Default
        var start = 0
        if (allInOne && ruleStr.startsWith(":")) {
            mode = Mode.Regex
            start = 1
        }
        var tmp: String
        val jsMatcher = JS_PATTERN.matcher(ruleStr)
        while (jsMatcher.find()) {
            if (jsMatcher.start() > start) {
                tmp = ruleStr.substring(start, jsMatcher.start()).trim()
                if (tmp.isNotEmpty()) ruleList.add(SourceRule(tmp, mode))
            }
            ruleList.add(SourceRule(jsMatcher.group(2) ?: jsMatcher.group(1), Mode.Js))
            start = jsMatcher.end()
        }
        if (ruleStr.length > start) {
            tmp = ruleStr.substring(start).trim()
            if (tmp.isNotEmpty()) ruleList.add(SourceRule(tmp, mode))
        }
        return ruleList
    }

    inner class SourceRule internal constructor(
        ruleStr: String,
        internal var mode: Mode = Mode.Default
    ) {
        internal var rule: String
        internal var replaceRegex = ""
        internal var replacement = ""
        internal var replaceFirst = false
        internal val putMap = HashMap<String, String>()
        private val ruleParam = ArrayList<String>()
        private val ruleType = ArrayList<Int>()
        private val getRuleType = -2
        private val jsRuleType = -1
        private val defaultRuleType = 0

        init {
            rule = when {
                mode == Mode.Js || mode == Mode.Regex -> ruleStr
                ruleStr.startsWith("@CSS:", true) -> {
                    mode = Mode.Default
                    ruleStr
                }
                ruleStr.startsWith("@@") -> {
                    mode = Mode.Default
                    ruleStr.substring(2)
                }
                ruleStr.startsWith("@XPath:", true) -> {
                    mode = Mode.XPath
                    ruleStr.substring(7)
                }
                ruleStr.startsWith("@Json:", true) -> {
                    mode = Mode.Json
                    ruleStr.substring(6)
                }
                isJSON || ruleStr.startsWith("$.") || ruleStr.startsWith("$[") -> {
                    mode = Mode.Json
                    ruleStr
                }
                ruleStr.startsWith("/") -> {
                    mode = Mode.XPath
                    ruleStr
                }
                else -> ruleStr
            }
            rule = splitPutRule(rule, putMap)
            var start = 0
            var tmp: String
            val evalMatcher = evalPattern.matcher(rule)
            if (evalMatcher.find()) {
                tmp = rule.substring(start, evalMatcher.start())
                if (mode != Mode.Js && mode != Mode.Regex &&
                    (evalMatcher.start() == 0 || !tmp.contains("##"))
                ) {
                    mode = Mode.Regex
                }
                do {
                    if (evalMatcher.start() > start) {
                        tmp = rule.substring(start, evalMatcher.start())
                        splitRegex(tmp)
                    }
                    tmp = evalMatcher.group()
                    when {
                        tmp.startsWith("@get:", true) -> {
                            ruleType.add(getRuleType)
                            ruleParam.add(tmp.substring(6, tmp.lastIndex))
                        }
                        tmp.startsWith("{{") -> {
                            ruleType.add(jsRuleType)
                            ruleParam.add(tmp.substring(2, tmp.length - 2))
                        }
                        else -> splitRegex(tmp)
                    }
                    start = evalMatcher.end()
                } while (evalMatcher.find())
            }
            if (rule.length > start) {
                tmp = rule.substring(start)
                splitRegex(tmp)
            }
        }

        private fun splitRegex(ruleStr: String) {
            var start = 0
            var tmp: String
            val ruleStrArray = ruleStr.split("##")
            val regexMatcher = regexPattern.matcher(ruleStrArray[0])
            if (regexMatcher.find()) {
                if (mode != Mode.Js && mode != Mode.Regex) mode = Mode.Regex
                do {
                    if (regexMatcher.start() > start) {
                        tmp = ruleStr.substring(start, regexMatcher.start())
                        ruleType.add(defaultRuleType)
                        ruleParam.add(tmp)
                    }
                    tmp = regexMatcher.group()
                    ruleType.add(tmp.substring(1).toInt())
                    ruleParam.add(tmp)
                    start = regexMatcher.end()
                } while (regexMatcher.find())
            }
            if (ruleStr.length > start) {
                tmp = ruleStr.substring(start)
                ruleType.add(defaultRuleType)
                ruleParam.add(tmp)
            }
        }

        fun makeUpRule(result: Any?) {
            val infoVal = StringBuilder()
            if (ruleParam.isNotEmpty()) {
                var index = ruleParam.size
                while (index-- > 0) {
                    val regType = ruleType[index]
                    when {
                        regType > defaultRuleType -> {
                            @Suppress("UNCHECKED_CAST")
                            (result as? List<String?>)?.run {
                                if (this.size > regType) {
                                    this[regType]?.let { infoVal.insert(0, it) }
                                }
                            } ?: infoVal.insert(0, ruleParam[index])
                        }
                        regType == jsRuleType -> {
                            if (isRule(ruleParam[index])) {
                                getString(arrayListOf(SourceRule(ruleParam[index]))).let {
                                    infoVal.insert(0, it)
                                }
                            } else {
                                val jsEval: Any? = evalJS(ruleParam[index], result)
                                when {
                                    jsEval == null -> Unit
                                    jsEval is String -> infoVal.insert(0, jsEval)
                                    jsEval is Double && jsEval % 1.0 == 0.0 ->
                                        infoVal.insert(0, String.format("%.0f", jsEval))
                                    else -> infoVal.insert(0, jsEval.toString())
                                }
                            }
                        }
                        regType == getRuleType -> infoVal.insert(0, get(ruleParam[index]))
                        else -> infoVal.insert(0, ruleParam[index])
                    }
                }
                rule = infoVal.toString()
            }
            val ruleStrS = rule.split("##")
            rule = ruleStrS[0].trim()
            if (ruleStrS.size > 1) replaceRegex = ruleStrS[1]
            if (ruleStrS.size > 2) replacement = ruleStrS[2]
            if (ruleStrS.size > 3) replaceFirst = true
        }

        private fun isRule(ruleStr: String): Boolean {
            return ruleStr.startsWith('@') || ruleStr.startsWith("$.")
                    || ruleStr.startsWith("$[") || ruleStr.startsWith("//")
        }

        fun getParamSize(): Int = ruleParam.size
    }

    enum class Mode {
        XPath, Json, Default, Js, Regex
    }

    /** JS 只作为 Legado 规则语义的执行器，变量作用域仍由现有 Rhino 运行时提供。 */
    private fun evalJS(jsStr: String, result: Any?): Any? {
        return try {
            val value = jsEvaluator?.eval(jsStr, result, baseUrl) ?: return null
            // 现有 Rhino 执行器返回字符串；Legado 的 <js> 结果可能是数组/对象，
            // 目录、搜索这类列表规则必须拿到数组，不能把 JSON 文本当单个节点。
            val text = value.toString().trim()
            when {
                text.startsWith("[") || text.startsWith("{") -> gson.fromJson(text, JsonElement::class.java)
                else -> value
            }
        } catch (e: Throwable) {
            null
        }
    }

    fun interface JsEvaluator {
        fun eval(js: String, result: Any?, baseUrl: String?): Any?
    }

    companion object {
        private val putPattern = Pattern.compile("@put:(\\{[^}]+?\\})", Pattern.CASE_INSENSITIVE)
        private val evalPattern =
            Pattern.compile("@get:\\{[^}]+?\\}|\\{\\{[\\w\\W]*?\\}\\}", Pattern.CASE_INSENSITIVE)
        private val regexPattern = Pattern.compile("\\$\\d{1,2}")
        private val JS_PATTERN =
            Pattern.compile("<js>([\\w\\W]*?)</js>|@js:([\\w\\W]*)", Pattern.CASE_INSENSITIVE)
    }
}
