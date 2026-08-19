-keep class com.ramrecents.hook.** { *; }
-keepclassmembers class * {
    @de.robv.android.xposed.* <methods>;
}
-dontwarn de.robv.android.xposed.**
