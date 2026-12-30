# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.hearthfit.core.**$$serializer { *; }
-keepclassmembers class app.hearthfit.core.** {
    *** Companion;
}
-keepclasseswithmembers class app.hearthfit.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep enum app.hearthfit.core.** { *; }
