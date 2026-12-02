-keepattributes *Annotation*
-keep class edu.sbit.attendance.SbitSecurityBridge {
    *;
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
