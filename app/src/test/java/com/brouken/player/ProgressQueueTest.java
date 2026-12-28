package com.brouken.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicLong;

public class ProgressQueueTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private static final class RecordingStore implements ProgressQueue.Store {
        List<ProgressQueue.Entry> saved = new ArrayList<>();
        int saveCount;

        @Override
        public List<ProgressQueue.Entry> load() {
            return new ArrayList<>(saved);
        }

        @Override
        public void save(List<ProgressQueue.Entry> entries) {
            saveCount++;
            saved = new ArrayList<>(entries);
        }
    }

    private static final class RecordingListener implements ProgressQueue.Listener {
        final List<String> confirmed = new ArrayList<>();
        final List<String> dropped = new ArrayList<>();

        @Override
        public void onConfirmed(String url, int itemIndex, long positionTs) {
            confirmed.add(itemIndex + "@" + positionTs);
        }

        @Override
        public void onDropped(String url, int itemIndex, long positionTs) {
            dropped.add(itemIndex + "@" + positionTs);
        }
    }

    private static final class Call {
        final String url;
        final String token;
        final String body;

        Call(String url, String token, String body) {
            this.url = url;
            this.token = token;
            this.body = body;
        }
    }

    private static ScheduledExecutorService manualExecutor() {
        return java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "test-noop");
            t.setDaemon(true);
            return t;
        });
    }

    @Test
    public void buildPayloadJsonHandlesMovieAndEpisodeWithOpaqueSource() throws Exception {
        final ProgressQueue.Snapshot movie = new ProgressQueue.Snapshot(
                "https://hub/s/1", null, 0, 12_000L, 100_000L, false, 1000L,
                null, null, null, null);
        final JSONObject movieJson = new JSONObject(ProgressQueue.buildPayloadJson(movie));
        assertEquals(12_000L, movieJson.getLong("position_ms"));
        assertEquals(100_000L, movieJson.getLong("duration_ms"));
        assertFalse(movieJson.getBoolean("watched"));
        assertEquals(1000L, movieJson.getLong("position_ts"));
        assertFalse(movieJson.has("season"));
        assertFalse(movieJson.has("episode"));
        assertFalse(movieJson.has("source"));

        final ProgressQueue.Snapshot episode = new ProgressQueue.Snapshot(
                "https://hub/s/2", "tok", 1, 95_000L, 100_000L, true, 2000L,
                2, 5, "{\"name\":\"kinopub\",\"item\":\"12345\",\"video\":1}", null);
        final JSONObject epJson = new JSONObject(ProgressQueue.buildPayloadJson(episode));
        assertEquals(2, epJson.getInt("season"));
        assertEquals(5, epJson.getInt("episode"));
        assertTrue(epJson.getBoolean("watched"));
        final JSONObject source = epJson.getJSONObject("source");
        assertEquals("kinopub", source.getString("name"));
        assertEquals("12345", source.getString("item"));
        assertEquals(1, source.getInt("video"));
    }

    @Test
    public void isWatchedChecksBoundaryAndEnded() {
        assertFalse(ProgressQueue.isWatched(89_999L, 100_000L, 90, false));
        assertTrue(ProgressQueue.isWatched(90_000L, 100_000L, 90, false));
        assertFalse(ProgressQueue.isWatched(500L, 0L, 90, false));
        assertTrue(ProgressQueue.isWatched(0L, 0L, 90, true));
    }

    @Test
    public void coalescesSameItemAndKeepsDifferentItemsSeparate() {
        final List<Call> calls = new ArrayList<>();
        final RecordingStore store = new RecordingStore();
        final AtomicLong now = new AtomicLong(1_000L);
        final ScheduledExecutorService exec = manualExecutor();
        exec.shutdownNow();
        final ProgressQueue queue = new ProgressQueue((url, token, body) -> {
            calls.add(new Call(url, token, body));
            return 200;
        }, store, now::get, exec);

        final RecordingListener listener = new RecordingListener();
        queue.enqueue(new ProgressQueue.Snapshot("https://hub/s/1", "t1", 0, 1000L, 10_000L, false, 10L, null, null, null, null), listener);
        queue.enqueue(new ProgressQueue.Snapshot("https://hub/s/1", "t1", 0, 5000L, 10_000L, false, 20L, null, null, null, null), listener);
        queue.enqueue(new ProgressQueue.Snapshot("https://hub/s/1", null, 1, 2000L, 10_000L, false, 15L, 1, 2, null, null), listener);

        assertEquals(2, queue.pendingCount());
        queue.processDue();
        assertEquals(2, calls.size());
        assertEquals("t1", calls.get(0).token);
        assertTrue(calls.get(0).body.contains("\"position_ms\":5000"));
        assertNull(calls.get(1).token);
        assertTrue(calls.get(1).body.contains("\"position_ms\":2000"));
        assertEquals(0, queue.pendingCount());
        assertEquals(2, listener.confirmed.size());
        assertTrue(listener.dropped.isEmpty());
    }

    @Test
    public void handlesTerminalStatusesAndExpiryWithoutRetry() {
        final int[] terminalCodes = {400, 401, 404, 410};
        for (int code : terminalCodes) {
            final RecordingStore store = new RecordingStore();
            final AtomicLong now = new AtomicLong(1_000L);
            final ScheduledExecutorService exec = manualExecutor();
            exec.shutdownNow();
            final ProgressQueue queue = new ProgressQueue((url, token, body) -> code, store, now::get, exec);
            final RecordingListener listener = new RecordingListener();
            queue.enqueue(new ProgressQueue.Snapshot("https://hub/s/1", "tok", 0, 100L, 1000L, false, 1L, null, null, null, null), listener);
            queue.processDue();
            assertEquals("code " + code, 0, queue.pendingCount());
            assertTrue("code " + code, listener.confirmed.isEmpty());
            assertEquals("code " + code, 1, listener.dropped.size());
        }

        final AtomicLong now = new AtomicLong(5_000L);
        final ScheduledExecutorService exec = manualExecutor();
        exec.shutdownNow();
        final List<Call> calls = new ArrayList<>();
        final ProgressQueue queue = new ProgressQueue((url, token, body) -> {
            calls.add(new Call(url, token, body));
            return 200;
        }, new RecordingStore(), now::get, exec);
        final RecordingListener listener = new RecordingListener();
        queue.enqueue(new ProgressQueue.Snapshot("https://hub/s/exp", "tok", 0, 100L, 1000L, false, 1L, null, null, null, 5_000L), listener);
        queue.processDue();
        assertTrue(calls.isEmpty());
        assertEquals(1, listener.dropped.size());
        assertEquals(0, queue.pendingCount());
    }

    @Test
    public void backsOffAndPersistsOnRetryableErrors() {
        final RecordingStore store = new RecordingStore();
        final AtomicLong now = new AtomicLong(10_000L);
        final ScheduledExecutorService exec = manualExecutor();
        exec.shutdownNow();
        final int[] attempt = {0};
        final ProgressQueue queue = new ProgressQueue((url, token, body) -> {
            attempt[0]++;
            if (attempt[0] == 1) {
                throw new IOException("offline");
            }
            if (attempt[0] <= 5) {
                return 503;
            }
            return 204;
        }, store, now::get, exec);

        final RecordingListener listener = new RecordingListener();
        queue.enqueue(new ProgressQueue.Snapshot("https://hub/s/retry", "tok", 0, 1000L, 10_000L, false, 1L, null, null, null, null), listener);

        final long[] expectedDelays = {5_000L, 15_000L, 30_000L, 60_000L, 60_000L};
        for (int i = 0; i < expectedDelays.length; i++) {
            queue.processDue();
            assertEquals(1, queue.pendingCount());
            assertEquals(1, store.saved.size());
            assertEquals(i + 1, store.saved.get(0).attempts);
            assertEquals(now.get() + expectedDelays[i], store.saved.get(0).nextRetryAtMs);
            now.addAndGet(expectedDelays[i]);
        }

        queue.processDue();
        assertEquals(0, queue.pendingCount());
        assertTrue(store.saved.isEmpty());
        assertEquals(1, listener.confirmed.size());
    }

    @Test
    public void atomicFileStoreRoundTripsAndDeletesWhenEmpty() throws Exception {
        final File file = new File(temp.getRoot(), "progress_queue.json");
        final ProgressQueue.AtomicFileStore store = new ProgressQueue.AtomicFileStore(file);
        assertTrue(store.load().isEmpty());

        final List<ProgressQueue.Entry> entries = new ArrayList<>();
        entries.add(new ProgressQueue.Entry(
                new ProgressQueue.Snapshot("https://hub/s/9", "secret", 2, 42_000L, 90_000L, false,
                        777L, 1, 3, "{\"name\":\"jellyfin\",\"item\":\"id-3\"}", 999_999L),
                2, 12345L, null));
        store.save(entries);
        assertTrue(file.exists());

        final List<ProgressQueue.Entry> loaded = store.load();
        assertEquals(1, loaded.size());
        final ProgressQueue.Entry e = loaded.get(0);
        assertEquals("https://hub/s/9", e.snapshot.url);
        assertEquals("secret", e.snapshot.token);
        assertEquals(2, e.snapshot.itemIndex);
        assertEquals(42_000L, e.snapshot.positionMs);
        assertEquals(90_000L, e.snapshot.durationMs);
        assertEquals(777L, e.snapshot.positionTs);
        assertEquals(Integer.valueOf(1), e.snapshot.season);
        assertEquals(Integer.valueOf(3), e.snapshot.episode);
        assertEquals("{\"name\":\"jellyfin\",\"item\":\"id-3\"}", e.snapshot.progressSource);
        assertEquals(Long.valueOf(999_999L), e.snapshot.expiresAtMs);
        assertEquals(2, e.attempts);
        assertEquals(12345L, e.nextRetryAtMs);

        store.save(new ArrayList<>());
        assertFalse(file.exists());
    }
}
