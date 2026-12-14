# Keep kotlinx.serialization companions and serializers if release shrinking is enabled
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers class com.ishikawamodz.bedrockhost.core.model.** { *** Companion; }
-keepclasseswithmembers class com.ishikawamodz.bedrockhost.core.model.** { kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers class com.ishikawamodz.bedrockhost.bds.** { *** Companion; }
-keepclasseswithmembers class com.ishikawamodz.bedrockhost.bds.** { kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers class com.ishikawamodz.bedrockhost.data.** { *** Companion; }
-keepclasseswithmembers class com.ishikawamodz.bedrockhost.data.** { kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers class com.ishikawamodz.bedrockhost.network.** { *** Companion; }
-keepclasseswithmembers class com.ishikawamodz.bedrockhost.network.** { kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers class com.ishikawamodz.bedrockhost.storage.** { *** Companion; }
-keepclasseswithmembers class com.ishikawamodz.bedrockhost.storage.** { kotlinx.serialization.KSerializer serializer(...); }

# Optional unused Apache Commons Compress codecs (only Tar, Gzip, and Zip are used)
-dontwarn com.github.luben.zstd.ZstdInputStream
-dontwarn org.tukaani.xz.MemoryLimitException
-dontwarn org.tukaani.xz.SingleXZInputStream
-dontwarn org.tukaani.xz.XZInputStream
