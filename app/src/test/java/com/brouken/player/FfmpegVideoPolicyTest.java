package com.brouken.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;

import org.junit.Test;

import java.util.Collections;

public class FfmpegVideoPolicyTest {

    /** 3-point GMC VOL from Mpeg4VideoObjectLayerTest. */
    private static final byte[] GMC_VOL = new byte[] {
            0x00, 0x00, 0x01, 0x20, 0x08, (byte) 0xca, 0x0d, 0x08,
            0x00, (byte) 0xce, 0x18, (byte) 0xb4, 0x22, 0x20, (byte) 0xb0, 0x78, (byte) 0xe0
    };

    private static Format video(String mime, int width, int height) {
        return new Format.Builder()
                .setSampleMimeType(mime)
                .setWidth(width)
                .setHeight(height)
                .build();
    }

    @Test
    public void sdLegacyCodecsBelow720PreferFfmpeg() {
        assertTrue(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_MPEG2, 720, 576)));
        assertTrue(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_MPEG2, 1024, 576)));
        assertTrue(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_MPEG, 352, 288)));
        assertTrue(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_MP4V, 720, 480)));
        assertTrue(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_H263, 352, 288)));
    }

    @Test
    public void hdAndUnknownHeightStayWithPlatformDecoder() {
        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_MPEG2, 1280, 720)));
        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_MPEG2, 1920, 1080)));
        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_MP4V, 1280, 720)));
        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_H263, 1280, 720)));

        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_MPEG2, Format.NO_VALUE, Format.NO_VALUE)));
        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_MP4V, 720, 0)));
    }

    @Test
    public void modernCodecsNeverBypassHardwareAtSdHeight() {
        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_H264, 720, 576)));
        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_H265, 720, 480)));
        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_VC1, 720, 576)));
        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_AV1, 640, 360)));
        assertFalse(FfmpegVideoPolicy.preferUpFront(video(MimeTypes.VIDEO_VP9, 640, 480)));
    }

    @Test
    public void mpeg4WithGmcStillPrefersFfmpegAtAnyHeight() {
        final Format hdGmc = new Format.Builder()
                .setSampleMimeType(MimeTypes.VIDEO_MP4V)
                .setWidth(1280)
                .setHeight(720)
                .setInitializationData(Collections.singletonList(GMC_VOL))
                .build();
        final Format unknownHeightGmc = new Format.Builder()
                .setSampleMimeType(MimeTypes.VIDEO_MP4V)
                .setInitializationData(Collections.singletonList(GMC_VOL))
                .build();
        assertTrue(FfmpegVideoPolicy.preferUpFront(hdGmc));
        assertTrue(FfmpegVideoPolicy.preferUpFront(unknownHeightGmc));
    }

    @Test
    public void encryptedAndNullFormatsAreRejected() {
        final Format drmSd = new Format.Builder()
                .setSampleMimeType(MimeTypes.VIDEO_MPEG2)
                .setWidth(720)
                .setHeight(576)
                .setCryptoType(C.CRYPTO_TYPE_FRAMEWORK)
                .build();
        final Format drmGmc = new Format.Builder()
                .setSampleMimeType(MimeTypes.VIDEO_MP4V)
                .setWidth(640)
                .setHeight(480)
                .setCryptoType(C.CRYPTO_TYPE_UNSUPPORTED)
                .setInitializationData(Collections.singletonList(GMC_VOL))
                .build();
        assertFalse(FfmpegVideoPolicy.preferUpFront(drmSd));
        assertFalse(FfmpegVideoPolicy.preferUpFront(drmGmc));
        assertFalse(FfmpegVideoPolicy.preferUpFront(null));
        assertFalse(FfmpegVideoPolicy.preferUpFront(new Format.Builder().build()));
    }
}
