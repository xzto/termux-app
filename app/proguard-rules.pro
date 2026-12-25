# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in android-sdk/tools/proguard/proguard-android.txt
# You can edit the include path and order by changing the proguardFiles
# directive in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

-dontobfuscate
#-renamesourcefileattribute SourceFile
#-keepattributes SourceFile,LineNumberTable

# JNI resolves these classes and members by name in ghostty_vt_jni.c.
-keep class com.termux.terminal.GhosttyVt { *; }
-keep class com.termux.terminal.GhosttyPngDecoder { *; }
