# Keep JNA classes, native methods, and Struct field layouts required by UniFFI Kotlin bindings.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure {
    public <fields>;
    public <init>();
    protected void write();
    protected void read();
}
-keepclassmembers class * implements com.sun.jna.Callback {
    *;
}
-dontwarn com.sun.jna.**

# Keep all UniFFI generated bindings, records, enums, exceptions, and callback bridges.
-keep class uniffi.ferric_mobile_ffi.** { *; }
-keepclassmembers class uniffi.ferric_mobile_ffi.** { *; }

# Keep JNI entry point class matching Rust's Java_dev_livelydesk_ferric_core_NativeBridge_initAndroidContext.
-keep class dev.livelydesk.ferric.core.NativeBridge {
    native <methods>;
}

# Strip verbose and debug logging calls in production release builds.
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}

# Strip Kotlin Intrinsics parameter-name debug strings safely in release builds while
# preserving fail-fast null checks at platform/JNI boundaries under R8 Full Mode.
-processkotlinnullchecks remove_message

# ML Kit Subject/Selfie Segmentation: keep SDK internals and registrars intact so component
# discovery and segmenter factories are never inlined, renamed, or stripped by R8.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_** { *; }
-keep class com.google.android.gms.internal.mlkit_code_scanner.** { *; }
-keep class com.google.android.gms.internal.mlkit_common.** { *; }
-keep class com.google.android.gms.tasks.** { *; }
-dontwarn com.google.mlkit.**

# Subject cutout helper runs reflective SDK entry points; keep it stable.
-keep class dev.livelydesk.ferric.util.SubjectCutoutHelper { *; }

# Keep API-level isolation bridges separate so R8 never inlines API 31/33/34 classes
# (RuntimeShader, RenderEffect, NsdManager.ServiceInfoCallback) into API 28 callers.
-keep,allowobfuscation class dev.livelydesk.ferric.**.*Api*Bridge {
    <methods>;
}
