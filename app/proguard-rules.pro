# SPDX-License-Identifier: GPL-3.0-or-later
# EnpGuard Android R8 / ProGuard configuration

-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod, SourceFile, LineNumberTable

# ==============================================================================
# 1. JNI native/external bridges & C/Go -> Kotlin reflection callbacks
# ==============================================================================
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

-keep,includedescriptorclasses class org.enpguard.worker.xray.XrayNativeBridge { *; }
-keep,includedescriptorclasses class org.enpguard.worker.mihomo.MihomoNativeBridge { *; }

# Native JNI C++ code resolves onNativeLog(ILjava/lang/String;)V via GetMethodID
-keep,includedescriptorclasses interface org.enpguard.worker.xray.NativeLogReceiver { *; }
-keep,includedescriptorclasses interface org.enpguard.worker.mihomo.NativeLogReceiver { *; }
-keepclassmembers,includedescriptorclasses class * implements org.enpguard.worker.xray.NativeLogReceiver {
    void onNativeLog(int, java.lang.String);
}
-keepclassmembers,includedescriptorclasses class * implements org.enpguard.worker.mihomo.NativeLogReceiver {
    void onNativeLog(int, java.lang.String);
}
-keep class org.enpguard.worker.** { *; }

# ==============================================================================
# 2. AIDL IPC interfaces and Parcelable DTOs
# ==============================================================================
-keep class org.enpguard.ipc.** { *; }
-keep class * implements android.os.IInterface { *; }
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator CREATOR;
}

# ==============================================================================
# 3. kotlinx.serialization models & generated $$serializer classes (:core-model)
# ==============================================================================
-dontnote kotlinx.serialization.AnnotationsKt

-keep,includedescriptorclasses class org.enpguard.model.** { *; }
-keep,includedescriptorclasses class org.enpguard.model.**$$serializer { *; }
-keepclassmembers class org.enpguard.model.** {
    *** Companion;
}
-keepclasseswithmembers class org.enpguard.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers enum org.enpguard.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Generic @Serializable safety across all modules
-keep,includedescriptorclasses class **$$serializer { *; }
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class **
-keepclasseswithmembers class <1>$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}

# ==============================================================================
# 4. Strip verbose/debug Android logcat calls in release builds
# ==============================================================================
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# ==============================================================================
# 5. Third-party optional platform providers (OkHttp / SnakeYAML)
# ==============================================================================
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
