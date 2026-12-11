package com.fongmi.android.tv.reader.source;

import org.mozilla.javascript.ClassShutter;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

import java.util.Map;

/**
 * 书源 JS 运行时。
 *
 * <p>Legado 大量书源用 JS 拼 URL、解 JSON、处理重定向。这里用 Rhino 只提供受限 API：
 * 网络、编码、摘要、时间、HTML 处理；不开放文件、进程、反射。</p>
 */
public final class LegadoJs {

    private LegadoJs() {
    }

    public static String eval(String script, LegadoSource source, Map<String, String> book, String baseUrl) {
        Context cx = Context.enter();
        try {
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setClassShutter(new SafeShutter());
            Scriptable scope = cx.initStandardObjects();

            Scriptable jsSource = cx.newObject(scope);
            if (source != null) {
                put(jsSource, "bookSourceName", source.name);
                put(jsSource, "bookSourceUrl", source.url);
                put(jsSource, "bookSourceGroup", source.group);
                put(jsSource, "header", source.header);
                put(jsSource, "searchUrl", source.searchUrl);
                put(jsSource, "exploreUrl", source.exploreUrl);
            }
            Scriptable jsBook = cx.newObject(scope);
            if (book != null) {
                for (Map.Entry<String, String> entry : book.entrySet()) put(jsBook, entry.getKey(), entry.getValue());
            }
            ScriptableObject.putProperty(scope, "source", jsSource);
            ScriptableObject.putProperty(scope, "book", jsBook);
            ScriptableObject.putProperty(scope, "baseUrl", baseUrl == null ? "" : baseUrl);
            ScriptableObject.putProperty(scope, "java", Context.javaToJS(new LegadoJsApi(source, book, baseUrl), scope));
            if (source != null && source.jsLib != null && !source.jsLib.trim().isEmpty()) {
                cx.evaluateString(scope, source.jsLib, "legado-jsLib", 1, null);
            }

            Object result = cx.evaluateString(scope, script, "legado-source", 1, null);
            ScriptableObject.putProperty(scope, "__legado_result", result);
            Object json = cx.evaluateString(scope,
                    "(function(){try{return JSON.stringify(__legado_result);}catch(e){return null;}})()",
                    "legado-stringify", 1, null);
            String text = Context.toString(json);
            if (text == null || "null".equals(text) || "undefined".equals(text)) {
                text = Context.toString(result);
            }
            return text == null ? "" : text;
        } catch (Throwable e) {
            return "";
        } finally {
            Context.exit();
        }
    }

    private static void put(Scriptable scope, String key, String value) {
        ScriptableObject.putProperty(scope, key, value == null ? "" : value);
    }

    private static final class SafeShutter implements ClassShutter {
        @Override
        public boolean visibleToScripts(String fullClassName) {
            if (fullClassName == null) return false;
            if (fullClassName.equals(LegadoJsApi.class.getName())) return true;
            if (fullClassName.startsWith("java.lang.")) {
                return !fullClassName.startsWith("java.lang.reflect.")
                        && !fullClassName.equals("java.lang.Runtime")
                        && !fullClassName.equals("java.lang.ProcessBuilder")
                        && !fullClassName.equals("java.lang.Class")
                        && !fullClassName.equals("java.lang.ClassLoader");
            }
            if (fullClassName.startsWith("java.util.")) return true;
            if (fullClassName.startsWith("java.text.")) return true;
            if (fullClassName.startsWith("java.math.")) return true;
            if (fullClassName.startsWith("java.time.")) return true;
            if (fullClassName.startsWith("java.security.")) return true;
            if (fullClassName.equals("java.net.URLEncoder")
                    || fullClassName.equals("java.net.URLDecoder")
                    || fullClassName.equals("java.net.URI")
                    || fullClassName.equals("java.net.URL")) return true;
            return false;
        }
    }
}
