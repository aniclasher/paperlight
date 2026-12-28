# Keep Application, Activities, and models safe under R8
-keepattributes *Annotation*,InnerClasses,JavascriptInterface
-keep class org.paperlight.ereader.PaperlightApp { *; }
-keep class org.paperlight.ereader.ui.** { *; }
-keepclassmembers class org.paperlight.ereader.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-dontwarn kotlin.**
