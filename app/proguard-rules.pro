# Copyright (C) 2025-2026 Rivo. All rights reserved.

-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# R8 Optimization & Hardening
-allowaccessmodification
-overloadaggressively
-repackageclasses 'o'
-obfuscationdictionary proguard-dict.txt
-classobfuscationdictionary proguard-dict.txt
-packageobfuscationdictionary proguard-dict.txt

# Strip debug/verbose/info logs and Kotlin parameter-name check strings
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}

-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkReturnedValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkFieldIsNotNull(java.lang.Object, java.lang.String);
}

# Keep AIDL IPC interfaces shared with Rivo Phone
-keep class com.grinch.rivorecorder.aidl.** { *; }

# Embedded shell capture daemon entry point (if referenced)
-keep class com.jemcik.jemrec.shell.Main {
    public static void main(java.lang.String[]);
}

# BouncyCastle / Conscrypt optional desktop/server references
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn javax.naming.**
-dontwarn java.lang.management.**
