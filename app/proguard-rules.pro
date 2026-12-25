# Keep Application, Activities, and models safe under R8
-keepattributes *Annotation*,InnerClasses
-keep class org.paperlight.reader.PaperlightApp { *; }
-keep class org.paperlight.reader.ui.** { *; }
-keepclassmembers class org.paperlight.reader.** { *; }
-dontwarn kotlin.**
