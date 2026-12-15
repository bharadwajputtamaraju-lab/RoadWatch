# RoadWatch by CivicDrive Labs — R8 / ProGuard Release Rules

# Room & Domain Models
-keep class com.roadwatch.app.data.local.** { *; }
-keep class com.roadwatch.app.domain.model.** { *; }

# Android Auto Car App Library (templates, IPC binders, CarAppService)
-keep class com.roadwatch.app.auto.** { *; }
-keep class androidx.car.app.** { *; }
-keep interface androidx.car.app.** { *; }
-keep class androidx.core.graphics.drawable.IconCompat { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# MediaPipe Tasks Vision & TFLite
-keep class com.google.mediapipe.** { *; }
-keep class org.tensorflow.** { *; }
-dontwarn org.tensorflow.**
-dontwarn com.google.mediapipe.**

# Google ML Kit (Text Recognition + Face Detection)
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.mlkit.**

# CameraX & Camera2Interop
-keep class androidx.camera.** { *; }
-dontwarn androidx.camera.**

# Compile-time annotation processor refs pulled transitively by MediaPipe AutoValue
-dontwarn javax.lang.model.**
-dontwarn autovalue.shaded.**
-dontwarn com.google.auto.value.**
