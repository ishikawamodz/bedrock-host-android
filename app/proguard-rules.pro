# Keep kotlinx.serialization companions and serializers if release shrinking is enabled
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers class com.ishikawamodz.bedrockhost.core.model.** { *** Companion; }
-keepclasseswithmembers class com.ishikawamodz.bedrockhost.core.model.** { kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers class com.ishikawamodz.bedrockhost.bds.** { *** Companion; }
-keepclasseswithmembers class com.ishikawamodz.bedrockhost.bds.** { kotlinx.serialization.KSerializer serializer(...); }
