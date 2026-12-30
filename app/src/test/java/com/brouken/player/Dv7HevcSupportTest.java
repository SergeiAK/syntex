package com.brouken.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;

import org.junit.Test;

public class Dv7HevcSupportTest {

    private static Format video(String mime, String codecs) {
        return new Format.Builder()
                .setSampleMimeType(mime)
                .setCodecs(codecs)
                .setWidth(3840)
                .setHeight(2160)
                .setFrameRate(23.976f)
                .setColorInfo(new ColorInfo.Builder()
                        .setColorSpace(C.COLOR_SPACE_BT2020)
                        .setColorRange(C.COLOR_RANGE_LIMITED)
                        .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                        .build())
                .build();
    }

    @Test
    public void dolbyVisionProfile7IsRecognizedAndMappedWhenEnabled() {
        for (String codec : new String[]{"dvhe.07.06", "dvh1.07.06"}) {
            Format dv7 = video(MimeTypes.VIDEO_DOLBY_VISION, codec);
            assertTrue(codec, Dv7HevcSupport.isDolbyVisionProfile7(dv7));
            assertEquals(codec, MimeTypes.VIDEO_H265,
                    Dv7HevcSupport.alternativeCodecMimeType(dv7, true));
            assertNull(codec, Dv7HevcSupport.alternativeCodecMimeType(dv7, false));
        }
    }

    @Test
    public void dolbyVisionProfile8UsesStockAlternative() {
        Format dv8 = video(MimeTypes.VIDEO_DOLBY_VISION, "dvhe.08.06");
        assertFalse(Dv7HevcSupport.isDolbyVisionProfile7(dv8));
        assertEquals(MimeTypes.VIDEO_H265, Dv7HevcSupport.alternativeCodecMimeType(dv8, false));
        assertEquals(MimeTypes.VIDEO_H265, Dv7HevcSupport.alternativeCodecMimeType(dv8, true));
    }

    @Test
    public void nonDolbyVisionAndNullReturnNoFallback() {
        Format hevc = video(MimeTypes.VIDEO_H265, "hvc1.2.4.L153.B0");
        Format avc = video(MimeTypes.VIDEO_H264, "avc1.640028");
        assertFalse(Dv7HevcSupport.isDolbyVisionProfile7(hevc));
        assertFalse(Dv7HevcSupport.isDolbyVisionProfile7(avc));
        assertFalse(Dv7HevcSupport.isDolbyVisionProfile7(null));
        assertNull(Dv7HevcSupport.alternativeCodecMimeType(hevc, true));
        assertNull(Dv7HevcSupport.alternativeCodecMimeType(avc, true));
        assertNull(Dv7HevcSupport.alternativeCodecMimeType(null, true));
    }

    @Test
    public void hevcFallbackFormatRewritesMimeAndClearsCodecs() {
        Format dv7 = video(MimeTypes.VIDEO_DOLBY_VISION, "dvhe.07.06");
        Format hevc = Dv7HevcSupport.hevcFallbackFormat(dv7);
        assertEquals(MimeTypes.VIDEO_H265, hevc.sampleMimeType);
        assertNull(hevc.codecs);
        assertEquals(dv7.width, hevc.width);
        assertEquals(dv7.height, hevc.height);
        assertEquals(dv7.frameRate, hevc.frameRate, 0.0001f);
        assertEquals(dv7.colorInfo, hevc.colorInfo);
    }
}
