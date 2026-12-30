# PulseVPN ProGuard / R8 Rules
# Preserve Imadlibrary JSch dynamic crypto classes and app entry points.

-keep class com.jcraft.jsch.** { *; }
-keep interface com.jcraft.jsch.** { *; }
-keep class com.imad.library.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn com.jcraft.jzlib.**
-dontwarn org.ietf.jgss.**

# Keep Android service/receiver/activity entry points
-keep class com.example.vpn.PulseVpnService { *; }
-keep class com.example.vpn.PulseVpnService$* { *; }
-keep class com.example.vpn.PulseVpnTileService { *; }
-keep class com.example.vpn.VpnConsentActivity { *; }
-keep class com.example.vpn.NativeSshEngine { *; }
-keep class com.example.vpn.NativeSshEngine$* { *; }

# Keep Home Screen Widget receiver and Data models
-keep class com.example.widget.PulseVpnWidgetProvider { *; }
-keep class com.example.data.** { *; }
-keep class hev.htproxy.** { *; }

# Suppress optional warning noise from OkHttp / Okio / Conscrypt
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**

# Keep stack trace line numbers lightly for crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
