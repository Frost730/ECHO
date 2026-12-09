# Keep serialization & protocol classes
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class com.echo.offlinecommunications.core.protocol.** { *; }
-keepclassmembers class com.echo.offlinecommunications.domain.** { *; }

# Tink
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# Concentus Opus
-keep class io.github.jaredmdobson.concentus.** { *; }
