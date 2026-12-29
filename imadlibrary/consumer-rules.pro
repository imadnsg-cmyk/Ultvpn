# Imadlibrary consumer ProGuard/R8 rules
-keep class com.jcraft.jsch.** { *; }
-keep interface com.jcraft.jsch.** { *; }
-keep class com.imad.library.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn com.jcraft.jzlib.**
-dontwarn org.ietf.jgss.**
