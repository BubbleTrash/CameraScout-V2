# CameraScout Release R8 / ProGuard Rules

# Preserve source file names, line numbers, Kotlin metadata & annotations for stack traces/reflection
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions
-keep class kotlin.Metadata { *; }
-keep class androidx.annotation.Keep
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}

# Keep Application, Firestore, Room & domain data models (prevent stripping fields/getters/no-arg constructors)
-keep class com.example.CameraScoutApplication { *; }
-keep class com.example.data.model.** { *; }
-keep class com.example.data.local.** { *; }
-keep class com.example.data.preferences.** { *; }

# Keep Room generated database implementations, entities & DAOs
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-dontwarn androidx.room.paging.**

# Keep CameraX reflective provider entrypoint (supplementing AAR consumer rules)
-keep class androidx.camera.camera2.Camera2Config$DefaultProvider { *; }

# Keep iText7 (7.2.5) PDF encryption, font & layout engine + BouncyCastle (1.70)
-keep class com.itextpdf.** { *; }
-dontwarn com.itextpdf.**
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.slf4j.**
-dontwarn com.fasterxml.jackson.**
-dontwarn javax.xml.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.naming.**
-dontwarn javax.activation.**
-dontwarn javax.mail.**
-dontwarn sun.misc.**
-dontwarn sun.security.**
-dontwarn org.ietf.jgss.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn java.lang.invoke.MethodHandle

# Keep Firebase (Auth, Firestore, AI, AppCheck, reCAPTCHA) & Credential Manager / GoogleID reflective classes
-keep class com.google.firebase.** { *; }
-dontwarn com.google.firebase.**
-keep class com.google.android.recaptcha.** { *; }
-dontwarn com.google.android.recaptcha.**
-keep class com.google.android.libraries.identity.googleid.** { *; }
-dontwarn com.google.android.libraries.identity.googleid.**
-keep class androidx.credentials.** { *; }
-dontwarn androidx.credentials.**

# Suppress optional JVM/desktop/TLS-engine warnings from Firebase AI (Ktor 3 / OkHttp / kotlinx-serialization) & gRPC
-dontwarn io.ktor.**
-dontwarn kotlinx.serialization.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
