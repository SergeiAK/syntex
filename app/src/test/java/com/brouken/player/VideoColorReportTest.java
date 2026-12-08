package com.brouken.player;

import static org.junit.Assert.assertEquals;

import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;

import org.junit.Test;

public class VideoColorReportTest {
    private static final ColorInfo PQ = new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .build();

    @Test
    public void keepsKnownFieldsWhenColorMetadataIsPartial() {
        final ColorInfo partial = new ColorInfo.Builder()
                .setColorTransfer(C.COLOR_TRANSFER_HLG)
                .build();
        final Format video = new Format.Builder().setColorInfo(partial).build();

        assertEquals("\nVideo color: track [unknown / HLG / unknown]"
                        + " → last MediaCodec config [unavailable] → MediaCodec output [unavailable]",
                report(new VideoColorReport(), "episode-1", video));
    }

    @Test
    public void usesCodecConfigurationForReusedCodecOnlyAfterNewEpisodeHasOutput() {
        final VideoColorReport colors = new VideoColorReport();
        colors.onConfigured("episode-1", PQ, "BT.2020 / PQ / limited");
        colors.onOutput("episode-1", PQ, "BT.709 / SDR / full");

        assertEquals("", report(colors, "episode-2", null));
        colors.onOutput("episode-2", PQ, "BT.2020 / PQ / full");
        assertEquals("\nVideo color: track [BT.2020 / PQ / limited]"
                        + " → last MediaCodec config [BT.2020 / PQ / limited]"
                        + " → MediaCodec output [BT.2020 / PQ / full]",
                report(colors, "episode-2", null));
    }

    @Test
    public void retainsFailedConfigurationForReportAndDropsPreviousOutput() {
        final VideoColorReport colors = new VideoColorReport();
        colors.onConfigured("episode-1", PQ, "BT.2020 / PQ / limited");
        colors.onOutput("episode-1", PQ, "BT.2020 / PQ / full");
        colors.onReleased();
        colors.onConfigured("episode-1", PQ, "unknown / PQ / unknown");
        colors.onReleased();

        assertEquals("\nVideo color: track [BT.2020 / PQ / limited]"
                        + " → last MediaCodec config [unknown / PQ / unknown]"
                        + " → MediaCodec output [unavailable]",
                report(colors, "episode-1", null));
    }

    private static String report(VideoColorReport colors, String periodUid, Format video) {
        final StringBuilder report = new StringBuilder();
        colors.appendTo(report, periodUid, video);
        return report.toString();
    }
}
