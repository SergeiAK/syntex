package com.brouken.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Per-playback-session state for live progress PUT callbacks (Wave 3.1 contract).
 *
 * <p>Handles all five triggers (periodic while playing, pause when position changed, item switch,
 * {@code STATE_ENDED}, and {@code onStop}/{@code finish}), guarantees strictly monotonic per-item
 * {@code position_ts}, and tracks whether every opened item's latest snapshot was confirmed {@code 2xx}.
 */
final class ProgressSession implements ProgressQueue.Listener {

    static final class ItemMeta {
        final Integer season;
        final Integer episode;
        final String progressSource;

        ItemMeta(final Integer season, final Integer episode, final String progressSource) {
            this.season = season;
            this.episode = episode;
            this.progressSource = progressSource;
        }
    }

    private final ProgressQueue queue;
    private final PlaylistRequest.ProgressConfig config;
    private final List<ItemMeta> items;
    private final ProgressQueue.Clock clock;

    private final Object lock = new Object();
    private final Map<Integer, Long> lastTsByItem = new HashMap<>();
    private final Map<Integer, Long> durationsMs = new HashMap<>();
    private final Map<Integer, Long> lastSentPosByItem = new HashMap<>();
    private final Map<Integer, Boolean> lastSentEndedByItem = new HashMap<>();
    private final Set<Integer> openedItems = new HashSet<>();
    private final Map<Integer, Long> latestTsByItem = new HashMap<>();
    private final Map<Integer, Long> confirmedTsByItem = new HashMap<>();

    private long lastPeriodicElapsedMs = -1L;
    private boolean wasPlaying;

    ProgressSession(final ProgressQueue queue,
                    final PlaylistRequest.ProgressConfig config,
                    final List<ItemMeta> items,
                    final ProgressQueue.Clock clock) {
        this.queue = queue;
        this.config = config;
        this.items = new ArrayList<>(items);
        this.clock = clock;
        for (int i = 0; i < this.items.size(); i++) {
            final long queuedTs = queue.lastQueuedTs(config.url, i);
            if (queuedTs > 0L) {
                lastTsByItem.put(i, queuedTs);
            }
        }
    }

    static ProgressSession forPlaylist(final ProgressQueue queue, final PlaylistRequest request) {
        if (queue == null || request == null || request.progress == null) {
            return null;
        }
        final List<ItemMeta> metas = new ArrayList<>(request.items.size());
        for (PlaylistRequest.Item item : request.items) {
            metas.add(new ItemMeta(item.season, item.episode, item.progressSource));
        }
        return new ProgressSession(queue, request.progress, metas, System::currentTimeMillis);
    }

    static ProgressSession forSingle(final ProgressQueue queue,
                                     final PlaylistRequest.ProgressConfig config,
                                     final Integer season,
                                     final Integer episode,
                                     final String progressSource) {
        if (queue == null || config == null) {
            return null;
        }
        return new ProgressSession(queue, config,
                Collections.singletonList(new ItemMeta(season, episode, progressSource)),
                System::currentTimeMillis);
    }

    void noteDuration(final int itemIndex, final long durationMs) {
        if (durationMs > 0L) {
            synchronized (lock) {
                durationsMs.put(itemIndex, durationMs);
            }
        }
    }

    void onPlayingTick(final int itemIndex, final long positionMs, final long durationMs, final long elapsedMs) {
        if (!isValidItem(itemIndex)) {
            return;
        }
        noteDuration(itemIndex, durationMs);
        final long intervalMs = config.intervalSec * 1000L;
        final boolean shouldSend;
        synchronized (lock) {
            if (lastPeriodicElapsedMs < 0L) {
                lastPeriodicElapsedMs = elapsedMs;
                shouldSend = false;
            } else if (elapsedMs - lastPeriodicElapsedMs >= intervalMs) {
                lastPeriodicElapsedMs = elapsedMs;
                shouldSend = true;
            } else {
                shouldSend = false;
            }
        }
        if (shouldSend) {
            send(itemIndex, Math.max(0L, positionMs), resolveDuration(itemIndex, durationMs), false);
        }
    }

    void onIsPlayingChanged(final boolean isPlaying,
                            final int itemIndex,
                            final long positionMs,
                            final long durationMs,
                            final boolean isEnded,
                            final boolean hasValidPosition,
                            final long elapsedMs) {
        noteDuration(itemIndex, durationMs);
        final boolean shouldSend;
        synchronized (lock) {
            if (isPlaying) {
                wasPlaying = true;
                if (lastPeriodicElapsedMs < 0L) {
                    lastPeriodicElapsedMs = elapsedMs;
                }
                shouldSend = false;
            } else if (wasPlaying && !isEnded && hasValidPosition && isValidItem(itemIndex)) {
                wasPlaying = false;
                final long clampedPos = Math.max(0L, positionMs);
                final Long prevPos = lastSentPosByItem.get(itemIndex);
                shouldSend = prevPos == null || prevPos != clampedPos;
            } else {
                wasPlaying = false;
                shouldSend = false;
            }
        }
        if (shouldSend) {
            send(itemIndex, Math.max(0L, positionMs), resolveDuration(itemIndex, durationMs), false);
        }
    }

    void onItemLeaving(final int oldIndex, final long oldPositionMs, final long oldDurationMs, final boolean playedToEnd) {
        synchronized (lock) {
            lastPeriodicElapsedMs = -1L;
            if (!isValidItem(oldIndex)) {
                return;
            }
            if (Boolean.TRUE.equals(lastSentEndedByItem.get(oldIndex)) && !playedToEnd) {
                return;
            }
        }
        noteDuration(oldIndex, oldDurationMs);
        final long duration = resolveDuration(oldIndex, oldDurationMs);
        final long position = playedToEnd && duration > 0L ? duration : Math.max(0L, oldPositionMs);
        send(oldIndex, position, duration, playedToEnd);
    }

    void onEnded(final int itemIndex, final long positionMs, final long durationMs) {
        synchronized (lock) {
            wasPlaying = false;
            lastPeriodicElapsedMs = -1L;
        }
        if (!isValidItem(itemIndex)) {
            return;
        }
        noteDuration(itemIndex, durationMs);
        final long duration = resolveDuration(itemIndex, durationMs);
        final long position = duration > 0L ? duration : Math.max(0L, positionMs);
        send(itemIndex, position, duration, true);
    }

    void onStopOrFinish(final int itemIndex,
                        final long positionMs,
                        final long durationMs,
                        final boolean hasValidPosition) {
        final boolean shouldSend;
        synchronized (lock) {
            wasPlaying = false;
            if (!hasValidPosition || !isValidItem(itemIndex)) {
                shouldSend = false;
            } else if (Boolean.TRUE.equals(lastSentEndedByItem.get(itemIndex))) {
                shouldSend = false;
            } else {
                final long clampedPos = Math.max(0L, positionMs);
                final Long prevPos = lastSentPosByItem.get(itemIndex);
                shouldSend = prevPos == null || prevPos != clampedPos;
            }
        }
        if (shouldSend) {
            noteDuration(itemIndex, durationMs);
            send(itemIndex, Math.max(0L, positionMs), resolveDuration(itemIndex, durationMs), false);
        }
    }

    boolean awaitAndIsSynced(final long timeoutMs) {
        queue.awaitSession(config.url, timeoutMs);
        return isAllSynced();
    }

    boolean isAllSynced() {
        synchronized (lock) {
            if (openedItems.isEmpty()) {
                return false;
            }
            for (Integer itemIndex : openedItems) {
                final Long latest = latestTsByItem.get(itemIndex);
                final Long confirmed = confirmedTsByItem.get(itemIndex);
                if (latest == null || confirmed == null || confirmed < latest) {
                    return false;
                }
            }
            return true;
        }
    }

    long[] saveLastTs(final int size) {
        final long[] saved = new long[Math.max(0, size)];
        synchronized (lock) {
            for (int i = 0; i < saved.length; i++) {
                final Long ts = lastTsByItem.get(i);
                saved[i] = ts != null ? ts : 0L;
            }
        }
        return saved;
    }

    void restoreLastTs(final long[] saved) {
        if (saved == null) {
            return;
        }
        synchronized (lock) {
            for (int i = 0; i < saved.length; i++) {
                if (saved[i] > 0L) {
                    final Long current = lastTsByItem.get(i);
                    if (current == null || saved[i] > current) {
                        lastTsByItem.put(i, saved[i]);
                    }
                }
            }
        }
    }

    @Override
    public void onConfirmed(final String url, final int itemIndex, final long positionTs) {
        if (!config.url.equals(url)) {
            return;
        }
        synchronized (lock) {
            final Long prev = confirmedTsByItem.get(itemIndex);
            if (prev == null || positionTs > prev) {
                confirmedTsByItem.put(itemIndex, positionTs);
            }
        }
    }

    @Override
    public void onDropped(final String url, final int itemIndex, final long positionTs) {
        // Deliberately leaves confirmedTsByItem unchanged so progress_synced stays false.
    }

    private void send(final int itemIndex, final long positionMs, final long durationMs, final boolean ended) {
        final ItemMeta meta = items.get(itemIndex);
        final boolean watched = ProgressQueue.isWatched(positionMs, durationMs, config.watchedPercent, ended);
        final long ts;
        synchronized (lock) {
            final Long prev = lastTsByItem.get(itemIndex);
            final long prevTs = prev != null ? prev : 0L;
            ts = Math.max(clock.currentTimeMillis(), prevTs + 1L);
            lastTsByItem.put(itemIndex, ts);
            lastSentPosByItem.put(itemIndex, positionMs);
            lastSentEndedByItem.put(itemIndex, ended);
            openedItems.add(itemIndex);
            latestTsByItem.put(itemIndex, ts);
        }
        final ProgressQueue.Snapshot snapshot = new ProgressQueue.Snapshot(
                config.url,
                config.token,
                itemIndex,
                positionMs,
                durationMs,
                watched,
                ts,
                meta.season,
                meta.episode,
                meta.progressSource,
                config.expiresAtMs);
        queue.enqueue(snapshot, this);
    }

    private long resolveDuration(final int itemIndex, final long durationMs) {
        if (durationMs > 0L) {
            return durationMs;
        }
        synchronized (lock) {
            final Long known = durationsMs.get(itemIndex);
            return known != null ? known : 0L;
        }
    }

    private boolean isValidItem(final int itemIndex) {
        return itemIndex >= 0 && itemIndex < items.size();
    }
}
