package com.brouken.player;

import android.media.MediaFormat;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;

/** Color metadata observed for one player, from track to MediaCodec. */
final class VideoColorReport {
    private static final String UNAVAILABLE = "unavailable";

    // The playback thread owns the codec configuration. The report reads one immutable observation.
    private String configured = UNAVAILABLE;
    @Nullable private volatile Observation latest;

    void onConfigured(Object periodUid, @Nullable ColorInfo track, String config) {
        configured = config;
        latest = new Observation(periodUid, track, config, UNAVAILABLE);
    }

    void onOutput(Object periodUid, @Nullable ColorInfo track, String output) {
        latest = new Observation(periodUid, track, configured, output);
    }

    void onReleased() {
        // Keep the last observation for an error report after teardown, but do not carry the
        // configuration over to a different codec.
        configured = UNAVAILABLE;
    }

    void appendTo(StringBuilder report, @Nullable Object periodUid, @Nullable Format video) {
        final Observation observed = latest;
        final Observation current = observed != null && observed.periodUid.equals(periodUid)
                ? observed : null;
        if (video == null && current == null) {
            return;
        }
        final ColorInfo track = video != null ? video.colorInfo : current.track;
        report.append("\nVideo color: track [").append(describeTrack(track))
                .append("] → last MediaCodec config [")
                .append(current != null ? current.config : UNAVAILABLE)
                .append("] → MediaCodec output [")
                .append(current != null ? current.output : UNAVAILABLE).append(']');
    }

    static String describeCodec(@Nullable MediaFormat format) {
        if (format == null) {
            return UNAVAILABLE;
        }
        return describe(colorKey(format, MediaFormat.KEY_COLOR_STANDARD),
                colorKey(format, MediaFormat.KEY_COLOR_TRANSFER),
                colorKey(format, MediaFormat.KEY_COLOR_RANGE));
    }

    private static String describeTrack(@Nullable ColorInfo color) {
        return color == null ? UNAVAILABLE
                : describe(color.colorSpace, color.colorTransfer, color.colorRange);
    }

    private static int colorKey(MediaFormat format, String key) {
        try {
            return format.containsKey(key) ? format.getInteger(key) : Format.NO_VALUE;
        } catch (ClassCastException | NullPointerException malformedValue) {
            return Format.NO_VALUE;
        }
    }

    private static String describe(int standard, int transfer, int range) {
        return standardName(standard) + " / " + transferName(transfer) + " / " + rangeName(range);
    }

    private static String standardName(int standard) {
        switch (standard) {
            case C.COLOR_SPACE_BT601: return "BT.601";
            case MediaFormat.COLOR_STANDARD_BT601_NTSC: return "BT.601 (NTSC)";
            case C.COLOR_SPACE_BT709: return "BT.709";
            case C.COLOR_SPACE_BT2020: return "BT.2020";
            default: return unknownValue(standard);
        }
    }

    private static String transferName(int transfer) {
        switch (transfer) {
            case C.COLOR_TRANSFER_LINEAR: return "linear";
            case C.COLOR_TRANSFER_SRGB: return "sRGB";
            case C.COLOR_TRANSFER_SDR: return "SDR";
            case C.COLOR_TRANSFER_GAMMA_2_2: return "gamma 2.2";
            case C.COLOR_TRANSFER_ST2084: return "PQ";
            case C.COLOR_TRANSFER_HLG: return "HLG";
            default: return unknownValue(transfer);
        }
    }

    private static String rangeName(int range) {
        switch (range) {
            case C.COLOR_RANGE_LIMITED: return "limited";
            case C.COLOR_RANGE_FULL: return "full";
            default: return unknownValue(range);
        }
    }

    private static String unknownValue(int value) {
        return value == Format.NO_VALUE || value == 0 ? "unknown" : "value " + value;
    }

    private static final class Observation {
        final Object periodUid;
        @Nullable final ColorInfo track;
        final String config;
        final String output;

        Observation(Object periodUid, @Nullable ColorInfo track, String config, String output) {
            this.periodUid = periodUid;
            this.track = track;
            this.config = config;
            this.output = output;
        }
    }
}
