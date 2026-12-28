package com.brouken.player;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;

import androidx.core.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Background delivery queue for live playback progress PUT callbacks (Wave 3.1 contract).
 *
 * <p>Keeps at most one latest unsent snapshot per {@code (session_url, item_index)}, persists
 * retryable entries via {@link AtomicFile}, backs off {@code 5 -> 15 -> 30 -> 60 s}, drops
 * terminal statuses ({@code 400/401/404/410}) or expired sessions, and never logs tokens or
 * authorization headers.
 */
final class ProgressQueue {

    private static final String QUEUE_FILE_NAME = "progress_queue.json";
    private static final MediaType JSON_MEDIA_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final long[] BACKOFF_MS = {5_000L, 15_000L, 30_000L, 60_000L};

    interface Listener {
        void onConfirmed(String url, int itemIndex, long positionTs);

        void onDropped(String url, int itemIndex, long positionTs);
    }

    interface Transport {
        int put(String url, String token, String jsonBody) throws IOException;
    }

    interface Clock {
        long currentTimeMillis();
    }

    interface Store {
        List<Entry> load();

        void save(List<Entry> entries);
    }

    static final class Snapshot {
        final String url;
        final String token;
        final int itemIndex;
        final long positionMs;
        final long durationMs;
        final boolean watched;
        final long positionTs;
        final Integer season;
        final Integer episode;
        final String progressSource;
        final Long expiresAtMs;

        Snapshot(final String url,
                 final String token,
                 final int itemIndex,
                 final long positionMs,
                 final long durationMs,
                 final boolean watched,
                 final long positionTs,
                 final Integer season,
                 final Integer episode,
                 final String progressSource,
                 final Long expiresAtMs) {
            this.url = url;
            this.token = token;
            this.itemIndex = itemIndex;
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.watched = watched;
            this.positionTs = positionTs;
            this.season = season;
            this.episode = episode;
            this.progressSource = progressSource;
            this.expiresAtMs = expiresAtMs;
        }
    }

    static final class Entry {
        final Snapshot snapshot;
        int attempts;
        long nextRetryAtMs;
        transient Listener listener;
        transient boolean inFlight;

        Entry(final Snapshot snapshot, final int attempts, final long nextRetryAtMs, final Listener listener) {
            this.snapshot = snapshot;
            this.attempts = attempts;
            this.nextRetryAtMs = nextRetryAtMs;
            this.listener = listener;
        }
    }

    private static volatile ProgressQueue instance;

    private final Object lock = new Object();
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Transport transport;
    private final Store store;
    private final Clock clock;
    private final ScheduledExecutorService executor;
    private boolean networkRegistered;

    ProgressQueue(final Transport transport, final Store store, final Clock clock) {
        this(transport, store, clock, Executors.newSingleThreadScheduledExecutor(runnable -> {
            final Thread thread = new Thread(runnable, "syntex-progress");
            thread.setDaemon(true);
            return thread;
        }));
    }

    ProgressQueue(final Transport transport,
                  final Store store,
                  final Clock clock,
                  final ScheduledExecutorService executor) {
        this.transport = transport;
        this.store = store;
        this.clock = clock;
        this.executor = executor;
        final List<Entry> loaded = store != null ? store.load() : null;
        if (loaded != null) {
            final long now = clock.currentTimeMillis();
            boolean changed = false;
            synchronized (lock) {
                for (Entry entry : loaded) {
                    if (entry == null || entry.snapshot == null || entry.snapshot.url == null) {
                        changed = true;
                        continue;
                    }
                    if (isExpired(entry.snapshot, now)) {
                        changed = true;
                        continue;
                    }
                    entries.put(key(entry.snapshot.url, entry.snapshot.itemIndex), entry);
                }
            }
            if (changed) {
                persistLockedSnapshot();
            }
        }
    }

    static ProgressQueue init(final Context context) {
        final Context app = context.getApplicationContext();
        final ProgressQueue queue = get(app);
        queue.registerNetworkCallback(app);
        queue.drainNow();
        return queue;
    }

    static ProgressQueue get(final Context context) {
        ProgressQueue existing = instance;
        if (existing != null) {
            return existing;
        }
        synchronized (ProgressQueue.class) {
            if (instance == null) {
                final Context app = context.getApplicationContext();
                instance = new ProgressQueue(
                        new OkHttpTransport(),
                        new AtomicFileStore(new File(app.getFilesDir(), QUEUE_FILE_NAME)),
                        System::currentTimeMillis);
            }
            return instance;
        }
    }

    static boolean isWatched(final long positionMs, final long durationMs, final int watchedPercent, final boolean ended) {
        return ended || (durationMs > 0 && positionMs * 100L >= durationMs * watchedPercent);
    }

    static boolean isTerminalStatus(final int code) {
        return code == 400 || code == 401 || code == 404 || code == 410;
    }

    static long backoffMs(final int attempt) {
        if (attempt <= 1) {
            return BACKOFF_MS[0];
        }
        if (attempt == 2) {
            return BACKOFF_MS[1];
        }
        if (attempt == 3) {
            return BACKOFF_MS[2];
        }
        return BACKOFF_MS[3];
    }

    static String buildPayloadJson(final Snapshot snapshot) {
        final JSONObject obj = new JSONObject();
        try {
            obj.put("position_ms", snapshot.positionMs);
            obj.put("duration_ms", snapshot.durationMs);
            obj.put("watched", snapshot.watched);
            obj.put("position_ts", snapshot.positionTs);
            if (snapshot.season != null) {
                obj.put("season", snapshot.season);
            }
            if (snapshot.episode != null) {
                obj.put("episode", snapshot.episode);
            }
            if (snapshot.progressSource != null) {
                obj.put("source", new JSONObject(snapshot.progressSource));
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException("Invalid progress payload", e);
        }
        return obj.toString();
    }

    static String serializeEntries(final List<Entry> list) {
        final JSONArray array = new JSONArray();
        for (Entry entry : list) {
            final Snapshot s = entry.snapshot;
            final JSONObject obj = new JSONObject();
            try {
                obj.put("url", s.url);
                if (s.token != null) {
                    obj.put("token", s.token);
                }
                obj.put("item_index", s.itemIndex);
                obj.put("position_ms", s.positionMs);
                obj.put("duration_ms", s.durationMs);
                obj.put("watched", s.watched);
                obj.put("position_ts", s.positionTs);
                if (s.season != null) {
                    obj.put("season", s.season);
                }
                if (s.episode != null) {
                    obj.put("episode", s.episode);
                }
                if (s.progressSource != null) {
                    obj.put("progress_source", s.progressSource);
                }
                if (s.expiresAtMs != null) {
                    obj.put("expires_at", s.expiresAtMs);
                }
                obj.put("attempts", entry.attempts);
                obj.put("next_retry_at", entry.nextRetryAtMs);
                array.put(obj);
            } catch (JSONException ignored) {
                // Skip malformed entry rather than failing the whole queue.
            }
        }
        return array.toString();
    }

    static List<Entry> deserializeEntries(final String json) throws JSONException {
        final List<Entry> result = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) {
            return result;
        }
        final JSONArray array = new JSONArray(json);
        for (int i = 0; i < array.length(); i++) {
            final JSONObject obj = array.optJSONObject(i);
            if (obj == null) {
                continue;
            }
            final String url = obj.optString("url", "");
            if (url.isEmpty()) {
                continue;
            }
            final String token = obj.has("token") && !obj.isNull("token") ? obj.optString("token", null) : null;
            final int itemIndex = obj.optInt("item_index", 0);
            final long positionMs = obj.optLong("position_ms", 0L);
            final long durationMs = obj.optLong("duration_ms", 0L);
            final boolean watched = obj.optBoolean("watched", false);
            final long positionTs = obj.optLong("position_ts", 0L);
            final Integer season = obj.has("season") && !obj.isNull("season") ? obj.optInt("season") : null;
            final Integer episode = obj.has("episode") && !obj.isNull("episode") ? obj.optInt("episode") : null;
            final String progressSource = obj.has("progress_source") && !obj.isNull("progress_source")
                    ? obj.optString("progress_source", null) : null;
            final Long expiresAtMs = obj.has("expires_at") && !obj.isNull("expires_at")
                    ? obj.optLong("expires_at") : null;
            final int attempts = obj.optInt("attempts", 0);
            final long nextRetryAtMs = obj.optLong("next_retry_at", 0L);
            final Snapshot snapshot = new Snapshot(url, token, itemIndex, positionMs, durationMs, watched,
                    positionTs, season, episode, progressSource, expiresAtMs);
            result.add(new Entry(snapshot, attempts, nextRetryAtMs, null));
        }
        return result;
    }

    void enqueue(final Snapshot snapshot, final Listener listener) {
        if (snapshot == null || snapshot.url == null) {
            return;
        }
        final String entryKey = key(snapshot.url, snapshot.itemIndex);
        boolean dropped = false;
        boolean changed = false;
        final long now = clock.currentTimeMillis();
        synchronized (lock) {
            if (isExpired(snapshot, now)) {
                final Entry removed = entries.remove(entryKey);
                changed = removed != null;
                dropped = true;
                lock.notifyAll();
            } else {
                entries.put(entryKey, new Entry(snapshot, 0, 0L, listener));
                lock.notifyAll();
            }
        }
        if (dropped) {
            if (changed) {
                persistLockedSnapshot();
            }
            if (listener != null) {
                listener.onDropped(snapshot.url, snapshot.itemIndex, snapshot.positionTs);
            }
            return;
        }
        scheduleSoon(0L);
    }

    void drainNow() {
        boolean hasEntries;
        synchronized (lock) {
            hasEntries = !entries.isEmpty();
            for (Entry entry : entries.values()) {
                entry.nextRetryAtMs = 0L;
            }
            lock.notifyAll();
        }
        if (hasEntries) {
            scheduleSoon(0L);
        }
    }

    long lastQueuedTs(final String url, final int itemIndex) {
        if (url == null) {
            return 0L;
        }
        synchronized (lock) {
            final Entry entry = entries.get(key(url, itemIndex));
            return entry != null ? entry.snapshot.positionTs : 0L;
        }
    }

    /**
     * Waits up to {@code timeoutMs} for ready or in-flight entries of {@code url} to finish.
     * Returns immediately if remaining entries are waiting on retry backoff so {@code finish()}
     * does not stall when offline.
     */
    void awaitSession(final String url, final long timeoutMs) {
        if (url == null || timeoutMs <= 0L) {
            return;
        }
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        synchronized (lock) {
            while (hasActiveOrReadyLocked(url, clock.currentTimeMillis())) {
                final long remainingNs = deadline - System.nanoTime();
                if (remainingNs <= 0L) {
                    break;
                }
                final long waitMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNs));
                try {
                    lock.wait(waitMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    int pendingCount() {
        synchronized (lock) {
            return entries.size();
        }
    }

    /** Processes all currently due entries synchronously (useful for unit tests and worker loop). */
    void processDue() {
        while (true) {
            final Entry current;
            final String entryKey;
            final long now = clock.currentTimeMillis();
            synchronized (lock) {
                Entry found = null;
                String foundKey = null;
                for (Map.Entry<String, Entry> mapEntry : entries.entrySet()) {
                    final Entry candidate = mapEntry.getValue();
                    if (!candidate.inFlight && candidate.nextRetryAtMs <= now) {
                        found = candidate;
                        foundKey = mapEntry.getKey();
                        break;
                    }
                }
                if (found == null) {
                    return;
                }
                found.inFlight = true;
                current = found;
                entryKey = foundKey;
            }
            deliverEntry(entryKey, current);
        }
    }

    private void deliverEntry(final String entryKey, final Entry current) {
        final Snapshot snapshot = current.snapshot;
        final long nowBefore = clock.currentTimeMillis();
        if (isExpired(snapshot, nowBefore)) {
            final Listener listener = removeIfSameTs(entryKey, snapshot.positionTs, current.listener);
            persistLockedSnapshot();
            if (listener != null) {
                listener.onDropped(snapshot.url, snapshot.itemIndex, snapshot.positionTs);
            }
            return;
        }

        final String body = buildPayloadJson(snapshot);
        int statusCode = -1;
        IOException error = null;
        try {
            statusCode = transport.put(snapshot.url, snapshot.token, body);
        } catch (IOException e) {
            error = e;
        }

        if (statusCode >= 200 && statusCode < 300) {
            final Listener listener = removeIfSameTs(entryKey, snapshot.positionTs, current.listener);
            persistLockedSnapshot();
            if (listener != null) {
                listener.onConfirmed(snapshot.url, snapshot.itemIndex, snapshot.positionTs);
            }
            return;
        }

        if (isTerminalStatus(statusCode)) {
            Utils.log("progress: dropped item=" + snapshot.itemIndex + " status=" + statusCode);
            final Listener listener = removeIfSameTs(entryKey, snapshot.positionTs, current.listener);
            persistLockedSnapshot();
            if (listener != null) {
                listener.onDropped(snapshot.url, snapshot.itemIndex, snapshot.positionTs);
            }
            return;
        }

        final long nowAfter = clock.currentTimeMillis();
        boolean droppedExpired = false;
        long retryDelayMs = 0L;
        Listener listenerToDrop = null;
        synchronized (lock) {
            final Entry live = entries.get(entryKey);
            if (live != null && live.snapshot.positionTs == snapshot.positionTs) {
                live.inFlight = false;
                live.attempts++;
                retryDelayMs = backoffMs(live.attempts);
                final long nextAt = nowAfter + retryDelayMs;
                if (isExpired(snapshot, nextAt)) {
                    entries.remove(entryKey);
                    droppedExpired = true;
                    listenerToDrop = live.listener;
                } else {
                    live.nextRetryAtMs = nextAt;
                }
            } else {
                // A newer coalesced snapshot arrived while this PUT was in flight.
                retryDelayMs = 0L;
            }
            lock.notifyAll();
        }
        persistLockedSnapshot();
        if (error != null) {
            Utils.log("progress: retry item=" + snapshot.itemIndex + " error=" + error.getClass().getSimpleName());
        } else {
            Utils.log("progress: retry item=" + snapshot.itemIndex + " status=" + statusCode);
        }
        if (droppedExpired) {
            if (listenerToDrop != null) {
                listenerToDrop.onDropped(snapshot.url, snapshot.itemIndex, snapshot.positionTs);
            }
        } else if (retryDelayMs > 0L) {
            scheduleSoon(retryDelayMs);
        } else {
            scheduleSoon(0L);
        }
    }

    private Listener removeIfSameTs(final String entryKey, final long positionTs, final Listener fallbackListener) {
        synchronized (lock) {
            final Entry live = entries.get(entryKey);
            if (live != null && live.snapshot.positionTs == positionTs) {
                entries.remove(entryKey);
                lock.notifyAll();
                return live.listener != null ? live.listener : fallbackListener;
            }
            lock.notifyAll();
            return null;
        }
    }

    private boolean hasActiveOrReadyLocked(final String url, final long now) {
        for (Entry entry : entries.values()) {
            if (!url.equals(entry.snapshot.url)) {
                continue;
            }
            if (entry.inFlight || entry.nextRetryAtMs <= now) {
                return true;
            }
        }
        return false;
    }

    private void persistLockedSnapshot() {
        if (store == null) {
            return;
        }
        final List<Entry> copy;
        synchronized (lock) {
            copy = new ArrayList<>(entries.size());
            for (Entry entry : entries.values()) {
                copy.add(new Entry(entry.snapshot, entry.attempts, entry.nextRetryAtMs, null));
            }
        }
        store.save(copy);
    }

    private void scheduleSoon(final long delayMs) {
        try {
            executor.schedule(this::processDue, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
        } catch (RuntimeException ignored) {
            // Executor already shut down in tests.
        }
    }

    private void registerNetworkCallback(final Context app) {
        synchronized (lock) {
            if (networkRegistered) {
                return;
            }
            networkRegistered = true;
        }
        try {
            final ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(final Network network) {
                        drainNow();
                    }
                });
            }
        } catch (RuntimeException ignored) {
            // Network state unavailable or denied on this device.
        }
    }

    private static boolean isExpired(final Snapshot snapshot, final long nowMs) {
        return snapshot.expiresAtMs != null && nowMs >= snapshot.expiresAtMs;
    }

    private static String key(final String url, final int itemIndex) {
        return url + '\0' + itemIndex;
    }

    private static final class OkHttpTransport implements Transport {
        private final OkHttpClient client = PlayerActivity.MEDIA_HTTP_CLIENT.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build();

        @Override
        public int put(final String url, final String token, final String jsonBody) throws IOException {
            final Request.Builder builder = new Request.Builder()
                    .url(url)
                    .put(RequestBody.create(jsonBody, JSON_MEDIA_TYPE));
            if (token != null && !token.isEmpty()) {
                builder.header("Authorization", "Bearer " + token);
            }
            try (Response response = client.newCall(builder.build()).execute()) {
                return response.code();
            }
        }
    }

    static final class AtomicFileStore implements Store {
        private final AtomicFile atomicFile;

        AtomicFileStore(final File file) {
            this.atomicFile = new AtomicFile(file);
        }

        @Override
        public List<Entry> load() {
            if (!atomicFile.getBaseFile().exists()) {
                return new ArrayList<>();
            }
            try (FileInputStream in = atomicFile.openRead()) {
                final byte[] data = new byte[Math.max(1024, (int) Math.min(1024 * 1024, atomicFile.getBaseFile().length()))];
                final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                int read;
                while ((read = in.read(data)) != -1) {
                    out.write(data, 0, read);
                }
                return deserializeEntries(new String(out.toByteArray(), StandardCharsets.UTF_8));
            } catch (IOException | JSONException e) {
                Utils.log("progress: failed to read queue: " + e.getClass().getSimpleName());
                return new ArrayList<>();
            }
        }

        @Override
        public void save(final List<Entry> entries) {
            if (entries == null || entries.isEmpty()) {
                atomicFile.delete();
                return;
            }
            final byte[] bytes = serializeEntries(entries).getBytes(StandardCharsets.UTF_8);
            FileOutputStream out = null;
            try {
                out = atomicFile.startWrite();
                out.write(bytes);
                atomicFile.finishWrite(out);
            } catch (IOException e) {
                if (out != null) {
                    atomicFile.failWrite(out);
                }
                Utils.log("progress: failed to write queue: " + e.getClass().getSimpleName());
            }
        }
    }
}
