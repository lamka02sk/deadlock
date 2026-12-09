# kotlinx.serialization: keep the generated serializers of @Serializable classes (the wire protocol and the
# phone's stored settings and tabs), which are found by reflection on their companions.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    static ** Companion;
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class io.github.lamka02sk.deadlock.**$$serializer { *; }
