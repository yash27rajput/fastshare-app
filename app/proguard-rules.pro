# ProGuard / R8 Rules for Fast Share (Android 7 - Android 16, Phones & Tablets)

-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep Room entities, DAOs, and Database
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep class com.example.data.local.** { *; }

# Keep Models, Services & DataStore
-keepclassmembers class com.example.model.** { *; }
-keep class com.example.service.** { *; }
-keep class kotlinx.coroutines.** { *; }

# Keep ZXing QR encoder/decoder
-keep class com.google.zxing.** { *; }

# Keep CameraX classes
-keep class androidx.camera.** { *; }

-dontwarn java.lang.invoke.StringConcatFactory
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
