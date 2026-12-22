# Keep kotlinx.serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class io.journalos.mobile.**$$serializer { *; }
-keepclassmembers class io.journalos.mobile.** { *** Companion; }
-keepclasseswithmembers class io.journalos.mobile.** { kotlinx.serialization.KSerializer serializer(...); }
