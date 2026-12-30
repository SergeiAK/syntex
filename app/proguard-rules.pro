# Syntex R8 / ProGuard keep rules.
# R8 full mode is off (android.r8.strictFullModeForKeepRules=false), and AAR consumer rules are
# merged automatically from media3, lib-decoder-av1, and lib-decoder-ffmpeg.

# Preserve source file names and line numbers for readable crash reports in ErrorActivity.
-keepattributes SourceFile,LineNumberTable

# Native methods and JNI callbacks.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.brouken.player.FfmpegVideoDecoder {
    native <methods>;
}
-keep class androidx.media3.decoder.VideoDecoderOutputBuffer {
    *;
}

# Reflection into Media3 internals used by Syntex.
# CustomDefaultTimeBar.java
-keepclassmembers class androidx.media3.ui.DefaultTimeBar {
    android.graphics.Rect scrubberBar;
    android.graphics.Rect progressBar;
    int barHeight;
    float scrubberScale;
    long duration;
}
# PlayerActivity.java
-keepclassmembers class androidx.media3.ui.PlayerControlView {
    androidx.media3.ui.TrackNameProvider trackNameProvider;
}
# CustomPlayerView.java (showSeekBarOnly)
-keepclassmembers class androidx.media3.ui.PlayerControlView {
    androidx.media3.ui.PlayerControlViewLayoutManager controlViewLayoutManager;
}
-keepclassmembers class androidx.media3.ui.PlayerControlViewLayoutManager {
    int uxState;
    android.animation.AnimatorSet hideMainBarAnimator;
    android.view.View timeBar;
    android.view.ViewGroup bottomBar;
}
# QuickTimeWithoutFtyp.java
-keepclassmembers class androidx.media3.extractor.mp4.Mp4Extractor {
    int fileType;
}
# MkvCuesLink.java
-keepclassmembers class androidx.media3.extractor.mkv.MatroskaExtractor {
    long cuesContentPosition;
    long timecodeScale;
}

# SMBJ / DCERPC / BouncyCastle (SMB network browser).
-keep class com.hierynomus.security.bc.** { *; }
-keep class com.hierynomus.security.jce.** { *; }
-keep class com.hierynomus.smbj.auth.** { *; }
-keep class * implements com.hierynomus.protocol.commons.EnumWithValue { *; }
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }

# Optional desktop-JVM APIs absent on Android, referenced by dcerpc / mbassy / smbj.
-dontwarn java.rmi.UnmarshalException
-dontwarn javax.el.BeanELResolver
-dontwarn javax.el.ELContext
-dontwarn javax.el.ELResolver
-dontwarn javax.el.ExpressionFactory
-dontwarn javax.el.FunctionMapper
-dontwarn javax.el.ValueExpression
-dontwarn javax.el.VariableMapper
-dontwarn org.ietf.jgss.GSSContext
-dontwarn org.ietf.jgss.GSSCredential
-dontwarn org.ietf.jgss.GSSException
-dontwarn org.ietf.jgss.GSSManager
-dontwarn org.ietf.jgss.GSSName
-dontwarn org.ietf.jgss.Oid
