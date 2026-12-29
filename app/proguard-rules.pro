# kotlinx.serialization / OkHttp ship their own consumer rules.
-keep class com.appdrawer.data.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# Wireless ADB: libadb-android uses reflection (Conscrypt keying material) and JNI (SPAKE2),
# and BouncyCastle is used for the self-signed certificate. Keep them intact.
-keep class io.github.muntashirakon.** { *; }
-keep class org.bouncycastle.x509.** { *; }

# Started by name from the ADB shell (app_process).
-keep class com.appdrawer.adb.InstallHelper { public static void main(java.lang.String[]); }
-dontwarn org.conscrypt.**
