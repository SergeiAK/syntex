package com.brouken.player;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;

/**
 * Decides which video formats the platform MediaCodec renderer steps aside from up front so track
 * selection hands them straight to {@link FfmpegVideoRenderer}.
 * <p>
 * Two rules share the path:
 * <ul>
 *   <li>MPEG-4 Part 2 with global motion compensation (GMC), which Amlogic decoders accept and render
 *       as warped blocks without failing ({@link Mpeg4VideoObjectLayer});</li>
 *   <li>SD MPEG-1/2, MPEG-4 ASP, and H.263 below 720 lines, where software decoding in FFmpeg avoids
 *       legacy box decoder quirks at negligible CPU cost while leaving HD streams to hardware.</li>
 * </ul>
 */
final class FfmpegVideoPolicy {

    static final int SD_MAX_HEIGHT = 720;

    private FfmpegVideoPolicy() {
    }

    /**
     * Returns {@code true} when {@code format} should bypass the platform decoder in favour of
     * FFmpeg before playback starts. Callers must still verify that {@link FfmpegVideoDecoder}
     * carries a decoder for {@code format.sampleMimeType}.
     */
    static boolean preferUpFront(@Nullable final Format format) {
        if (format == null || format.sampleMimeType == null || format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return false;
        }
        final String mime = format.sampleMimeType;
        if (MimeTypes.VIDEO_MP4V.equals(mime)
                && Mpeg4VideoObjectLayer.usesGmc(format.initializationData)) {
            return true;
        }
        return isSdCodec(mime) && format.height > 0 && format.height < SD_MAX_HEIGHT;
    }

    private static boolean isSdCodec(final String mime) {
        return MimeTypes.VIDEO_MPEG2.equals(mime)
                || MimeTypes.VIDEO_MPEG.equals(mime)
                || MimeTypes.VIDEO_MP4V.equals(mime)
                || MimeTypes.VIDEO_H263.equals(mime);
    }
}
