package com.brouken.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class ProgressSessionTest {

    private static final class RecordingStore implements ProgressQueue.Store {
        @Override
        public List<ProgressQueue.Entry> load() {
            return new ArrayList<>();
        }

        @Override
        public void save(List<ProgressQueue.Entry> entries) {
        }
    }

    private static PlaylistRequest.ProgressConfig config(int intervalSec, int watchedPercent) {
        final PlaylistRequest.ProgressConfig c = new PlaylistRequest.ProgressConfig();
        c.url = "https://hub.local/playback/session/1";
        c.token = "tok";
        c.intervalSec = intervalSec;
        c.watchedPercent = watchedPercent;
        return c;
    }

    private static ProgressQueue newQueue(List<JSONObject> sent, AtomicInteger status, AtomicLong clock) {
        final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor();
        exec.shutdownNow();
        return new ProgressQueue((url, token, body) -> {
            try {
                sent.add(new JSONObject(body));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            return status.get();
        }, new RecordingStore(), clock::get, exec);
    }

    @Test
    public void periodicPauseSwitchEndedAndStopTriggersWorkWithDedup() throws Exception {
        final List<JSONObject> sent = new ArrayList<>();
        final AtomicInteger status = new AtomicInteger(200);
        final AtomicLong clock = new AtomicLong(1_000_000L);
        final ProgressQueue queue = newQueue(sent, status, clock);

        final List<ProgressSession.ItemMeta> items = Arrays.asList(
                new ProgressSession.ItemMeta(1, 1, "{\"name\":\"jellyfin\",\"item\":\"e1\"}"),
                new ProgressSession.ItemMeta(1, 2, "{\"name\":\"jellyfin\",\"item\":\"e2\"}"));
        final ProgressSession session = new ProgressSession(queue, config(30, 90), items, clock::get);

        assertFalse("no items opened yet", session.isAllSynced());

        // Start playing at elapsed 0.
        session.onIsPlayingChanged(true, 0, 0L, 100_000L, false, true, 0L);
        session.onPlayingTick(0, 15_000L, 100_000L, 15_000L);
        queue.processDue();
        assertTrue(sent.isEmpty());

        // Periodic tick at 30s.
        session.onPlayingTick(0, 30_000L, 100_000L, 30_000L);
        queue.processDue();
        assertEquals(1, sent.size());
        assertEquals(30_000L, sent.get(0).getLong("position_ms"));
        assertFalse(sent.get(0).getBoolean("watched"));
        assertEquals(1_000_000L, sent.get(0).getLong("position_ts"));
        assertTrue(session.isAllSynced());

        // Pause at same position -> suppressed.
        session.onIsPlayingChanged(false, 0, 30_000L, 100_000L, false, true, 31_000L);
        queue.processDue();
        assertEquals(1, sent.size());

        // Resume then pause at new position (same wall-clock ms -> monotonic +1).
        session.onIsPlayingChanged(true, 0, 30_000L, 100_000L, false, true, 32_000L);
        session.onIsPlayingChanged(false, 0, 45_000L, 100_000L, false, true, 40_000L);
        queue.processDue();
        assertEquals(2, sent.size());
        assertEquals(45_000L, sent.get(1).getLong("position_ms"));
        assertEquals(1_000_001L, sent.get(1).getLong("position_ts"));

        // watchNextEpisode marks item 0 ended; subsequent non-auto discontinuity must not duplicate.
        session.onItemLeaving(0, 92_000L, 100_000L, true);
        session.onItemLeaving(0, 92_000L, 100_000L, false);
        queue.processDue();
        assertEquals(3, sent.size());
        assertEquals(100_000L, sent.get(2).getLong("position_ms"));
        assertTrue(sent.get(2).getBoolean("watched"));
        assertEquals(1_000_002L, sent.get(2).getLong("position_ts"));

        // Item 1 has its own independent position_ts sequence starting from clock (1_000_000).
        session.onEnded(1, 50_000L, 60_000L);
        queue.processDue();
        assertEquals(4, sent.size());
        assertEquals(60_000L, sent.get(3).getLong("position_ms"));
        assertTrue(sent.get(3).getBoolean("watched"));
        assertEquals(1_000_000L, sent.get(3).getLong("position_ts"));
        assertEquals("e2", sent.get(3).getJSONObject("source").getString("item"));

        // Stop after STATE_ENDED must not send a duplicate.
        session.onStopOrFinish(1, 60_000L, 60_000L, true);
        queue.processDue();
        assertEquals(4, sent.size());
        assertTrue(session.isAllSynced());
    }

    @Test
    public void progressSyncedIsFalseWhenAnyOpenedItemFails() {
        final List<JSONObject> sent = new ArrayList<>();
        final AtomicInteger status = new AtomicInteger(200);
        final AtomicLong clock = new AtomicLong(5_000L);
        final ProgressQueue queue = newQueue(sent, status, clock);

        final List<ProgressSession.ItemMeta> items = Arrays.asList(
                new ProgressSession.ItemMeta(1, 1, null),
                new ProgressSession.ItemMeta(1, 2, null));
        final ProgressSession session = new ProgressSession(queue, config(30, 90), items, clock::get);

        // Item 0 confirmed.
        session.onStopOrFinish(0, 10_000L, 100_000L, true);
        queue.processDue();
        assertTrue(session.isAllSynced());

        // Item 1 fails with 500.
        status.set(500);
        session.onStopOrFinish(1, 20_000L, 100_000L, true);
        queue.processDue();
        assertFalse(session.isAllSynced());

        // Item 1 recovers with 200.
        status.set(200);
        queue.drainNow();
        queue.processDue();
        assertTrue(session.isAllSynced());

        // Item 1 terminal 404 keeps progress_synced false.
        status.set(404);
        session.onStopOrFinish(1, 30_000L, 100_000L, true);
        queue.processDue();
        assertFalse(session.isAllSynced());
    }
}
