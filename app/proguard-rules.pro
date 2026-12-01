# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.minecraftmc22.foliaremote.data.protocol.**$$serializer { *; }
-keepclassmembers class com.minecraftmc22.foliaremote.data.protocol.** { *** Companion; }

# OkHttp / WebSocket
-dontwarn okhttp3.**
-dontwarn okio.**
