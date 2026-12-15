# Infinity Code R8 / ProGuard Keep Rules

# Preserve readable stack traces for crash diagnostics
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,*Annotation*,EnclosingMethod,InnerClasses

# Kotlin & Coroutines
-keep class kotlin.Metadata { *; }
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# Room Database & KSP-generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keep @androidx.room.Dao interface *
-keep class com.infinitycode.data.db.** { *; }
-dontwarn androidx.room.paging.**

# DataStore Preferences
-keep class androidx.datastore.** { *; }

# Rosemoe Sora Editor (reflection-loaded language/widget/theme hooks + TextMate tm4e)
-keep class io.github.rosemoe.sora.** { *; }
-dontwarn io.github.rosemoe.sora.**
-keep class org.eclipse.tm4e.** { *; }
-dontwarn org.eclipse.tm4e.**
-dontwarn org.joni.**
-dontwarn org.jcodings.**

# OkHttp / Okio
-keepattributes *Annotation*
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# App JSON & Domain Models (safe reflection/serialization)
-keep class com.infinitycode.model.** { *; }
-keep class com.infinitycode.engine.** { *; }
-keep class com.infinitycode.security.** { *; }
