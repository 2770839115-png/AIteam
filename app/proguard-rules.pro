# Keep JS bridge methods
-keepclassmembers class com.workstation.mobile.MainActivity$WebAppBridge {
    @android.webkit.JavascriptInterface <methods>;
}
