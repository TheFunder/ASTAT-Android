# Citrus Go / JNI bridge & models (consumer rules in citrus-core cover bridge/model/coroutines)
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# App brand & exported/reflection-instantiated Android components
-keep class app.astat.android.core.AppBrand { *; }
-keep class app.astat.android.update.UpdateInstallReceiver { *; }
-keep class app.astat.android.vpn.RelayVpnService { *; }
-keep class app.astat.android.vpn.RelayTileService { *; }
-keep class com.remontyash.relay.vpn.RelayVpnService { *; }
-keep class com.remontyash.relay.vpn.RelayTileService { *; }
-keep class app.astat.android.vpn.TurnBridgeStatus { *; }
-keep class app.astat.android.migration.MigrationExportProvider { *; }
# Bound to prebuilt libvkturn.so JNI symbols
-keep class com.remontyash.relay.vpn.TurnNativeBridge { *; }
-keep interface com.remontyash.relay.vpn.TurnSocketProtector { *; }

# Keep AndroidViewModel(Application) constructors instantiated via reflection
-keepclassmembers class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application);
}

# kotlinx.serialization (scoped to project packages instead of global wildcard)
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations
-keep,includedescriptorclasses class app.astat.android.**$$serializer { *; }
-keep,includedescriptorclasses class com.github.kr328.clash.core.**$$serializer { *; }
-keepclassmembers class app.astat.android.** {
    *** Companion;
}
-keepclassmembers class app.astat.android.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.github.kr328.clash.core.** {
    *** Companion;
}
-keepclassmembers class com.github.kr328.clash.core.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class app.astat.android.** {
    @kotlinx.serialization.Serializable <fields>;
}
-keepclassmembers class com.github.kr328.clash.core.** {
    @kotlinx.serialization.Serializable <fields>;
}

# Optional JVM TLS/networking warnings from OkHttp/Okio transitive metadata
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# CameraX & ZXing ship their own consumer rules; suppress missing optional deps only
-dontwarn androidx.camera.**
-dontwarn com.google.zxing.**
