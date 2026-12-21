# Preserve readable class/method names and line numbers for debuggable stack traces.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep all app entrypoints, overlay, accessibility service, viewmodels, and models.
-keep class com.example.** { *; }
-keepclassmembers class com.example.** { *; }

# Keep AndroidX / Compose / DataStore runtime reflection hooks cleanly.
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite {
    <fields>;
    <methods>;
}
-dontwarn kotlin.reflect.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement

