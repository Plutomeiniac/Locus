# JNI entry points and callbacks
-keep class app.locus.engine.LlamaNative { *; }
-keep interface app.locus.engine.LlamaNative$ByteSink { *; }
-keepclassmembers class * implements app.locus.engine.LlamaNative$ByteSink { boolean onBytes(byte[]); }
# PdfBox-Android
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class app.locus.** { *** Companion; }
-keepclasseswithmembers class app.locus.** { kotlinx.serialization.KSerializer serializer(...); }
