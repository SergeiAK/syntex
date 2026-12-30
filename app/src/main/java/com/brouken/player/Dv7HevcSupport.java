package com.brouken.player;

import androidx.annotation.Nullable;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.CodecSpecificDataUtil;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;

/**
 * Dolby Vision profile 7 -> HEVC base-layer fallback helper, replacing the custom
 * {@code mapDV7ToHevc} patch that used to live in the prebuilt {@code lib-exoplayer-release.aar}.
 */
final class Dv7HevcSupport {

    private Dv7HevcSupport() {
    }

    /**
     * Returns {@code true} when {@code format} is Dolby Vision profile 7
     * ({@code dvhe.07.xx} / {@code dvh1.07.xx}, {@link android.media.MediaCodecInfo.CodecProfileLevel#DolbyVisionProfileDvheDtb}).
     */
    static boolean isDolbyVisionProfile7(@Nullable Format format) {
        if (format == null || !MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType)) {
            return false;
        }
        final CodecSpecificDataUtil.MediaCodecProfileAndLevel profileAndLevel =
                CodecSpecificDataUtil.getMediaCodecProfileAndLevel(format);
        return profileAndLevel != null
                && profileAndLevel.isSupportableByMediaCodec()
                && profileAndLevel.getProfile()
                        == android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheDtb;
    }

    /**
     * Replacement for the removed two-argument
     * {@code MediaCodecUtil.getAlternativeCodecMimeType(Format, boolean)}.
     */
    @Nullable
    static String alternativeCodecMimeType(@Nullable Format format, boolean mapDv7ToHevc) {
        if (format == null) {
            return null;
        }
        final String stock = MediaCodecUtil.getAlternativeCodecMimeType(format);
        if (stock != null) {
            return stock;
        }
        if (mapDv7ToHevc && isDolbyVisionProfile7(format)) {
            return MimeTypes.VIDEO_H265;
        }
        return null;
    }

    /** Returns a copy of a Dolby Vision format rewritten as plain HEVC for capability checks. */
    static Format hevcFallbackFormat(Format dv7Format) {
        return dv7Format.buildUpon()
                .setSampleMimeType(MimeTypes.VIDEO_H265)
                .setCodecs(null)
                .build();
    }
}
