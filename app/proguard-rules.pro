# ==============================================================================
# Hassle Kam. (Xpan-Mode) — R8 Full Mode Anti-Reverse-Engineering Rules
# ==============================================================================

# 1. Aggressive obfuscation & package flattening
-repackageclasses 'o'
-allowaccessmodification
-overloadaggressively
-mergeinterfacesaggressively
-optimizationpasses 5

# Visually confusing ASCII identifier dictionary (100% ART/DEX safe)
-obfuscationdictionary obfuscation-dict.txt
-classobfuscationdictionary obfuscation-dict.txt
-packageobfuscationdictionary obfuscation-dict.txt

# 2. Strip source file names, local variable debug info & Kotlin metadata
-renamesourcefileattribute SourceFile
-keepattributes Exceptions

# Strip Kotlin Intrinsics null-check strings (prevents leaking parameter/field names in DEX)
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(java.lang.Object);
    public static void checkNotNull(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkReturnedValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkReturnedValueIsNotNull(java.lang.Object, java.lang.String, java.lang.String);
    public static void checkFieldIsNotNull(java.lang.Object, java.lang.String);
    public static void checkFieldIsNotNull(java.lang.Object, java.lang.String, java.lang.String);
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
}

# Strip verbose/debug/info/warning logs in release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}

# 3. Keep Android Manifest entry points (Activity & all 6 AppWidgetProviders)
-keep public class com.xpanmode.app.MainActivity
-keep public class com.xpanmode.app.HassleQuickBarWidget
-keep public class com.xpanmode.app.HassleFilmStripWidget
-keep public class com.xpanmode.app.HassleShutterDialWidget
-keep public class com.xpanmode.app.HassleQuickBarLightWidget
-keep public class com.xpanmode.app.HassleFilmStripLightWidget
-keep public class com.xpanmode.app.HassleShutterDialLightWidget

# Keep standard Android View constructors if inflated from XML
-keepclasseswithmembers class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# Keep AppWidgetProvider lifecycle methods
-keep class * extends android.appwidget.AppWidgetProvider {
    public <init>();
    public void onUpdate(android.content.Context, android.appwidget.AppWidgetManager, int[]);
    public void onReceive(android.content.Context, android.content.Intent);
    public void onAppWidgetOptionsChanged(android.content.Context, android.appwidget.AppWidgetManager, int, android.os.Bundle);
    public void onEnabled(android.content.Context);
    public void onDisabled(android.content.Context);
}

# Keep AndroidX ExifInterface & Core internals safely
-dontwarn androidx.exifinterface.**
-dontwarn androidx.core.**
-dontwarn android.hardware.camera2.**
