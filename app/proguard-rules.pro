# Keep models/activities safe under R8
-keepattributes *Annotation*,InnerClasses
-keepclassmembers class org.paperlight.reader.** { *; }
-dontwarn kotlin.**
