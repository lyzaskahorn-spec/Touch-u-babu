# Keep AccessibilityService and ForegroundService entry points intact under R8
-keep public class * extends android.accessibilityservice.AccessibilityService
-keep public class * extends android.app.Service
-keepclassmembers class com.touchloop.macro.model.** { *; }
