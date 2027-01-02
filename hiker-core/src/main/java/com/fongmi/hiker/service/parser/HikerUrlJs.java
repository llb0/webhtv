package com.fongmi.hiker.service.parser;

import android.text.TextUtils;

import com.fongmi.hiker.compat.HikerEnv;
import com.fongmi.hiker.compat.HikerLog;

/**
 * hiker 的 JS 胶水（原 assets/Hikerurl.js）。
 *
 * <p>运行时优先读打包进模块的 asset，只有 asset 读不到时才用这里的副本，两者内容一致：
 * 它定义了规则里到处在用的 {@code $}（{@code $.toString}、{@code $.lazyRule}、{@code $.fn} 等）。
 * 没有它，{@code js:$.require(...)}、{@code $.toString(() => …)} 这类写法会整段 ReferenceError。
 */
public final class HikerUrlJs {

    private static final String CODE =
            "/**\n"
            +             " * @name 海阔url点击事件生成工具\n"
            +             " * @Author LoyDgIk\n"
            +             " * @version 2\n"
            +             " */\n"
            +             ";(function (window) {\n"
            +             "    \"use strict\";\n"
            +             "    var [emptyUrl,lazyRule,rule,x5] = [\"hiker://empty\",\"@lazyRule=\",\"@rule=\",\"x5WebView://\"];\n"
            +             "    function Hikerurl(url,rule) {\n"
            +             "        this.url = url==\"\"?\"\":(url||emptyUrl);\n"
            +             "        this.ruleOrdinary = rule||\"\";\n"
            +             "    }\n"
            +             "    function HikerurlC(url,rule) {\n"
            +             "        return new Hikerurl(url,rule);\n"
            +             "    }\n"
            +             "    function toStringFun(fun,arg){\n"
            +             "        arg = Array.isArray(arg)?arg:Array.prototype.slice.call(arg,1);\n"
            +             "        var args = arg.map(item=>{\n"
            +             "            if(typeof (item)==\"function\"||item===undefined||item===null){\n"
            +             "                return String(item);\n"
            +             "            }else{\n"
            +             "                return JSON.stringify(item);\n"
            +             "            }\n"
            +             "        });\n"
            +             "        return \"(\"+fun+\")(\" + args.join(\",\") + \")\";\n"
            +             "    };\n"
            +             "    var $ = HikerurlC;\n"
            +             "    //静态方法\n"
            +             "    $.toString = function(fun){\n"
            +             "        return toStringFun(fun,arguments);\n"
            +             "    }\n"
            +             "    //exports 容器：x5ui.js 第 264 行 $.exports.show=…、七猫短剧 pages 里 $.exports={…}\n"
            +             "    if (typeof $.exports !== \"object\" || $.exports === null) $.exports = {};\n"
            +             "    //jQuery 风格 extend：规则依赖库（x5ui.js 第 112 行）第一句就是 $.extend({...})，缺了整段库 TypeError\n"
            +             "    $.extend = function(){\n"
            +             "        var args = Array.prototype.slice.call(arguments);\n"
            +             "        var deep = false;\n"
            +             "        if (typeof args[0] === \"boolean\") { deep = args.shift(); }\n"
            +             "        var target = args.length <= 1 ? $ : (args.shift() || {});\n"
            +             "        if (typeof target !== \"object\" && typeof target !== \"function\") { target = {}; }\n"
            +             "        for (var n = 0; n < args.length; n++) {\n"
            +             "            var src = args[n];\n"
            +             "            if (!src) { continue; }\n"
            +             "            for (var key in src) {\n"
            +             "                if (!Object.prototype.hasOwnProperty.call(src, key)) { continue; }\n"
            +             "                var value = src[key];\n"
            +             "                if (deep && value && typeof value === \"object\" && (Array.isArray(value) || Object.prototype.toString.call(value) === \"[object Object]\")) {\n"
            +             "                    target[key] = $.extend(true, Array.isArray(value) ? [] : {}, target[key], value);\n"
            +             "                } else if (value !== undefined) {\n"
            +             "                    target[key] = value;\n"
            +             "                }\n"
            +             "            }\n"
            +             "        }\n"
            +             "        return target;\n"
            +             "    };\n"
            +             "    //方法\n"
            +             "    $.fn = {\n"
            +             "        constructor: HikerurlC,\n"
            +             "        __proto__:{\n"
            +             "            toStringFun: toStringFun\n"
            +             "        },\n"
            +             "        rule: function(fun) {\n"
            +             "            return this.url + rule + (this.ruleOrdinary||\"js:\"+toStringFun(fun,this.parameter||arguments));\n"
            +             "        },\n"
            +             "        lazyRule: function(fun){\n"
            +             "            return this.url + lazyRule + this.ruleOrdinary + \".js:\"+toStringFun(fun,this.parameter||arguments);\n"
            +             "        },\n"
            +             "        x5Rule: function(fun){\n"
            +             "            return (this.url==\"\"?\"\":x5)+\"javascript:var input=\"+JSON.stringify(this.url)+\";\" + toStringFun(fun,this.parameter||arguments);\n"
            +             "        },\n"
            +             "        param: function(){\n"
            +             "            this.parameter = Array.prototype.slice.call(arguments);\n"
            +             "            return this;\n"
            +             "        }\n"
            +             "    }\n"
            +             "    Hikerurl.prototype = HikerurlC.prototype = $.fn;\n"
            +             "    if(typeof (window.$) === 'undefined') {\n"
            +             "        //对外接口\n"
            +             "        window.$ = $;\n"
            +             "    }\n"
            +             "})(this);\n";

    private HikerUrlJs() {
    }

    /** 优先 asset，读不到用内置副本。 */
    public static String code() {
        String asset = HikerEnv.assetString("Hikerurl.js");
        if (!TextUtils.isEmpty(asset)) return asset;
        HikerLog.w("Hikerurl.js asset 读不到，改用内置副本 len=%d", CODE.length());
        return CODE;
    }
}
