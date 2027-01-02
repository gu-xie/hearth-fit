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

-keep,includedescriptorclasses class app.hearthfit.android.**$$serializer { *; }
-keepclassmembers class app.hearthfit.android.** {
    *** Companion;
}
-keepclasseswithmembers class app.hearthfit.android.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep enum app.hearthfit.android.** { *; }

# Keep Health Connect client, records, permissions, contracts, changes, and platform IPC/proto classes in release builds
-keep class androidx.health.connect.client.HealthConnectClient { *; }
-keep class androidx.health.connect.client.HealthConnectFeatures { *; }
-keep class androidx.health.connect.client.PermissionController { *; }
-keep class androidx.health.connect.client.changes.** { *; }
-keep class androidx.health.connect.client.contracts.** { *; }
-keep class androidx.health.connect.client.permission.** { *; }
-keep class androidx.health.connect.client.records.** { *; }
-keep class androidx.health.connect.client.request.** { *; }
-keep class androidx.health.connect.client.response.** { *; }
-keep class androidx.health.connect.client.aggregate.** { *; }
-keep class androidx.health.connect.client.time.** { *; }
-keep class androidx.health.connect.client.units.** { *; }
-keep class androidx.health.platform.client.** { *; }

# SQLCipher JNI looks up Java classes and members by name.
-keep class net.zetetic.database.** { *; }
