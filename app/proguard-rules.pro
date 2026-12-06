-dontwarn java.awt.**
-repackageclasses ''
-allowaccessmodification

# Preserve JNI class & method signature for librh_darkmode.so lookup
-keep class com.rhreader.app.pdf.NativeDarkMode {
    public static native boolean applySmartDarkMode(android.graphics.Bitmap);
}

-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
    public static int i(...);
    public static int w(...);
}
