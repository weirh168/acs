# ACS-6 hardening keep rules.

# 不把源码文件名和行号交给反编译工具；崩溃日志只保留堆栈结构。
-renamesourcefileattribute SourceFile

# Keep annotations needed by Kotlinx Serialization and reflection on framework APIs.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# These classes are launched by full class name from app_process (the built-in shell helper).
-keep class com.wangzan101.mika.shell.HelperMain { *; }
-keep class com.wangzan101.mika.cap.phone.shell.CallAudioPreflight { *; }

# Persisted JSON uses @Serializable models; keep their names/fields so obfuscation cannot break old data.
-keep @kotlinx.serialization.Serializable class com.wangzan101.mika.** { *; }
-keep,allowobfuscation class **$$serializer { *; }
-keepclassmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Enum values are stored in preferences and JSON by name.
-keep enum com.wangzan101.mika.** { *; }

# WebView JavaScript bridge.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Any future JNI entry points.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
