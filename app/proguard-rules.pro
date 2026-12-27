# Keep kotlinx.serialization annotations, companions, and generated serializers across all packages
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations
-keep,includedescriptorclasses class com.orbit.launcher.**$$serializer { *; }
-keepclassmembers class com.orbit.launcher.** {
    *** Companion;
}
-keepclasseswithmembers class com.orbit.launcher.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keep @kotlinx.serialization.Serializable class com.orbit.launcher.** { *; }
