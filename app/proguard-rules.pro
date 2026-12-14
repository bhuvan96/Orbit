-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class com.orbit.launcher.core.** { *; }
