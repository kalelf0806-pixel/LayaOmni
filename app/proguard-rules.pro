-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keep,includedescriptorclasses class com.bennoura.laya.**$$serializer { *; }
-keepclassmembers class com.bennoura.laya.** {
    *** Companion;
}
