# Keep Android components & Termux JNI
-keep class com.agentdroid.app.AgentDroidApp { *; }
-keep class com.agentdroid.app.MainActivity { *; }
-keep class com.agentdroid.app.service.AgentForegroundService { *; }
-keep class com.agentdroid.app.shell.TermuxResultService { *; }
-keep class com.agentdroid.app.androidapi.** { *; }
-keep class com.termux.terminal.JNI { *; }

# Keep Shizuku SDK classes & reflection-invoked newProcess
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# Keep JSch reflection-loaded KEX, Ciphers, MACs, Signatures, and Channels
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.ietf.jgss.**
-dontwarn java.security.spec.**

# Keep kotlinx.serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.agentdroid.app.model.**$$serializer { *; }
-keep,includedescriptorclasses class com.agentdroid.app.diag.**$$serializer { *; }
-keepclassmembers class com.agentdroid.app.model.** {
    *** Companion;
}
-keepclassmembers class com.agentdroid.app.diag.** {
    *** Companion;
}
-keepclasseswithmembers class com.agentdroid.app.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.agentdroid.app.diag.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
