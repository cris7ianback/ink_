# Ink ProGuard / R8 rules for Google Play Release
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Keep data models & Room entities
-keep class com.ink.reader.data.model.** { *; }
-keep class com.ink.reader.data.db.** { *; }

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
