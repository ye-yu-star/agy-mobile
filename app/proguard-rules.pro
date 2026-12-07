# ==============================================================================
# agy-mobile Release ProGuard / R8 Rules
# ==============================================================================

# 1. kotlinx.serialization (stream-json, MCP, settings, and contract models)
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.agymobile.**$$serializer { *; }
-keepclassmembers class com.agymobile.** {
    *** Companion;
}
-keepclasseswithmembers class com.agymobile.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 2. All frozen & incremental contract interfaces, data classes, and enums
-keep class com.agymobile.contract.** { *; }
-keep interface com.agymobile.contract.** { *; }
-keep enum com.agymobile.contract.** { *; }

# 3. Termux native PTY JNI bridge (libtermux.so)
-keep class com.termux.terminal.JNI { *; }
-keepclassmembers class com.termux.terminal.JNI {
    native <methods>;
}

# 4. JSch SSH/SFTP transport (reflection-loaded ciphers, kex, MACs, signatures)
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.ietf.jgss.**
-dontwarn org.bouncycastle.**

# 5. Android AccessibilityService & ForegroundService components
-keep class com.agymobile.mcp.device.AgyAccessibilityService { *; }
-keep class com.agymobile.mcp.device.DeviceAccessibilityBridge { *; }
-keep class com.agymobile.runtime.AgyForegroundService { *; }
-dontwarn rikka.shizuku.**

# 6. AndroidX WorkManager & background automation worker reflection constructors
-keep class androidx.work.** { *; }
-keep class * extends androidx.work.Worker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.agymobile.runtime.AutomationBackgroundWorker { *; }
