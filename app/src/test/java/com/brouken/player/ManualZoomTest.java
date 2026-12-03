package com.brouken.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class ManualZoomTest {
    @Test
    public void heightAdjustmentKeepsFittedWidth() {
        final ManualZoom zoom = new ManualZoom(100, 100, 120);
        assertEquals(1f, zoom.scaleX(), 0.0001f);
        assertEquals(1.2f, zoom.scaleY(), 0.0001f);
    }

    @Test
    public void storedZoomRestoresAllThreeValues() {
        final ManualZoom zoom = ManualZoom.decode(new ManualZoom(125, 80, 120).encode());
        assertNotNull(zoom);
        assertEquals(125, zoom.zoom);
        assertEquals(80, zoom.width);
        assertEquals(120, zoom.height);
        assertEquals(1f, zoom.scaleX(), 0.0001f);
        assertEquals(1.5f, zoom.scaleY(), 0.0001f);
    }

    @Test
    public void noOverrideIsDifferentFromAnExplicitResetToFit() {
        assertNull(ManualZoom.decode(null));
        final ManualZoom reset = ManualZoom.decode(ManualZoom.FIT.encode());
        assertNotNull(reset);
        assertEquals(1f, reset.scaleX(), 0.0001f);
        assertEquals(1f, reset.scaleY(), 0.0001f);
    }

    @Test
    public void invalidStoredValuesAreIgnored() {
        assertNull(ManualZoom.decode("100|100|100|"));
        assertNull(ManualZoom.decode("100|100|NaN"));
        assertNull(ManualZoom.decode("100|100|201"));
        assertNull(ManualZoom.decode("49|100|100"));
    }
}
