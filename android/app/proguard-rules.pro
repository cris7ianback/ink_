# Ink ProGuard / R8 rules for Google Play Release
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Keep data models, sync clients & Room entities
-keep class com.ink.reader.data.** { *; }

# Kotlinx Serialization
-keepattributes RuntimeVisibleAnnotations, AnnotationDefault
-dontwarn kotlinx.serialization.**

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Coil
-dontwarn coil.**
