-dontwarn java.awt.**
-dontwarn org.kxml2.**
-repackageclasses ''
-allowaccessmodification
-mergeinterfacesaggressively
-renamesourcefileattribute RH

# Preserve JNI class & method signature for librh_darkmode.so lookup
-keep class com.rhreader.app.pdf.NativeDarkMode {
    public static native boolean applySmartDarkMode(android.graphics.Bitmap);
}

# Strip Kotlin compiler-generated parameter/expression null-check boilerplate & param-name strings
# (keeps Intrinsics.checkNotNull intact so kotlin-stdlib internal null guards remain safe)
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkReturnedValueIsNotNull(java.lang.Object, java.lang.String, java.lang.String);
    public static void checkFieldIsNotNull(java.lang.Object, java.lang.String, java.lang.String);
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
}

-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
    public static int i(...);
    public static int w(...);
}
