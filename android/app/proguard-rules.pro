-keep class com.litedrop.app.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface,Signature,InnerClasses,EnclosingMethod
-dontwarn androidx.**
