package com.fongmi.hiker.service.parser;

import android.content.pm.PackageManager;
import android.text.TextUtils;
import android.util.Base64;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONException;
import com.alibaba.fastjson.JSONObject;
import com.fongmi.hiker.cache.HikerCache;
import com.fongmi.hiker.compat.HikerEnv;
import com.fongmi.hiker.compat.HikerFiles;
import com.fongmi.hiker.compat.HikerLog;
import com.fongmi.hiker.constants.JSONPreFilter;
import com.fongmi.hiker.constants.UAEnum;
import com.fongmi.hiker.model.MovieRule;
import com.fongmi.hiker.ui.home.model.ArticleList;
import com.fongmi.hiker.ui.home.model.ArticleListRule;
import com.fongmi.hiker.utils.HttpParser;
import com.fongmi.hiker.utils.StringUtil;
import com.fongmi.hiker.utils.Utils;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.ConsString;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.IdFunctionObject;
import org.mozilla.javascript.IdScriptableObject;
import org.mozilla.javascript.ImporterTopLevel;
import org.mozilla.javascript.JavaScriptException;
import org.mozilla.javascript.NativeArray;
import org.mozilla.javascript.NativeJavaObject;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Undefined;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;

/**
 * 海阔视界 JS 引擎（照搬自 hiker 的 service/parser/JSEngine）。
 *
 * <p>保留范围：脚本执行桥（Rhino 反射注入 102 个 API 的机制）、规则/预置规则解析、首页/详情解析、
 * 抓取（fetch/request/post 系列）、DOM（pdfh/pdfa/pd、xpath）、变量与结果回传。
 * 移除范围（webhtv 无对应宿主能力，或不适用电视端）：publish/ui、云剪贴板与规则导入服务、
 * 账号鉴权、下载、订阅、条目增删改这类界面操作、aes/rsa 加解密、m3u8 缓存下载、require 模块。
 */
public class JSEngine {
    static {
        ContextFactory.initGlobal(new ContextFactory() {
            @Override
            protected Context makeContext() {
                Context context = super.makeContext();
                context.setLanguageVersion(Context.VERSION_ES6);
                context.setOptimizationLevel(-1);
                return context;
            }
        });
    }

    private static final String TAG = "JSEngine";
    private Class clazz;
    private String allFunctions = "";
    private volatile static JSEngine engine;
    private Map<String, String> varMap = new HashMap<>();
    private Map<String, OnFindCallBack<?>> callbackMap = new ConcurrentHashMap<>();
    private Map<String, String> resCodeMap = new ConcurrentHashMap<>();
    /** 规则标题 -> 规则 JSON：require('hiker://page/xx') 要按当前规则查它的 pages 表。 */
    private final Map<String, String> ruleJsonMap = new ConcurrentHashMap<>();
    private String jsPlugin;
    private List<String> logs = new ArrayList<>();
    public static final String AES_DEFAULT_KEY = "1234567890kkkk";

    private boolean traceLog;
    private List<String> methodList;
    private List<ClassLoader> classloaders;

    private JSEngine() {
        this.clazz = JSEngine.class;
        methodList = new ArrayList<>();
        allFunctions = String.format(getAllFunctions(), clazz.getName()) +
                "\n var MY_UA = JSON.parse(getUaObject());" +
                "\n var MOBILE_UA =  MY_UA.mobileUa;" +
                "\n var PC_UA = MY_UA.pcUa" +
                "\n eval(getJsPlugin())" +
                // hiker 原实现靠 plugin.js 把 require 挂到 $ 上，仓库里没有这个文件，
                // 规则里普遍写 $.require('hiker://page/x')，这里直接补上同样的挂载
                "\n try { if (typeof $ !== 'undefined') { $.require = require; $.fetch = fetch; $.post = post; } } catch (e) {}";
        updateTraceLog();
        classloaders = new ArrayList<>();
    }

    public boolean isTraceLog() {
        return traceLog;
    }

    public void updateTraceLog() {
        traceLog = HikerEnv.isTraceLog();
    }

    public List<String> getLogs() {
        return logs;
    }

    public static JSEngine getInstance() {
        if (engine == null) {
            synchronized (JSEngine.class) {
                if (engine == null) {
                    engine = new JSEngine();
                }
            }
        }
        return engine;
    }

    public void parseStr(String input, String js, MovieRule movieRule, OnFindCallBack<String> callBack) {
        String callbackKey = HikerEnv.uuid();
        callbackMap.put(callbackKey, callBack);
        resCodeMap.put(callbackKey, input);
        try {
            runScript(getMyCallbackKey(callbackKey) + getMyType("string") + getMyRule(movieRule) + getMyJs(js), callbackKey);
        } catch (Exception e) {
            setError("运行出错：" + e.getMessage(), callbackKey, JSON.toJSON(movieRule));
            HikerLog.e(e, "parseStr: ");
        }
    }

    public void parseHome(String url, String input, ArticleListRule articleListRule, String js, Map<String, Object> injectMap, OnFindCallBack<List<ArticleList>> callBack) {
        String callbackKey = HikerEnv.uuid();
        callbackMap.put(callbackKey, callBack);
        resCodeMap.put(callbackKey, input);
        rememberRule(articleListRule);
        try {
            runScript("\n" + getMyRule(articleListRule)
                    + generateInjectMap(injectMap)
                    + generateMyParams(articleListRule.getParams())
                    + getMyType("home") + getMyCallbackKey(callbackKey) + getMyUrl(url) + getMyJs(js), callbackKey);
        } catch (Exception e) {
            setError("运行出错：" + e.getMessage(), callbackKey, JSON.toJSON(articleListRule));
            HikerLog.e(e, "parseHome: ");
        }
    }

    public void parsePreRule(ArticleListRule articleListRule) {
        parsePreRule(articleListRule, false);
    }

    public void parsePreRule(ArticleListRule articleListRule, boolean isCustomCatchError) {
        String callbackKey = HikerEnv.uuid();
        rememberRule(articleListRule);
        try {
            runScript(getMyCallbackKey(callbackKey) + getMyType("preHome")
                    + getMyRule(articleListRule)
                    + generateMyParams(articleListRule.getParams())
                    + articleListRule.getPreRule(), callbackKey);
        } catch (Exception e) {
            HikerLog.e(e, "parsePreRule: ");
            if (!isCustomCatchError) {
                setError("运行出错：" + e.getMessage(), callbackKey, JSON.toJSON(articleListRule));
            } else {
                throw e;
            }
        }
    }

    public String evalJS(String jsStr, String input) {
        return evalJS(jsStr, input, true);
    }

    public String evalJS(String jsStr, String input, boolean decodeConflict) {
        //运行js = allFunctions + js
        String ru = jsStr.contains("const my_rule = '") ? "" : getMyRule(null);
        String js = getMyInput(input) + ru + getMyType("eval") + getMyCallbackKey(HikerEnv.uuid());
        if (decodeConflict) {
            js = js + StringUtil.decodeConflictStr(jsStr);
        } else {
            js = js + jsStr;
        }
        js = allFunctions + "\n" + getReplaceJS(js);
        org.mozilla.javascript.Context rhino = org.mozilla.javascript.Context.enter();
        initRhino(rhino);
        try {
            Scriptable scope = rhino.initStandardObjects();
            ImporterTopLevel.init(rhino, scope, false);
            
            ScriptableObject.putProperty(scope, "javaContext", org.mozilla.javascript.Context.javaToJS(this, scope));//配置属性 javaContext:当前类JSEngine的上下文
            ScriptableObject.putProperty(scope, "javaLoader", org.mozilla.javascript.Context.javaToJS(clazz.getClassLoader(), scope));//配置属性 javaLoader:当前类的JSEngine的类加载器
            Object re = rhino.evaluateString(scope, js, clazz.getSimpleName(), 1, null);
            if (re instanceof String) {
                return (String) re;
            } else if (re instanceof Undefined) {
                return "undefined";
            } else {
                return re + "";
            }
        } catch (Exception e) {
            return "error:" + e.getMessage();
        } finally {
            org.mozilla.javascript.Context.exit();
        }
    }

    private void initRhino(org.mozilla.javascript.Context rhino) {
        rhino.setOptimizationLevel(-1);
        rhino.setLanguageVersion(200);
    }

    private void runScript(String js, String callbackKey) {
        runScript(js, callbackKey, false);
    }

    private void runScript(String js, String callbackKey, boolean isCustomCatchError) {
        String runJSStr = allFunctions + "\n" + getReplaceJS(js);//运行js = allFunctions + js
        org.mozilla.javascript.Context rhino = org.mozilla.javascript.Context.enter();
        initRhino(rhino);
        try {
            Scriptable scope = rhino.initStandardObjects();
            ImporterTopLevel.init(rhino, scope, false);
            
            ScriptableObject.putProperty(scope, "javaContext", org.mozilla.javascript.Context.javaToJS(this, scope));//配置属性 javaContext:当前类JSEngine的上下文
            ScriptableObject.putProperty(scope, "javaLoader", org.mozilla.javascript.Context.javaToJS(clazz.getClassLoader(), scope));//配置属性 javaLoader:当前类的JSEngine的类加载器
            rhino.evaluateString(scope, runJSStr, clazz.getSimpleName(), 1, null);
        } catch (Exception e) {
            if (!isCustomCatchError) {
                setError("JS编译出错：" + e.getMessage(), callbackKey, new JSONObject());
            } else {
                throw e;
            }
        } finally {
            org.mozilla.javascript.Context.exit();
            try {
                if (!StringUtil.isEmpty(callbackKey)) {
                    resCodeMap.remove(callbackKey);
                    callbackMap.remove(callbackKey);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    private String getMyJs(String js) {
        return js.replaceFirst("js:", "");
    }

    private String getMyInput(String input) {
        return "var input = '" + Utils.escapeJavaScriptString(input) + "';\n";
    }

    private String getMyCallbackKey(String callbackKey) {
        return "var CALLBACK_KEY = '" + callbackKey + "';\n";
    }

    private String getMyUrl(String url) {
        if (url == null) {
            url = "";
        }
        String url0 = Utils.escapeJavaScriptString(url);
        return "var MY_URL = '" + url0 + "';\n" + "var MY_HOME = '" + StringUtil.getHome(url0) + "';\n";
    }

    private String getMyType(String type) {
        return "var MY_TYPE = '" + type + "';\n";
    }

    public static String getMyRule(Object rule) {
        String ruleTitle = "";
        String displayName = null;
        if (rule instanceof ArticleListRule) {
            ruleTitle = ((ArticleListRule) rule).getTitle();
            displayName = ((ArticleListRule) rule).getDisplayName();
        } else if (rule instanceof MovieRule) {
            ruleTitle = ((MovieRule) rule).getTitle();
            displayName = ((MovieRule) rule).getDisplayName();
        }
        return "const my_rule = '" + Utils.escapeJavaScriptString(JSON.toJSONString(rule, JSONPreFilter.getSimpleFilter()))
                + "';\n const MY_RULE = JSON.parse(my_rule);\n " +
                (StringUtil.isNotEmpty(displayName) ? "const _displayName = '" + Utils.escapeJavaScriptString(displayName) + "';\n" : "") +
                "const MY_TICKET = '"
                + Utils.escapeJavaScriptString(generateTicket(ruleTitle)) + "';\n"
                + "eval(getJsLazyPlugin());\n";
    }

    private static String generateInjectMap(Map<String, Object> injectMap) {
        String js = "";
        if (injectMap == null) {
            return js;
        }
        for (Map.Entry<String, Object> entry : injectMap.entrySet()) {
            Object value = entry.getValue();
            js = js + "const " + entry.getKey() + " = ";
            if (value instanceof String) {
                js = js + "'" + Utils.escapeJavaScriptString((String) value) + "';\n";
            } else if (value == null) {
                js = js + "null;\n";
            } else if (value instanceof Integer || value instanceof Float || value instanceof Boolean) {
                js = js + value + ";\n";
            } else {
                js = js + "JSON.parse('" + Utils.escapeJavaScriptString(JSON.toJSONString(value)) + "');\n";
            }
        }
        return js;
    }

    private static String generateTicket(String ruleTitle) {
        if (StringUtil.isEmpty(ruleTitle)) {
            return ruleTitle;
        }
        String uuid = HikerEnv.uuid();
        HikerCache.put(uuid, ruleTitle);
        return uuid;
    }

    private static String getRuleTitle(String ticket) {
        if (StringUtil.isEmpty(ticket)) {
            return ticket;
        }
        try {
            return HikerCache.get(ticket);
        } catch (ExecutionException e) {
            e.printStackTrace();
            return ticket;
        }
    }

    private String generateMyParams(String params) {
        if (StringUtil.isEmpty(params)) {
            return "var MY_PARAMS = {};\n";
        }
        return "var _my_params = '" + Utils.escapeJavaScriptString(params) + "';\n var MY_PARAMS = JSON.parse(_my_params);\n";
    }

    public String generateMY(String var, String value) {
        if (value == null) {
            return "var " + var + " = null;\n";
        }
        return "var " + var + " = '" + Utils.escapeJavaScriptString(value) + "';\n";
    }

    private String getDomScripts(String s) {
        if (TextUtils.isEmpty(s)) {
            return "";
        }
        if (s.startsWith("[") || s.startsWith("{")) {
            return "";
        }
        Document doc = Jsoup.parse(s);
        if (doc == null) {
            return "";
        }
        Elements elements = doc.getElementsByTag("script");
        if (elements == null || elements.size() < 1) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Element element : elements) {
            if (sb.length() != 0)
                sb.append("\n");
            sb.append(wrapTryScript(element.html()));
        }
        return sb.toString();
    }

    private String wrapTryScript(String script) {
        return "try {" + script + "}catch(err){}";
    }

    @JSAnnotation(returnType = ReturnType.STRING, alias = "getCode")
    public String getResCode(@Parameter("callbackKey") Object callbackKey) {
        return resCodeMap.get((String) argsNativeObjectAdjust(callbackKey));
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String getUrl(@Parameter("urlKey") Object urlKey) {
        return (String) argsNativeObjectAdjust(urlKey);
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public Object getParam(@Parameter("key") Object key, @Parameter("defaultValue") Object defaultValue, @Parameter("urlKey") Object urlKey) {
        Map<String, String> paramsMap = HttpParser.getParamsByUrl((String) argsNativeObjectAdjust(urlKey));
        String k = (String) argsNativeObjectAdjust(key);
        if (isUndefined(defaultValue)) {
            defaultValue = Undefined.instance;
        }
        return paramsMap.containsKey(k) ? StringUtil.decodeConflictStr(paramsMap.get(k)) : defaultValue;
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String getJsPlugin() {
        if (jsPlugin == null) {
            jsPlugin = HikerEnv.assetString("Hikerurl.js");
        }
        return jsPlugin;
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String getVar(@Parameter("o") Object o, @Parameter("defaultVal") Object defaultVal) {
        Object res = argsNativeObjectAdjust(o);
        Object val = "";
        if (defaultVal != null) {
            val = argsNativeObjectAdjust(defaultVal);
        }
        if (val == null || isUndefined(val)) {
            val = "";
        }
        if (!(res instanceof String)) {
            return (String) val;
        }
        String name = (String) res;
        if (varMap.containsKey(name)) {
            HikerLog.d("getVar: " + name + "===" + varMap.get(name));
            return varMap.get(name);
        }
        return (String) val;
    }

    private boolean isUndefined(Object input) {
        if ("undefined".equals(input)) {
            return true;
        }
        return Undefined.isUndefined(input);
    }

    public void putVar(Object o) {
        putVar(o, null);
    }

    @JSAnnotation
    public void putVar(@Parameter("o") Object o, @Parameter("o2") Object o2) {
        Object res = argsNativeObjectAdjust(o);
        Object oo2 = argsNativeObjectAdjust(o2);
        if (oo2 != null && !isUndefined(oo2) && res instanceof String) {
            if (!(oo2 instanceof String)) {
                oo2 = JSON.toJSONString(oo2);
            }
            putVar2(res, oo2);
            return;
        }
        if (!(res instanceof JSONObject)) {
            return;
        }
        JSONObject map = (JSONObject) res;
        varMap.put(map.getString("key"), map.getString("value"));
    }

    @JSAnnotation
    public void clearVar(@Parameter("o") Object o) {
        Object oo1 = argsNativeObjectAdjust(o);
        if (!(oo1 instanceof String)) {
            return;
        }
        String str = (String) oo1;
        varMap.remove(str);
    }

    @JSAnnotation
    public void putVar2(@Parameter("o1") Object o1, @Parameter("o2") Object o2) {
        Object oo1 = argsNativeObjectAdjust(o1);
        Object oo2 = argsNativeObjectAdjust(o2);
        if (!(oo1 instanceof String)) {
            return;
        }
        if (!(oo2 instanceof String)) {
            oo2 = JSON.toJSONString(oo2);
        }
        String str = (String) oo1;
        if (StringUtil.isEmpty(str)) {
            return;
        }
        String code = (String) oo2;
        varMap.put(str, code);
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String base64Decode(@Parameter("o1") Object o1) {
        Object oo1 = argsNativeObjectAdjust(o1);
        if (!(oo1 instanceof String)) {
            return "";
        }
        return new String(Base64.decode((String) oo1, Base64.NO_WRAP));
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String base64Encode(@Parameter("o1") Object o1) {
        Object oo1 = argsNativeObjectAdjust(o1);
        if (!(oo1 instanceof String)) {
            return "";
        }
        return new String(Base64.encode(((String) oo1).getBytes(), Base64.NO_WRAP));
    }

    @JSAnnotation(alias = "refresh")
    public void toast(@Parameter("str") Object str) throws Exception {
        String msg = (String) argsNativeObjectAdjust(str);
        HikerEnv.toast(msg);
    }

    @JSAnnotation
    public void setStrResult(@Parameter("o") Object o, @Parameter("callbackKey") Object callbackKey, @Parameter("ruleKey") Object ruleKey) {
        Object res = argsNativeObjectAdjust(o);
        Object rule = argsNativeObjectAdjust(ruleKey);
        String movieTitle = ((JSONObject) rule).getString("title");
        String callbackStr = (String) argsNativeObjectAdjust(callbackKey);
        OnFindCallBack onFindCallBack = callbackMap.get(callbackStr);
        if (onFindCallBack == null) {
            return;
        }
        callbackMap.remove(callbackStr);
        if (!(res instanceof String)) {
            onFindCallBack.showErr(movieTitle + "---解析失败！请检查规则");
            return;
        }
        try {
            onFindCallBack.onSuccess((String) res);
        } catch (Exception e) {
            e.printStackTrace();
            onFindCallBack.showErr(movieTitle + "---解析失败！请检查规则");
        }
    }

    @JSAnnotation
    public void setError(@Parameter("o") Object o, @Parameter("callbackKey") Object callbackKey,
                         @Parameter("ruleKey") Object ruleKey) {
        Object res = argsNativeObjectAdjust(o);
        String re = describeError(res);
        Object rule = argsNativeObjectAdjust(ruleKey);
        HikerLog.e("setError: %s", re);
        String callbackStr = (String) argsNativeObjectAdjust(callbackKey);
        OnFindCallBack onFindCallBack = callbackMap.get(callbackStr);
        String msg = "解析失败！";
        if (rule instanceof JSONObject) {
            String ruleTitle = ((JSONObject) rule).getString("title");
            if (StringUtil.isNotEmpty(ruleTitle)) msg = ruleTitle + msg;
        }
        msg = msg + re;
        if (onFindCallBack == null) {
            HikerEnv.toast(msg);
            return;
        }
        callbackMap.remove(callbackStr);
        onFindCallBack.showErr(msg);
    }

    /** Java 侧直接报错的入口（异常兜底），与 JS 的 setError 走同一条提示链路。 */
    private void setError(String msg, String callbackKey, Object rule) {
        HikerLog.e("%s", msg);
        OnFindCallBack onFindCallBack = callbackMap.get(callbackKey);
        if (onFindCallBack == null) return;
        callbackMap.remove(callbackKey);
        onFindCallBack.showErr(msg);
    }

    private String describeError(Object res) {
        String re;
        if (res instanceof JavaScriptException) {
            JavaScriptException e = (JavaScriptException) res;
            re = "\n来源：" + e.sourceName() + "\n代码：" + e.lineSource() + "\n行数：" + e.lineNumber() + "\n详情：" + res;
        } else if (res instanceof RhinoException) {
            RhinoException e = (RhinoException) res;
            re = "\n来源：" + e.sourceName() + "\n代码：" + e.lineSource() + "\n行数：" + e.lineNumber() + "\n详情：" + res;
        } else if (res instanceof IdScriptableObject) {
            IdScriptableObject o = (IdScriptableObject) res;
            re = "\n来源：" + o.get("fileName") + "\n代码：" + o.get("lineSource") + "\n行数：" + o.get("lineNumber") + "\n详情：" + res;
        } else if (res instanceof Exception) {
            re = ((Exception) res).getMessage();
        } else {
            re = String.valueOf(res);
        }
        if (re != null && re.length() > 2000) re = re.substring(0, 2000) + "...文本过长被截断";
        return re;
    }

    @JSAnnotation
    public void log(@Parameter("o") Object o, @Parameter("ruleKey") Object ruleKey) {
        if (!traceLog) {
            return;
        }
        Object res = argsNativeObjectAdjust(o);
        Object rule = argsNativeObjectAdjust(ruleKey);
        String log;
        String time = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(new java.util.Date());
        String msg;
        if (res instanceof String) {
            msg = (String) res;
        } else {
            msg = JSON.toJSONString(res);
        }
        if (rule == null || isUndefined(rule)) {
            log = String.format("%s: %s", time, msg);
        } else {
            if (rule instanceof JSONObject) {
                String movieTitle = ((JSONObject) rule).getString("title");
                if (StringUtil.isEmpty(movieTitle)) {
                    log = String.format("%s: %s", time, msg);
                } else {
                    log = String.format("%s: %s: %s", time, movieTitle, msg);
                }
            } else {
                log = String.format("%s: %s", time, msg);
            }
        }
        if (logs.size() >= 10000) {
            logs.remove(0);
        }
        logs.add(log);
    }

    @JSAnnotation
    public void setResult(@Parameter("o") Object o, @Parameter("callbackKey") Object callbackKey,
                          @Parameter("ruleKey") Object ruleKey, @Parameter("typeKey") Object typeKey) {
        // 阶段1 只接首页/分类结果；search、lastChapter 回调待阶段2补
        callbackHomeResult(o, callbackKey, ruleKey, true);
    }

    @JSAnnotation
    public void setHomeResult(@Parameter("o") Object o, @Parameter("callbackKey") Object callbackKey
            , @Parameter("ruleKey") Object ruleKey, @Parameter("typeKey") Object typeKey) {
        callbackHomeResult(o, callbackKey, ruleKey, true);
    }

    private ArticleList convertToArticleList(JSONObject jsonObject) {
        ArticleList searchResult = new ArticleList();
        searchResult.setTitle(jsonObject.getString("title"));
        if (jsonObject.containsKey("img")) {
            searchResult.setPic(jsonObject.getString("img"));
        } else if (jsonObject.containsKey("pic")) {
            searchResult.setPic(jsonObject.getString("pic"));
        } else {
            searchResult.setPic(jsonObject.getString("pic_url"));
        }
        searchResult.setDesc(jsonObject.getString("desc"));
        if (jsonObject.containsKey("content")) {
            searchResult.setContent(jsonObject.getString("content"));
        }
        try {
            searchResult.setUrl(jsonObject.getString("url"));
        } catch (Exception e) {
            e.printStackTrace();
        }
        if (jsonObject.containsKey("extra")) {
            Object extra = jsonObject.get("extra");
            if (extra instanceof String) {
                searchResult.setExtra((String) extra);
            } else if (extra == null) {
                searchResult.setExtra(null);
            } else {
                searchResult.setExtra(JSON.toJSONString(extra));
            }
        }

        if (!TextUtils.isEmpty(jsonObject.getString("col_type"))) {
            searchResult.setType(jsonObject.getString("col_type"));
        }
        return searchResult;
    }

    private void callbackHomeResult(Object o, Object callbackKey, Object ruleKey, boolean reCallback) {
        Object res = argsNativeObjectAdjust(o);
        String callbackStr = (String) argsNativeObjectAdjust(callbackKey);
        OnFindCallBack onFindCallBack = callbackMap.get(callbackStr);
        if (onFindCallBack == null) {
            return;
        }

        if (!(res instanceof JSONObject)) {
            if (res instanceof JSONArray) {
                JSONObject object = new JSONObject();
                object.put("data", res);
                callbackHomeResult(object, callbackKey, ruleKey, reCallback);
                return;
            }
            onFindCallBack.showErr("---分类结果解析失败！请检查规则：setHomeResult is not JSONObject");
            callbackMap.remove(callbackStr);
            return;
        }
        try {
            JSONArray array = ((JSONObject) res).getJSONArray("data");
            List<ArticleList> results = new ArrayList<>();
            for (int i = 0; i < array.size(); i++) {
                try {
                    JSONObject jsonObject = array.getJSONObject(i);
                    if (jsonObject == null) {
                        continue;
                    }
                    results.add(convertToArticleList(jsonObject));
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
            onFindCallBack.onSuccess(results);
        } catch (Exception e) {
            e.printStackTrace();
            //reCallback：是否允许再次回调，避免两个callback之间循环调用
            onFindCallBack.showErr("---分类结果解析失败！请检查规则：" + e.getMessage());
        }
        callbackMap.remove(callbackStr);
    }

    @JSAnnotation
    public void confirm(@Parameter("ev") Object o) {
        Object obj = argsNativeObjectAdjust(o);
        if (!(obj instanceof JSONObject)) return;
        JSONObject json = (JSONObject) obj;
        HikerEnv.confirm(json.getString("title"), json.getString("content"), ok -> {
            String js = ok ? json.getString("confirm") : json.getString("cancel");
            if (StringUtil.isNotEmpty(js)) HikerLog.d("confirm 回调暂存，待接 JS 执行：%s", js);
        });
    }

    public List<String> getMethodList() {
        return methodList;
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String request(@Parameter("url") String url, @Parameter("options") Object options, @Parameter("ruleKey") Object ruleKey) {
        Object op = generateRequestOptions(options);
        return fetch(url, op, ruleKey);
    }

    private Object generateRequestOptions(Object options) {
        if (options != null && !isUndefined(options)) {
            Map op = (Map) argsNativeObjectAdjust(options);
            Map<String, String> headerMap = (Map<String, String>) op.get("headers");
            if (headerMap == null) {
                headerMap = (Map<String, String>) op.get("header");
            }
            if (headerMap == null) {
                headerMap = new HashMap<>();
                op.put("headers", headerMap);
            }
            if (!headerMap.containsKey("User-Agent")) {
                headerMap.put("User-Agent", UAEnum.MOBILE.getContent());
            }
            return op;
        } else {
            Map op = new HashMap<>();
            Map<String, String> headerMap = new HashMap<>();
            headerMap.put("User-Agent", UAEnum.MOBILE.getContent());
            op.put("headers", headerMap);
            return op;
        }
    }

    private Object generateHeadersOptions(Object options) {
        if (options != null && !isUndefined(options)) {
            Map op = (Map) argsNativeObjectAdjust(options);
            op.put("withHeaders", true);
            return op;
        } else {
            Map op = new HashMap<>();
            op.put("withHeaders", true);
            return op;
        }
    }

    public Object generateRangeHeadersOptions(Object options, int range) {
        if (options != null && !isUndefined(options)) {
            Map op = (Map) argsNativeObjectAdjust(options);
            Map<String, String> headerMap = (Map<String, String>) op.get("headers");
            if (headerMap == null) {
                headerMap = (Map<String, String>) op.get("header");
            }
            if (headerMap == null) {
                headerMap = new HashMap<>();
                headerMap.put("Range", "bytes=0-" + range);
                op.put("headers", headerMap);
            } else {
                headerMap.put("Range", "bytes=0-" + range);
            }
            return op;
        } else {
            Map op = new HashMap<>();
            Map<String, String> headerMap = new HashMap<>();
            headerMap.put("Range", "bytes=0-" + range);
            op.put("headers", headerMap);
            return op;
        }
    }

    private Object generateOnlyHeadersOptions(Object options) {
        if (options != null && !isUndefined(options)) {
            Map op = (Map) argsNativeObjectAdjust(options);
            op.put("onlyHeaders", true);
            return op;
        } else {
            Map op = new HashMap<>();
            op.put("onlyHeaders", true);
            return op;
        }
    }

    public String fetchWithHeaders(String url, Object options, Object ruleKey) {
        return fetch(url, generateHeadersOptions(options), ruleKey);
    }

    public String fetchOnlyHeaders(String url, Object options, Object ruleKey) {
        return fetch(url, generateOnlyHeadersOptions(options), ruleKey);
    }

    public String fetchWithHeadersInterceptor(String url, Object options, Object ruleKey, HttpHelper.HeadersInterceptor interceptor) {
        return fetch0(url, generateHeadersOptions(options), ruleKey, interceptor);
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String post(String url, Object options, Object ruleKey) {
        return post0(url, options, ruleKey, false);
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String postRequest(String url, Object options, Object ruleKey) {
        return post0(url, options, ruleKey, true);
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String buildUrl(String url, Object options) {
        String body = HttpHelper.buildParamStr((JSONObject) argsNativeObjectAdjust(options));
        if (url == null || url.isEmpty() || isUndefined(url)) {
            return body;
        } else if (url.contains("?")) {
            return url + "&" + body;
        }
        return url + "?" + body;
    }

    private String post0(String url, Object options, Object ruleKey, boolean request) {
        options = argsNativeObjectAdjust(options);
        if (isUndefined(options)) {
            options = null;
        }
        Map<String, Object> op = null;
        if (options != null) {
            op = HttpHelper.generatePostOps((Map<String, Object>) options);
        }
        if (request) {
            return fetch(url, generateRequestOptions(op), ruleKey);
        }
        return fetch(url, op, ruleKey);
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String fetch(@Parameter("url") String url, @Parameter("options") Object options, @Parameter("ruleKey") Object ruleKey) {
        return fetch0(url, options, ruleKey, null);
    }

    private String fetch0(@Parameter("url") String url, @Parameter("options") Object options,
                          @Parameter("ruleKey") Object ruleKey, HttpHelper.HeadersInterceptor headersInterceptor) {
        try {
            if (StringUtil.isEmpty(url)) {
                return "";
            }
            Map<String, Object> op = options == null || isUndefined(options) ? null : (Map<String, Object>) argsNativeObjectAdjust(options);
            return HttpHelper.fetch(url, op, headersInterceptor, (path, toHex) -> {
                Object rule = argsNativeObjectAdjust(ruleKey);
                return fetchByHiker(path, rule, toHex);
            });
        } catch (Throwable e) {
            HikerLog.e(e);
            return "";
        }
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String fetchCookie(@Parameter("url") String url, @Parameter("options") Object options, @Parameter("ruleKey") Object ruleKey) {
        try {
            Map op;
            if (options == null || isUndefined(options)) {
                op = new HashMap<>();
            } else {
                op = (Map) argsNativeObjectAdjust(options);
            }
            op.put("withHeaders", true);
            String result = fetch(url, op, ruleKey);
            JSONObject jsonObject = JSON.parseObject(result);
            if (jsonObject.containsKey("headers")) {
                JSONObject jsonObject1 = jsonObject.getJSONObject("headers");
                JSONArray cookies = jsonObject1.getJSONArray("set-cookie");
                if (cookies == null) {
                    cookies = jsonObject1.getJSONArray("set-Cookie");
                }
                if (cookies == null) {
                    cookies = jsonObject1.getJSONArray("Set-Cookie");
                }
                if (cookies == null) {
                    return "";
                } else {
                    return cookies.toJSONString();
                }
            }
            return "";
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return "";
    }

    @JSAnnotation(returnType = ReturnType.STRING, alias = "pdfh")
    public String parseDomForHtml(@Parameter("o1") Object o1, @Parameter("o2") Object o2) {
        Object oo1 = argsNativeObjectAdjust(o1);
        Object oo2 = argsNativeObjectAdjust(o2);
        if (!(oo1 instanceof String) || !(oo2 instanceof String)) {
            return "";
        }
        String html = (String) oo1;
        String rule = (String) oo2;
        return CommonParser.parseDomForUrl(html, rule, "");
    }

    @JSAnnotation(returnType = ReturnType.JSON, alias = "pdfa")
    public String parseDomForArray(@Parameter("o1") Object o1, @Parameter("o2") Object o2) {
        Object oo1 = argsNativeObjectAdjust(o1);
        Object oo2 = argsNativeObjectAdjust(o2);
        if (!(oo1 instanceof String) || !(oo2 instanceof String)) {
            return "";
        }
        String html = (String) oo1;
        String rule = (String) oo2;
        return JSON.toJSONString(CommonParser.parseDomForList(html, rule));
    }

    @JSAnnotation(returnType = ReturnType.STRING, alias = "pd")
    public String parseDom(@Parameter("o1") Object o1, @Parameter("o2") Object o2, @Parameter("urlKey") Object urlKey) {
        Object oo1 = argsNativeObjectAdjust(o1);
        Object oo2 = argsNativeObjectAdjust(o2);
        if (!(oo1 instanceof String) || !(oo2 instanceof String)) {
            return "";
        }
        String html = (String) oo1;
        String rule = (String) oo2;
        return CommonParser.parseDomForUrl(html, rule, (String) argsNativeObjectAdjust(urlKey));
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String getUaObject() {
        JSONObject jsonObject = new JSONObject();
        jsonObject.put("mobileUa", UAEnum.MOBILE.getContent());
        jsonObject.put("pcUa", UAEnum.PC.getContent());
        return jsonObject.toJSONString();
    }

    @JSAnnotation(returnType = ReturnType.Num)
    public String getAppVersion() {
        int myVersion = 0;

        try {
            PackageManager packageManager = HikerEnv.app().getPackageManager();
            String packageName = HikerEnv.app().getPackageName();
            myVersion = packageManager.getPackageInfo(packageName, 0).versionCode;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return String.valueOf(myVersion);
    }

    @JSAnnotation(returnType = ReturnType.BOOL)
    public String isLogin() {
        return Boolean.TRUE.toString();
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String getIP() {
        return HikerEnv.ip();
    }

    @JSAnnotation(returnType = ReturnType.STRING)
    public String md5(@Parameter("c") Object c) throws Exception {
        return StringUtil.md5(tryGetString(c));
    }

    @JSAnnotation(returnType = ReturnType.OBJECT)
    public Object xpath(@Parameter("html") String html, @Parameter("exp") String exp) throws Exception {
        DocumentBuilderFactory domFactory = DocumentBuilderFactory.newInstance();
        domFactory.setNamespaceAware(true); // never forget this!
        DocumentBuilder builder = domFactory.newDocumentBuilder();
        org.w3c.dom.Document doc = builder.parse(new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
        XPath xPath = XPathFactory.newInstance().newXPath();
        return xPath.evaluate(exp, doc);
    }

    @JSAnnotation(returnType = ReturnType.JSON, alias = "xpa")
    public String xpathArray(@Parameter("html") String html, @Parameter("exp") String exp) throws Exception {
        DocumentBuilderFactory domFactory = DocumentBuilderFactory.newInstance();
        domFactory.setNamespaceAware(true); // never forget this!
        DocumentBuilder builder = domFactory.newDocumentBuilder();
        org.w3c.dom.Document doc = builder.parse(new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
        XPath xPath = XPathFactory.newInstance().newXPath();
        Object result = xPath.evaluate(exp, doc, XPathConstants.NODESET);
        NodeList nodes = (NodeList) result;
        List<String> list = new ArrayList<>();
        try {
            for (int i = 0; i < nodes.getLength(); i++) {
                list.add(nodes.item(i).getNodeValue());
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return JSON.toJSONString(list);
    }

    /** 照搬 hiker：JS 整体套 try/catch，出错走 setError，避免一条规则报错就整页空白。 */
    private String getReplaceJS(String js) {
        if (StringUtil.isNotEmpty(js)) {
            js = js.replace("if (b != null && b.length() > 0) {", "if (b != null && b.length > 0) {");
            return "try{\n" + js + "\n}catch(e){\nsetError(e);\n}";
        }
        return js;
    }

    private String getAllFunctions() {
        String funcStr = " var ScriptAPI = java.lang.Class.forName(\"%s\", true, javaLoader);\n";
        Class cls = this.getClass();
        for (Method method : cls.getDeclaredMethods()) {
            JSAnnotation an = method.getAnnotation(JSAnnotation.class);
            if (an == null) continue;
            funcStr = getFunctionStr(funcStr, an.returnType(), an.alias(), method);
        }
        return funcStr;
    }

    private String getFunctionStr(String funcStr, ReturnType type, String alias, Method method) {
        String functionName = method.getName();
        String paramsTypeString = "";//获取function的参数类型
        String paramsNameString = "";//获取function的参数名称
        String paramsNameInvokeString = "";
        Class[] parmTypeArray = method.getParameterTypes();

        if (parmTypeArray.length > 0) {
            String[] parmStrArray = new String[parmTypeArray.length];
            String[] parmNameArray = new String[parmTypeArray.length];
            for (int i = 0; i < parmTypeArray.length; i++) {
                parmStrArray[i] = parmTypeArray[i].getName();
                parmNameArray[i] = "param" + i;
            }
            paramsTypeString = String.format(",[%s]", TextUtils.join(",", parmStrArray));
            paramsNameString = TextUtils.join(",", parmNameArray);
            paramsNameInvokeString = "," + paramsNameString;
        }

        StringBuilder paramCheck = new StringBuilder();

        Annotation[][] parameterAnnotations = method.getParameterAnnotations();
        for (int i = 0; i < parameterAnnotations.length; i++) {
            for (Annotation annotation : parameterAnnotations[i]) {
                if (Parameter.class.equals(annotation.annotationType())) {
                    Parameter parameter = (Parameter) annotation;
                    String parameterName = parameter.value();
                    switch (parameterName) {
                        case "callbackKey":
                            paramCheck.append("param").append(i).append(" = CALLBACK_KEY;\n");
                            break;
                        case "ruleKey":
                            paramCheck.append("param").append(i).append(" = MY_RULE;\n");
                            break;
                        case "urlKey":
                            paramCheck.append("param").append(i).append(" = ").append("param").append(i).append(" || MY_URL;\n");
                            break;
                        case "ruleStrKey":
                            paramCheck.append("param").append(i).append(" = my_rule;\n");
                            break;
                        case "ruleTitleKey":
                            paramCheck.append("param").append(i).append(" = MY_TICKET;\n");
                            break;
                        case "typeKey":
                            paramCheck.append("param").append(i).append(" = MY_TYPE;\n");
                            break;
                        case "evalKey":
                            paramCheck.append("param").append(i).append(" = eval;\n");
                            break;
                    }
                    String defaultValue = parameter.defaultValue();
                    if (StringUtil.isNotEmpty(defaultValue)) {
                        defaultValue = Utils.escapeJavaScriptString(defaultValue);
                        paramCheck.append("param").append(i).append(" = ").append("param").append(i).append(" || \"").append(defaultValue).append("\";\n");
                    }
                    int defaultInt = parameter.defaultInt();
                    if (defaultInt >= 0) {
                        paramCheck.append("param").append(i).append(" = ").append("param").append(i).append(" || ").append(defaultInt).append(";\n");
                    }
                }
            }
        }

        Class returnType = method.getReturnType();
        String returnStr = returnType.getSimpleName().equals("void") ? "" : "return";//是否有返回值

        String methodStr = String.format(" var method_%s = ScriptAPI.getMethod(\"%s\"%s);\n", functionName, functionName, paramsTypeString);
        String functionStr = "";
        if (type == ReturnType.STRING) {
            //返回字符串
            functionStr = String.format(
                    " function %s(%s){\n" +
                            paramCheck.toString() +
                            "    var retStr = method_%s.invoke(javaContext%s);\n" +
                            "    return retStr == null ? retStr : retStr + '';\n" +
                            " }\n", functionName, paramsNameString, functionName, paramsNameInvokeString);
        } else if (type == ReturnType.JSON) {
            //返回对象
            functionStr = String.format(
                    " function %s(%s){\n" +
                            paramCheck.toString() +
                            "    var retStr = method_%s.invoke(javaContext%s);\n" +
                            "    return JSON.parse(retStr);\n" +
                            " }\n", functionName, paramsNameString, functionName, paramsNameInvokeString);
        } else if (type == ReturnType.OBJECT) {
            //返回JS原生对象
            functionStr = String.format(
                    " function %s(%s){\n" +
                            paramCheck.toString() +
                            "    return method_%s.invoke(javaContext%s);\n" +
                            " }\n", functionName, paramsNameString, functionName, paramsNameInvokeString);
        } else if (type == ReturnType.BOOL) {
            //返回布尔类型
            functionStr = String.format(
                    " function %s(%s){\n" +
                            paramCheck.toString() +
                            "    var retStr = method_%s.invoke(javaContext%s);\n" +
                            "    return retStr + '' == 'true';\n" +
                            " }\n", functionName, paramsNameString, functionName, paramsNameInvokeString);
        } else if (type == ReturnType.Num) {
            //返回整型
            functionStr = String.format(
                    " function %s(%s){\n" +
                            paramCheck.toString() +
                            "    var retStr = method_%s.invoke(javaContext%s);\n" +
                            "    return parseInt(retStr);\n" +
                            " }\n", functionName, paramsNameString, functionName, paramsNameInvokeString);
        } else {
            //非返回对象
            functionStr = String.format(
                    " function %s(%s){\n" +
                            paramCheck.toString() +
                            "    %s method_%s.invoke(javaContext%s);\n" +
                            " }\n", functionName, paramsNameString, returnStr, functionName, paramsNameInvokeString);
        }
        String js = funcStr + methodStr + functionStr;
        methodList.add(functionName);
        if (StringUtil.isNotEmpty(alias)) {
            js = js + String.format("\nvar %s = %s;", alias, functionName);
            methodList.add(alias);
        }
        return js;
    }


    /** 记住当前规则的 pages 表，供 require('hiker://page/xx') 使用。 */
    private void rememberRule(ArticleListRule rule) {
        if (rule == null || StringUtil.isEmpty(rule.getTitle()) || StringUtil.isEmpty(rule.getPages())) return;
        ruleJsonMap.put(rule.getTitle(), JSON.toJSONString(rule));
    }

    /**
     * 照搬 hiker 的 require 语义：hiker://page/xx 取当前规则 pages 里 path 相同的那条 JS，
     * 其它 hiker://files / assets / 本地文件取文件内容，http 地址直接抓取源码，
     * 最后都用 JS 的 eval（由注解注入 evalKey）执行，返回值就是 eval 的完成值（规则常写成 $.exports = xxx）。
     */
    @JSAnnotation(returnType = ReturnType.OBJECT)
    public Object require(@Parameter("c") Object c, @Parameter("options") Object options,
                          @Parameter("ruleTitleKey") Object r, @Parameter("evalKey") Object obj) throws Exception {
        String url = getString(c);
        HikerLog.d("require url=%s rule=%s", url, getString(r));
        if (StringUtil.isEmpty(url)) throw new Exception("require 地址为空");
        String code;
        if (url.startsWith("hiker://page/")) {
            code = pageRule(getRuleTitle(getString(r)), url);
        } else if (url.startsWith("hiker://") || url.startsWith("file://")) {
            Object fetched = fetchByHiker(url, null, false);
            code = fetched instanceof String ? (String) fetched : "";
        } else if (url.startsWith("http")) {
            Map<String, Object> op = null;
            Object adjusted = argsNativeObjectAdjust(options);
            if (adjusted instanceof Map) op = (Map<String, Object>) adjusted;
            code = HttpHelper.fetch(url, op, null, (path, toHex) -> false);
        } else {
            throw new Exception("require 地址不支持：" + url);
        }
        if (StringUtil.isEmpty(code)) throw new Exception("require 内容为空：" + url);
        if (code.startsWith("js:")) code = code.substring(3);
        return evalWithEvalFunction(obj, code);
    }

    /** 在 JS 的 eval 上执行代码（拿完成值，不落全局作用域）。 */
    private Object evalWithEvalFunction(Object evalObj, String code) throws Exception {
        Context context = Context.getCurrentContext();
        Scriptable scope = ((IdFunctionObject) evalObj).getParentScope();
        return ((IdFunctionObject) evalObj).call(context, scope, scope, new Object[]{code});
    }

    /** 从规则的 pages 表里按 path 取子规则体（对应 hiker 的 PageParser.parsePageRule）。 */
    private String pageRule(String ruleTitle, String url) throws Exception {
        String json = StringUtil.isEmpty(ruleTitle) ? null : ruleJsonMap.get(ruleTitle);
        if (StringUtil.isEmpty(json)) throw new Exception("找不到小程序「" + ruleTitle + "」，无法 require：" + url);
        String path = url.substring("hiker://page/".length());
        int index = path.indexOf('?');
        if (index >= 0) path = path.substring(0, index);
        index = path.indexOf(';');
        if (index >= 0) path = path.substring(0, index);
        com.alibaba.fastjson.JSONObject rule = JSON.parseObject(json);
        com.alibaba.fastjson.JSONArray pages = rule.getJSONArray("pages");
        if (pages == null) throw new Exception("「" + ruleTitle + "」没有 pages 表，无法 require：" + url);
        for (int i = 0; i < pages.size(); i++) {
            com.alibaba.fastjson.JSONObject page = pages.getJSONObject(i);
            if (page == null) continue;
            if (path.equals(page.getString("path"))) {
                HikerLog.d("require page hit rule=%s path=%s", ruleTitle, path);
                return page.getString("rule");
            }
        }
        throw new Exception("「" + ruleTitle + "」里没有 page「" + path + "」");
    }

    private Object fetchByHiker(String url, Object rule, boolean toHex) {
        if (url.startsWith("hiker://files/") || url.startsWith("file://")) {
            String filePath = getFilePath(url);
            File file = new File(filePath);
            if (!file.exists()) return "";
            if (toHex) return StringUtil.bytesToHexString(HikerFiles.bytesOf(filePath));
            return HikerFiles.read(filePath);
        }
        if (url.startsWith("hiker://assets/")) return HikerEnv.assetString(url.substring("hiker://assets/".length()));
        // hiker://empty 等私有协议由 JS 侧自行处理；这里返回 false 让 fetch 正常发请求
        return false;
    }

    public static String getFilePath(String filePath) {
        return HikerFiles.path(filePath);
    }

    public static String getFilesDir() {
        return HikerEnv.filesRoot().getAbsolutePath() + File.separator;
    }

    public static String getJsDir() {
        return new File(HikerEnv.rulesRoot(), "js").getAbsolutePath() + File.separator;
    }

    public static boolean inJsDir(String path) {
        return path != null && path.contains(getJsDir());
    }

    private String getString(Object input) {
        Object res = argsNativeObjectAdjust(input);
        if (res instanceof String) {
            return (String) res;
        }
        return null;
    }

    private String tryGetString(Object input) throws Exception {
        Object res = argsNativeObjectAdjust(input);
        if (res instanceof String) {
            return (String) res;
        } else {
            throw new Exception("参数类型只能是字符串");
        }
    }

    private Object argsNativeObjectAdjust(Object input) {
        return argsNativeObjectAdjust(input, false);
    }

    private Object argsNativeObjectAdjust(Object input, boolean forParam) {
        if (isUndefined(input)) {
            return input;
        }
        if (input instanceof NativeObject) {
            JSONObject bodyJson = new JSONObject();
            NativeObject nativeBody = (NativeObject) input;
            for (Object key : nativeBody.keySet()) {
                Object value = nativeBody.get(key);
                if (!forParam || !"param".equals(key)) {
                    value = argsNativeObjectAdjust(value, forParam);
                }
                try {
                    bodyJson.put((String) key, value);
                } catch (JSONException e) {
                    e.printStackTrace();
                }
            }
            return bodyJson;
        }
        if (input instanceof NativeArray) {
            JSONArray jsonArray = new JSONArray();
            NativeArray nativeArray = (NativeArray) input;
            for (int i = 0; i < nativeArray.size(); i++) {
                Object value = nativeArray.get(i);
                value = argsNativeObjectAdjust(value, forParam);
                jsonArray.add(value);
            }

            return jsonArray;
        }

        if (input instanceof ConsString) {
            return input.toString();
        }

        if (input instanceof NativeJavaObject) {
            return input.toString();
        }
        return input;
    }

    private boolean isJsCode(String code) {
        if (StringUtil.isEmpty(code)) {
            return false;
        }
        code = code.trim();
        String[] notJsCode1 = new String[]{"<!DOCTYPE", "<html", "<?xml"};
        for (String s : notJsCode1) {
            if (code.startsWith(s)) {
                return false;
            }
        }
        String[] notJsCode2 = new String[]{"</html>", "</rss>"};
        for (String s : notJsCode2) {
            if (code.endsWith(s)) {
                return false;
            }
        }
        String[] jsKey = new String[]{"var ", "let ", "function", "eval(", "call(", "eval (", "call (", " => ", ")=>"};
        for (String s : jsKey) {
            if (code.contains(s)) {
                return true;
            }
        }
        if (methodList != null) {
            for (String s : methodList) {
                if (code.contains(s)) {
                    return true;
                }
            }
        }
        return false;
    }
    public interface OnFindCallBack<T> {
        void onSuccess(T data);

        void onUpdate(String action, String data);

        void showErr(String msg);
    }

    @Target(value = ElementType.METHOD)
    @Retention(value = RetentionPolicy.RUNTIME)
    public @interface JSAnnotation {
        ReturnType returnType() default ReturnType.VOID;

        String alias() default "";
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.PARAMETER)
    public @interface Parameter {
        String value() default "";

        String defaultValue() default "";

        int defaultInt() default -1;
    }

    public enum ReturnType {
        VOID, STRING, JSON, BOOL, Num, OBJECT
    }
}
