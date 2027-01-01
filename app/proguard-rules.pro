# TV
-keep class androidx.leanback.widget.** { *; }
-keep class com.fongmi.quickjs.method.** { *; }

# MPV JNI bridge
-keep class is.xyz.mpv.MPVLib { *; }
-keep class is.xyz.mpv.MPVLib$* { *; }

# libplayer.so resolves this class and these methods by their literal JNI names.
-keep class com.fongmi.android.tv.player.iso.IsoSessionManager {
    public static long length(long);
    public static int readAt(long, long, java.nio.ByteBuffer, int);
    public static void close(long);
    public static void prepareTrackMetadata(long, int);
}

# MPV owns one process-wide native context. Keep its lifecycle code intact so
# release inlining does not amplify timing-sensitive create/destroy transitions.
-keep,allowobfuscation class androidx.media3.mpvplayer.MpvPlayer { *; }
-keep,allowobfuscation class androidx.media3.mpvplayer.MpvPlayer$* { *; }
-keep,allowobfuscation class com.fongmi.android.tv.player.engine.MpvPlayerEngine { *; }

# Gson
-keepattributes Signature
-keepattributes *Annotation*
-keep class com.google.gson.** { *; }

# SAX
-keep class org.xml.sax.** { *; }
-keep class javax.xml.parsers.** { *; }

# App code: keep everything, no obfuscation.
# R8 fullMode strips generic Signature from obfuscated classes, so any persisted
# class holding an object/numeric generic collection field (Map<String,Integer>,
# List<Entry>, ...) without an explicit TypeToken would have its generics erased,
# making Gson deserialize numbers as Double and objects as LinkedTreeMap -> later
# casts crash with ClassCastException. Obfuscation also renames fields lacking
# @SerializedName, silently breaking persisted JSON key lookups. Keeping the whole
# app package eliminates both classes of failure globally instead of patching each
# offending class one by one. The dex size cost is a few MB; total APK size is
# dominated by native .so libraries, so this is negligible.
-keep class com.fongmi.android.tv.** { *; }

# 海阔规则的「宿主 API 面」：规则脚本用 Packages.com.xxx / Packages.javax.xxx 按类名反射这些类
# （弹窗 XPopup.Builder、图标列表 IconAdapter 等），Java 代码里却不一定有引用。
# R8 只按 Java 引用判活，这类「只被脚本用」的类会被整包删掉，规则侧于是拿到一个
# JavaPackage 而不是 JavaClass，报「弹窗组件不可用：TypeError: [JavaPackage
# com.lxj.xpopup.XPopup.Builder] 不是函数，它是 object」——界面表现为分类/切源/搜索按钮全部点不动。
# 实证：5.6.0-beta-202701012231 的 release dex 里已经找不到任何 com.lxj.xpopup 类名
# （连 HikerJsPopupView 都不在），而 com.example.hikerview 部分类还在，全靠别的引用侥幸存活。
# 这三类包都是规则直接点名的 API 面，必须整包按原名保留，不能靠引用链赌命。
-keep class com.lxj.xpopup.** { *; }
-keep class com.example.hikerview.** { *; }
-keep class com.fongmi.hiker.** { *; }

# 同类第三例：jsoup。规则脚本用 Packages.org.jsoup.parser.Parser.unescapeEntities 解码
# HTML 实体，什锦铺漫画取图链路 FQ_mgParse 的第一步就是它；Java 侧只有 LegadoBookService
# 一处编译期调用，不足以把包名留住，R8 把整个 jsoup 包重命名了。
# 实证：v5.6.0-beta-202701012353 的 mobile-arm64 dex 里搜 org/jsoup/parser/Parser、
# org/jsoup/Jsoup、org/jsoup/nodes/Document、unescapeEntities 全是 0 次命中，
# 而同包 com/lxj/xpopup/XPopup 命中 2 次、com/example/hikerview 命中 25 次（keep 生效）。
# 真机表现：reader/content/v1 已返回 code:0 + 响应头 y + 密文，规则却回落到旧 mget 兜底
# （服务端对该接口现在返回 200 空 body），最后 toast「本话图片获取失败」。
-keep class org.jsoup.** { *; }

# SimpleXML
-keep interface org.simpleframework.xml.core.Label { public *; }
-keep class * implements org.simpleframework.xml.core.Label { public *; }
-keep interface org.simpleframework.xml.core.Parameter { public *; }
-keep class * implements org.simpleframework.xml.core.Parameter { public *; }
-keep interface org.simpleframework.xml.core.Extractor { public *; }
-keep class * implements org.simpleframework.xml.core.Extractor { public *; }
-keepclassmembers,allowobfuscation class * { @org.simpleframework.xml.Path <fields>; }
-keepclassmembers,allowobfuscation class * { @org.simpleframework.xml.Root <fields>; }
-keepclassmembers,allowobfuscation class * { @org.simpleframework.xml.Text <fields>; }
-keepclassmembers,allowobfuscation class * { @org.simpleframework.xml.Element <fields>; }
-keepclassmembers,allowobfuscation class * { @org.simpleframework.xml.Attribute <fields>; }
-keepclassmembers,allowobfuscation class * { @org.simpleframework.xml.ElementList <fields>; }

# OkHttp
-dontwarn okhttp3.**
-keep class okio.** { *; }
-keep class okhttp3.** { *; }

# Kotlin
-keeppackagenames kotlin.**
-keep class kotlin.** { *; }

# JGit
-dontwarn java.lang.ProcessHandle
-dontwarn java.lang.management.ManagementFactory
-dontwarn org.eclipse.jgit.**
-keep class org.eclipse.jgit.** { *; }
-keeppackagenames org.slf4j.**
-keep class org.slf4j.** { *; }

# CatVod
-keep class com.github.catvod.Proxy { *; }
-keep class com.github.catvod.crawler.** { *; }
-keep class * extends com.github.catvod.crawler.Spider
# Chaquopy bridge loaded by name from CatVod jar spiders (for example the
# csp_PyProxy sites in external configs). spring.jar resolves
# com.fongmi.chaquo.Loader and com.fongmi.chaquo.Spider by their literal class
# names via reflection, so R8 must not shrink or rename them in release builds.
-keep class com.fongmi.chaquo.** { *; }

# Jianpian
-keep class com.p2p.** { *; }

# JUPnP
-dontwarn org.jupnp.**
-keep class org.jupnp.** { *; }
-keep class javax.xml.** { *; }

# Inline quick search is reflected from the shared TMDB detail activity into each
# flavor's own dialog. Must be -keepclassmembers, not -keepclassmembernames:
# the latter implies allowshrinking, so R8 may delete methods only reached by
# reflection. Losing them makes the in-page search silently fall back to the
# global search page in release builds only.
-keepclassmembers class com.fongmi.android.tv.ui.dialog.QuickSearchDialog {
    public static com.fongmi.android.tv.ui.dialog.QuickSearchDialog create();
    public void show(androidx.fragment.app.FragmentActivity);
    public void addAll(java.util.List);
    public void clear();
    public *** listener(***);
    public *** items(java.util.List);
    public *** title(java.lang.String);
    public *** keyword(java.lang.String);
    public *** setProgress(int, int, boolean);
    public *** searchListener(***);
    public *** dismissListener(***);
}
-keep interface com.fongmi.android.tv.ui.dialog.QuickSearchDialog$* { *; }
-keep interface com.fongmi.android.tv.ui.adapter.QuickAdapter$OnClickListener { *; }
# Inherited from DialogFragment, so the rule above cannot match it.
-keepclassmembers class * extends androidx.fragment.app.DialogFragment {
    public void dismissAllowingStateLoss();
}

# Mobile inline cast uses reflection from the shared TMDB detail activity.
-keepclassmembernames class com.fongmi.android.tv.ui.dialog.CastDialog {
    public static com.fongmi.android.tv.ui.dialog.CastDialog create();
    public com.fongmi.android.tv.ui.dialog.CastDialog history(com.fongmi.android.tv.bean.History);
    public com.fongmi.android.tv.ui.dialog.CastDialog video(com.fongmi.android.tv.bean.CastVideo);
    public com.fongmi.android.tv.ui.dialog.CastDialog fm(boolean);
    public void show(androidx.fragment.app.FragmentActivity);
}

# Nano
-keep class fi.iki.elonen.** { *; }

# SMBJ / Rapid7 DCERPC
# Android 没有 java.rmi；Rapid7 只在异常 RPC 响应路径引用该异常类，运行时不会加载。
-dontwarn java.rmi.UnmarshalException

# NewPipeExtractor
-keep class javax.script.** { *; }
-keep class jdk.dynalink.** { *; }
-keep class org.mozilla.javascript.* { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.javascript.engine.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-keep class org.schabi.newpipe.extractor.services.youtube.protos.** { *; }
-dontwarn org.mozilla.javascript.JavaToJSONConverters
-dontwarn org.mozilla.javascript.tools.**
-dontwarn com.google.re2j.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**

# Sardine
-keep class com.thegrizzlylabs.sardineandroid.** { *; }

# TVBus
-keep class com.tvbus.engine.** { *; }

# XunLei
-keep class com.xunlei.downloadlib.** { *; }

# Zxing
-keep class com.google.zxing.** { *; }

# sherpa-onnx JNI resolves Java class and method names directly.
-keep class com.k2fsa.sherpa.onnx.** { *; }
