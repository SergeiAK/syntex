package com.brouken.player;

import androidx.annotation.Nullable;

/** Three percentages relative to the fitted picture. */
final class ManualZoom {
    static final int MIN = 50;
    static final int MAX = 200;
    static final ManualZoom FIT = new ManualZoom(100, 100, 100);

    final int zoom;
    final int width;
    final int height;

    ManualZoom(int zoom, int width, int height) {
        this.zoom = zoom;
        this.width = width;
        this.height = height;
    }

    float scaleX() {
        return zoom * width / 10_000f;
    }

    float scaleY() {
        return zoom * height / 10_000f;
    }

    String encode() {
        return zoom + "|" + width + "|" + height;
    }

    @Nullable
    static ManualZoom decode(@Nullable String value) {
        if (value == null) {
            return null;
        }
        final String[] parts = value.split("\\|", -1);
        if (parts.length != 3) {
            return null;
        }
        try {
            final int zoom = Integer.parseInt(parts[0]);
            final int width = Integer.parseInt(parts[1]);
            final int height = Integer.parseInt(parts[2]);
            return inRange(zoom) && inRange(width) && inRange(height)
                    ? new ManualZoom(zoom, width, height) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean inRange(int percent) {
        return percent >= MIN && percent <= MAX;
    }
}
