# 🔥 Keep all gomobile generated classes
-keep class org.golang.mobile.** { *; }
-keep class org.golang.app.** { *; }

# Keep interfaces that you implement in Kotlin
-keep class com.example.zaupavn.OLCRTCService$* { *; }

# Native libs
-keepclasseswithmembernames class * {
    native <methods>;
}