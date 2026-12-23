# Application-specific R8 rules.

# libadb loads the public Conscrypt provider and TLS exporter by reflection.
-keep class org.conscrypt.OpenSSLProvider { *; }
-keep class org.conscrypt.Conscrypt { *; }
-keep class org.conscrypt.NativeCrypto { *; }
-keep class io.github.muntashirakon.crypto.spake2.** { *; }

# Conscrypt platform adapters reference classes absent on Android; harmless.
-dontwarn com.android.org.conscrypt.SSLParametersImpl
-dontwarn org.apache.harmony.xnet.provider.jsse.SSLParametersImpl

# AdbCommands invokes the private Shizuku 13 process bridge by reflection.
-keepclassmembers class rikka.shizuku.Shizuku {
    private static *** newProcess(java.lang.String[], java.lang.String[], java.lang.String);
}
