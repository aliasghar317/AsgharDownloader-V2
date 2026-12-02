# Keep the yt-dlp Android wrapper and its reflection/JSON models intact.
-keep class com.yausername.** { *; }
-keep class org.apache.commons.compress.archivers.zip.** { *; }
-dontwarn org.apache.commons.compress.**
-dontwarn com.fasterxml.jackson.**

# Rhino JS engine references java.beans (not available on Android)
-dontwarn java.beans.BeanDescriptor
-dontwarn java.beans.BeanInfo
-dontwarn java.beans.IntrospectionException
-dontwarn java.beans.Introspector
-dontwarn java.beans.PropertyDescriptor
-dontwarn javax.script.ScriptEngineFactory

# Media3 / ExoPlayer uses reflection for its renderers and data sources.
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# ViewBinding classes are looked up by name in a few places.
-keep class com.asghar.downloader.databinding.** { *; }

# Kotlin metadata is needed for the coroutines and the default arguments.
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, *AnnotationDefault

# Keep the app's own data classes that are turned into JSON by the downloader.
-keep class com.asghar.downloader.utils.CookieStore$* { *; }
-keep class com.asghar.downloader.utils.CookieSessionCheck { *; }
