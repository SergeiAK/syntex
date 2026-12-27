package com.brouken.player;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.XmlResourceParser;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.documentfile.provider.DocumentFile;
import androidx.preference.PreferenceManager;

import org.json.JSONException;
import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * This device's side of {@link SyncData}: gathering it out of where the player keeps things, putting
 * a merged document back, and the file it travels in when it is carried by hand.
 *
 * <p>Three switches decide what goes, each on its own: positions, watched marks, settings. They are
 * read on both ends - an export leaves out what is off here, and an import takes nothing into a
 * section that is off here, whatever the file holds.
 */
final class Sync {

    static final String PREF_POSITIONS = "syncPositions";
    static final String PREF_WATCHED = "syncWatched";
    static final String PREF_SETTINGS = "syncSettings";
    /** The folder shared by every box, as a uri; empty when there is none. Stays on this device. */
    static final String PREF_FOLDER = "syncFolder";
    /** Discovery-hub's address, {@code http://host:port}; empty when there is none. Stays here. */
    static final String PREF_HUB = "syncHub";
    /** Bearer token for Discovery-hub {@code /sync/*}; empty when none is required. Stays here. */
    static final String PREF_HUB_TOKEN = "syncHubToken";
    /** What the last run with the folder did, one line for the settings screen. Not on the screen's XML. */
    static final String PREF_FOLDER_STATUS = "syncFolderStatus";
    /** The name of this device's own file in the folder, chosen once (see {@link #ownFile}). */
    private static final String PREF_OWN_FILE = "syncOwnFile";

    /**
     * Settings that describe this box and its screen rather than the viewer, so they stay where
     * they are: what the Shield and the Dune need for frame rate, audio and decoding is not the same
     * (decided 30.10.2026). The nickname is a person in a room, and two boxes under one name are
     * one person twice; the room password is a secret and has no business in a file on a share.
     * The sync switches themselves stay too, or an import could switch off what it was asked to do.
     */
    private static final Set<String> STAYS_HERE = new HashSet<>(Arrays.asList(
            "frameRateMatching", "refreshRateMultiple", "skip24p", "displayResolutionMatching",
            "modeSwitchPauseMs", "allowSystemFrameRate",
            "audioPassthrough", "audioPassthroughForce", "audioSyncMs", "audioPassthroughSyncMs",
            "decoderPriority", "tunneling", "mapDV7ToHevc", "refuseDolbyVision", "removeHdr10Plus",
            "backBufferMs", "allFilesAccess",
            "togetherNick", "togetherPassword",
            PREF_POSITIONS, PREF_WATCHED, PREF_SETTINGS, PREF_FOLDER, PREF_HUB, PREF_HUB_TOKEN));

    /** When each setting was last changed by hand here - kept apart from the settings themselves. */
    private static final String TIMES = "sync_setting_times";

    /**
     * Values being written by an import, with the time they carry. The change listener runs after
     * the write, on the main thread, so it is told the time this way rather than by a flag that the
     * write would have long cleared.
     */
    private static final Map<String, Long> ARRIVING = new ConcurrentHashMap<>();

    // Held here: SharedPreferences keeps its listeners weakly, and a lambda nobody holds is collected.
    private static SharedPreferences.OnSharedPreferenceChangeListener listener;
    private static Set<String> settingKeys;

    private Sync() {
    }

    /**
     * Starts writing down when each setting is changed, which is what a merge decides by. A value
     * that was never changed has no time and loses to any that has one - it is a default, or a
     * choice made before this was kept.
     */
    static void watchSettings(final Context context) {
        final Context app = context.getApplicationContext();
        final Set<String> keys = settingKeys(app);
        final SharedPreferences times = app.getSharedPreferences(TIMES, Context.MODE_PRIVATE);
        listener = (prefs, key) -> {
            if (key == null || !keys.contains(key)) {
                return;
            }
            final Long carried = ARRIVING.remove(key);
            times.edit().putLong(key, carried != null ? carried : System.currentTimeMillis()).apply();
        };
        PreferenceManager.getDefaultSharedPreferences(app).registerOnSharedPreferenceChangeListener(listener);
    }

    /**
     * The settings that travel: every key on the settings screen, less those that stay here. Read
     * off the screen's own XML, so a setting added there travels without being listed twice.
     */
    static synchronized Set<String> settingKeys(final Context context) {
        if (settingKeys != null) {
            return settingKeys;
        }
        final Set<String> keys = new LinkedHashSet<>();
        try (XmlResourceParser xml = context.getResources().getXml(R.xml.root_preferences)) {
            for (int event = xml.next(); event != XmlPullParser.END_DOCUMENT; event = xml.next()) {
                if (event != XmlPullParser.START_TAG) {
                    continue;
                }
                for (int i = 0; i < xml.getAttributeCount(); i++) {
                    if ("key".equals(xml.getAttributeName(i))) {
                        keys.add(xml.getAttributeValue(i));
                    }
                }
            }
        } catch (final Exception e) {
            Utils.log("sync: settings keys unreadable: " + e);
        }
        keys.removeAll(STAYS_HERE);
        settingKeys = Collections.unmodifiableSet(keys);
        return settingKeys;
    }

    /** What this device has, in the sections switched on here. */
    static SyncData collect(final Context context) {
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        final SyncData data = new SyncData();
        data.device = deviceName(context);
        data.written = System.currentTimeMillis();
        if (prefs.getBoolean(PREF_POSITIONS, true)) {
            final Map<String, Long> lengths = Prefs.readLengths(context);
            final Map<String, Long> times = Prefs.readPositionTimes(context);
            for (final Map.Entry<String, Long> entry : Prefs.readPositions(context).entrySet()) {
                final String key = entry.getKey();
                if (!SyncKey.portable(key)) {
                    continue;
                }
                final Long length = lengths.get(key);
                final Long at = times.get(key);
                data.positions.put(key, new SyncData.Position(at == null ? 0 : at, entry.getValue(),
                        length == null ? 0 : length));
            }
        }
        if (prefs.getBoolean(PREF_WATCHED, true)) {
            for (final Map.Entry<String, Long> entry : Prefs.readWatched(context).entrySet()) {
                if (SyncKey.portable(entry.getKey())) {
                    final long at = entry.getValue();
                    data.watched.put(entry.getKey(), new SyncData.Mark(Math.abs(at), at > 0));
                }
            }
        }
        if (prefs.getBoolean(PREF_SETTINGS, true)) {
            final SharedPreferences times = context.getSharedPreferences(TIMES, Context.MODE_PRIVATE);
            final Map<String, ?> all = prefs.getAll();
            for (final String key : settingKeys(context)) {
                final Object value = all.get(key);
                if (value != null) {
                    data.settings.put(key, new SyncData.Setting(times.getLong(key, 0), value));
                }
            }
        }
        return data;
    }

    /**
     * Takes from {@code incoming} what is newer than what is here, in the sections switched on here,
     * and writes it where the player reads it. Off the main thread: it is files.
     */
    static SyncData.Taken apply(final Context context, final SyncData incoming) {
        final SyncData here = collect(context);
        final SyncData offered = new SyncData();
        // Only what this device would have sent itself: a section switched off here stays as it is,
        // and a setting that stays here, or that this build does not have, is not taken.
        if (sectionOn(context, PREF_POSITIONS)) {
            offered.positions.putAll(incoming.positions);
        }
        if (sectionOn(context, PREF_WATCHED)) {
            offered.watched.putAll(incoming.watched);
        }
        if (sectionOn(context, PREF_SETTINGS)) {
            for (final Map.Entry<String, SyncData.Setting> entry : incoming.settings.entrySet()) {
                if (settingKeys(context).contains(entry.getKey())) {
                    offered.settings.put(entry.getKey(), entry.getValue());
                }
            }
        }
        final SyncData.Taken taken = here.merge(offered);
        for (final String key : taken.positions) {
            final SyncData.Position p = here.positions.get(key);
            Prefs.rememberSynced(context, key, p.position, p.length, p.at);
        }
        for (final String key : taken.watched) {
            final SyncData.Mark mark = here.watched.get(key);
            Prefs.markWatched(context, key, mark.watched, mark.at);
        }
        if (!taken.settings.isEmpty()) {
            final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            final Map<String, ?> all = prefs.getAll();
            final SharedPreferences.Editor editor = prefs.edit();
            final SharedPreferences.Editor stamps =
                    context.getSharedPreferences(TIMES, Context.MODE_PRIVATE).edit();
            for (final String key : new LinkedHashSet<>(taken.settings)) {
                final SyncData.Setting setting = here.settings.get(key);
                final Object had = all.get(key);
                // A value of another type than the one stored here is from a build that kept the
                // key differently; written, it would throw on the next read of it.
                if (had != null && had.getClass() != setting.value.getClass()
                        && !(had instanceof Set && setting.value instanceof Set)) {
                    taken.settings.remove(key);
                    continue;
                }
                ARRIVING.put(key, setting.at);
                put(editor, key, setting.value);
                stamps.putLong(key, setting.at);
            }
            editor.commit();
            // Written here as well as by the listener: off the main thread the listener runs later,
            // and a run that writes this box's document straight after would send the value with
            // no time - measured on the Dune 30.10, a taken setting went out as "at": 0.
            stamps.commit();
        }
        return taken;
    }

    // ---- The shared folder ------------------------------------------------------------------
    //
    // Every box writes one file of its own into the folder and reads everybody's. Nobody writes a
    // file another box writes, so two boxes playing at once cannot lose each other's work to a race;
    // what one of them wrote while the other was reading is read on the next run. A file half
    // written when it is read fails to parse and is skipped for that run.

    private static final ExecutorService FOLDER = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "sync-folder");
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    /** A run is waiting on the executor: asking again adds nothing. */
    private static final AtomicBoolean QUEUED = new AtomicBoolean();
    /**
     * How soon after a run an unforced one is skipped - a browser shown five times a minute. Short:
     * a minute let a box walked to straight from the other one miss what it had just written.
     */
    private static final long QUIET_MS = 15_000;
    private static volatile long lastRun;

    /** What a run did, for the screen that asked. */
    static final class FolderRun {
        int taken;
        int read;
        int unreadable;
        /** This device's file as written, or null when the run failed before it could write. */
        String written;
        /** A position or a watched mark came in: a list on screen is drawn from out of date maps. */
        boolean changedPlayback;
    }

    interface Done {
        void done(FolderRun run);
    }

    static Uri folder(final Context context) {
        final String stored = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(PREF_FOLDER, "");
        return stored.isEmpty() ? null : Uri.parse(stored);
    }

    static void setFolder(final Context context, final Uri folder) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(PREF_FOLDER, folder == null ? "" : folder.toString())
                .remove(PREF_FOLDER_STATUS)
                .apply();
    }

    /**
     * Reads every box's file in the folder and writes this one's, on a thread of its own, when a
     * folder is set. Unforced it is skipped within QUIET_MS of the last run - the browser asks on
     * every return to it; the player forces it on leaving a video, which is when there is something
     * new to say. {@code done} runs on that thread, and only after a run that happened.
     */
    static void withFolder(final Context context, final boolean force, final Done done) {
        final Context app = context.getApplicationContext();
        if (!shared(app)) {
            return;
        }
        if (!force && System.currentTimeMillis() - lastRun < QUIET_MS) {
            return;
        }
        if (!QUEUED.compareAndSet(false, true)) {
            return;
        }
        FOLDER.execute(() -> {
            QUEUED.set(false);
            final FolderRun run = runFolder(app);
            if (run != null && done != null) {
                done.done(run);
            }
        });
    }

    /** Whether there is anywhere to sync with: a folder, the hub, or both. */
    static boolean shared(final Context context) {
        return folder(context) != null || hub(context) != null;
    }

    /**
     * One run, here and now, with the folder and with the hub - whichever are set; null when
     * neither is. Each is on its own: a NAS that is asleep does not stop the hub, nor the other way
     * round. Says how it went in {@link #PREF_FOLDER_STATUS}, one part per place.
     */
    static FolderRun runFolder(final Context context) {
        final Uri folder = folder(context);
        final String hub = hub(context);
        if (folder == null && hub == null) {
            return null;
        }
        lastRun = System.currentTimeMillis();
        final FolderRun run = new FolderRun();
        final String stamp = new SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(new Date());
        final StringBuilder status = new StringBuilder(stamp);
        if (folder != null) {
            status.append(" — ").append(runPart(context, run,
                    context.getString(R.string.pref_sync_part_folder), () -> fromFolder(context, folder)));
        }
        if (hub != null) {
            status.append(" — ").append(runPart(context, run,
                    context.getString(R.string.pref_sync_part_hub), () -> fromHub(context, hub)));
        }
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(PREF_FOLDER_STATUS, status.toString()).apply();
        return run;
    }

    /** One place's part of a run: what was read and taken there, or why it could not be. */
    private interface Place {
        /** Reads everybody else's document, takes from each, writes this device's; @return counts */
        FolderRun exchange() throws Exception;
    }

    private static String runPart(final Context context, final FolderRun total, final String label,
                                  final Place place) {
        try {
            final FolderRun part = place.exchange();
            total.taken += part.taken;
            total.read += part.read;
            total.unreadable += part.unreadable;
            total.changedPlayback |= part.changedPlayback;
            total.written = part.written;
            return context.getString(R.string.pref_sync_part, label, part.read, part.taken)
                    + (part.unreadable > 0 ? " " + context.getString(
                    R.string.pref_sync_folder_status_unreadable, part.unreadable) : "");
        } catch (final Exception e) {
            Utils.log("sync: " + label + " failed: " + e);
            return context.getString(R.string.pref_sync_part_failed, label, String.valueOf(e.getMessage()));
        }
    }

    /** Takes what is newer from one document of another box, counting it into {@code run}. */
    private static void take(final Context context, final FolderRun run, final String from,
                             final String text) {
        try {
            final SyncData.Taken taken = apply(context, SyncData.fromJson(text));
            run.taken += taken.total();
            run.changedPlayback |= !taken.positions.isEmpty() || !taken.watched.isEmpty();
            run.read++;
        } catch (final JSONException e) {
            // Another box's document is not this box's to fix: skipped, counted and said.
            Utils.log("sync: " + from + " skipped: " + e);
            run.unreadable++;
        }
    }

    private static FolderRun fromFolder(final Context context, final Uri folder) throws Exception {
        final FolderRun run = new FolderRun();
        final String own = ownFile(context);
        for (final DocumentFile file : list(context, folder)) {
            final String name = file.getName();
            if (name == null || name.equals(own) || !name.startsWith("syntex-")
                    || !name.toLowerCase(Locale.ROOT).endsWith(".json")) {
                continue;
            }
            final String text;
            try {
                text = new String(SubtitleSave.read(context, file.getUri()), StandardCharsets.UTF_8);
            } catch (final IOException e) {
                Utils.log("sync: " + name + " unreadable: " + e);
                run.unreadable++;
                continue;
            }
            take(context, run, name, text);
        }
        write(context, folder, own, collect(context).toJson().getBytes(StandardCharsets.UTF_8));
        run.written = own;
        return run;
    }

    // ---- Discovery-hub ----------------------------------------------------------------------
    //
    // The same exchange as the folder, over http: the hub keeps one document per box and merges
    // nothing (lampa-media-stack, curator/syncdocs.py). PUT /sync/{device} stores this box's,
    // GET /sync?except={device} hands back everybody else's as {"documents": [...]}.

    @androidx.annotation.Nullable
    static String hub(final Context context) {
        final String stored = PreferenceManager.getDefaultSharedPreferences(context)
                .getString(PREF_HUB, "").trim();
        if (stored.isEmpty()) {
            return null;
        }
        final String withScheme = stored.contains("://") ? stored : "http://" + stored;
        return withScheme.replaceAll("/+$", "");
    }

    static boolean isDeviceLocal(final String key) {
        return STAYS_HERE.contains(key);
    }

    @androidx.annotation.Nullable
    static String normalizeHubToken(@androidx.annotation.Nullable final String stored) {
        if (stored == null) {
            return null;
        }
        final String trimmed = stored.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @androidx.annotation.Nullable
    static String hubToken(final Context context) {
        return normalizeHubToken(PreferenceManager.getDefaultSharedPreferences(context)
                .getString(PREF_HUB_TOKEN, ""));
    }

    static okhttp3.Request.Builder applyHubAuth(final okhttp3.Request.Builder builder,
                                                @androidx.annotation.Nullable final String token) {
        final String normalized = normalizeHubToken(token);
        if (normalized != null) {
            builder.header("Authorization", "Bearer " + normalized);
        }
        return builder;
    }

    /** What this box is called on the hub: its file's name without the wrapping. */
    static String hubDevice(final Context context) {
        // The hub takes at most 80 characters of [A-Za-z0-9._-], which is what ownFile is made of;
        // the tail is kept, since that is where the piece of the Android id is.
        final String device = ownFile(context).replaceAll("^syntex-|\\.json$", "");
        return device.length() > 80 ? device.substring(device.length() - 80) : device;
    }

    private static FolderRun fromHub(final Context context, final String hub) throws Exception {
        final FolderRun run = new FolderRun();
        final String device = hubDevice(context);
        final String token = hubToken(context);
        final okhttp3.Request list = applyHubAuth(
                new okhttp3.Request.Builder().url(hub + "/sync?except=" + Uri.encode(device)),
                token).build();
        try (okhttp3.Response response = PlayerActivity.MEDIA_HTTP_CLIENT.newCall(list).execute()) {
            final okhttp3.ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                throw new IOException("GET /sync " + response.code());
            }
            final org.json.JSONArray documents = new org.json.JSONObject(body.string())
                    .getJSONArray("documents");
            for (int i = 0; i < documents.length(); i++) {
                final org.json.JSONObject document = documents.optJSONObject(i);
                if (document == null) {
                    run.unreadable++;
                    continue;
                }
                take(context, run, "hub #" + i + " " + document.optString("device"), document.toString());
            }
        }
        final okhttp3.Request put = applyHubAuth(
                new okhttp3.Request.Builder()
                        .url(hub + "/sync/" + Uri.encode(device))
                        .put(okhttp3.RequestBody.create(collect(context).toJson().getBytes(StandardCharsets.UTF_8),
                                okhttp3.MediaType.parse("application/json"))),
                token).build();
        try (okhttp3.Response response = PlayerActivity.MEDIA_HTTP_CLIENT.newCall(put).execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("PUT /sync " + response.code());
            }
        }
        run.written = device;
        return run;
    }

    /**
     * This device's file in the folder: its name and a short piece of its Android id, so two boxes
     * of one model that nobody named are two files and not one written over by turns. Chosen once
     * and kept, so renaming the box does not leave its old file behind as a second device.
     */
    static String ownFile(final Context context) {
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        final String kept = prefs.getString(PREF_OWN_FILE, "");
        if (!kept.isEmpty()) {
            return kept;
        }
        String id = null;
        try {
            id = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (final Exception ignored) {
            // No id: the name alone, and a second unnamed box of the model has to be named.
        }
        final String name = "syntex-" + deviceName(context).replaceAll("[^A-Za-z0-9._-]+", "_")
                + (id == null || id.length() < 6 ? "" : "-" + id.substring(0, 6)) + ".json";
        prefs.edit().putString(PREF_OWN_FILE, name).apply();
        return name;
    }

    private static DocumentFile[] list(final Context context, final Uri folder) throws IOException {
        final String scheme = folder.getScheme();
        final DocumentFile dir;
        if ("file".equals(scheme)) {
            dir = DocumentFile.fromFile(new File(folder.getPath()));
        } else if (ContentResolver.SCHEME_CONTENT.equals(scheme)) {
            dir = DocumentFile.fromTreeUri(context, folder);
        } else {
            dir = NetworkFiles.folder(context, folder, "");
        }
        if (dir == null) {
            throw new IOException("Not a folder: " + folder);
        }
        final DocumentFile[] files = dir.listFiles();
        // A network folder that would not open lists as empty, with the reason kept aside - and an
        // empty folder is not a reason to go on and write as if it had been read.
        final Throwable failure = NetworkFiles.isNetwork(folder) ? NetworkFiles.failure() : null;
        if (failure != null) {
            throw failure instanceof IOException ? (IOException) failure : new IOException(failure);
        }
        return files;
    }

    /** Writes this device's file over the one it wrote last time. */
    private static void write(final Context context, final Uri folder, final String name,
                              final byte[] content) throws IOException {
        final String scheme = folder.getScheme();
        if ("file".equals(scheme)) {
            try (OutputStream out = new FileOutputStream(new File(folder.getPath(), name))) {
                out.write(content);
            }
            return;
        }
        if (SmbSessions.SCHEME.equals(scheme)) {
            SmbSessions.replace(context, folder.buildUpon().appendPath(name).build(), content);
            return;
        }
        if (DavFiles.speaks(folder)) {
            DavFiles.replace(context, folder.buildUpon().appendPath(name).build(), content,
                    "application/json");
            return;
        }
        final DocumentFile dir = DocumentFile.fromTreeUri(context, folder);
        if (dir == null) {
            throw new IOException("Not a folder: " + folder);
        }
        DocumentFile target = dir.findFile(name);
        if (target == null) {
            target = dir.createFile("application/json", name);
        }
        if (target == null) {
            throw new IOException("Folder refused " + name);
        }
        try (OutputStream out = context.getContentResolver().openOutputStream(target.getUri(), "wt")) {
            if (out == null) {
                throw new IOException("No stream for " + target.getUri());
            }
            out.write(content);
        }
    }

    private static boolean sectionOn(final Context context, final String key) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(key, true);
    }

    @SuppressWarnings("unchecked")
    private static void put(final SharedPreferences.Editor editor, final String key, final Object value) {
        if (value instanceof Boolean) {
            editor.putBoolean(key, (Boolean) value);
        } else if (value instanceof Integer) {
            editor.putInt(key, (Integer) value);
        } else if (value instanceof Long) {
            editor.putLong(key, (Long) value);
        } else if (value instanceof Float) {
            editor.putFloat(key, (Float) value);
        } else if (value instanceof String) {
            editor.putString(key, (String) value);
        } else if (value instanceof Set) {
            editor.putStringSet(key, (Set<String>) value);
        }
    }

    /** What the box is called in its own settings, for the file name and the reader of the file. */
    static String deviceName(final Context context) {
        String name = null;
        try {
            name = Settings.Global.getString(context.getContentResolver(), "device_name");
        } catch (final Exception ignored) {
            // A box that keeps no name of its own is named by its model below.
        }
        return name == null || name.trim().isEmpty() ? Build.MODEL : name.trim();
    }

    /** Whether an export can write into this folder: one on the device, on a share, or a granted tree. */
    static boolean canWriteInto(final Uri folder) {
        final String scheme = folder.getScheme();
        // A share is a folder inside one: the host itself, listing its shares, holds no files.
        return "file".equals(scheme) || DavFiles.speaks(folder)
                || SmbSessions.SCHEME.equals(scheme) && !folder.getPathSegments().isEmpty()
                || ContentResolver.SCHEME_CONTENT.equals(scheme);
    }

    /**
     * Writes this device's document into a folder as a new file, never over one already there -
     * {@code syntex-<box>-<date>.json}, with a number after it when the minute is taken.
     *
     * @return the name it was written under
     */
    static String exportTo(final Context context, final Uri folder) throws IOException, JSONException {
        final byte[] content = collect(context).toJson().getBytes(StandardCharsets.UTF_8);
        final String base = "syntex-" + deviceName(context).replaceAll("[^A-Za-z0-9._-]+", "_") + "-"
                + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new Date());
        for (int n = 1; n <= 9; n++) {
            final String name = base + (n == 1 ? "" : "-" + n) + ".json";
            if (create(context, folder, name, content)) {
                return name;
            }
        }
        throw new IOException("Every name for " + base + " is taken");
    }

    /** Reads a document and takes from it what is newer (see {@link #apply}). */
    static SyncData.Taken importFrom(final Context context, final Uri file) throws IOException, JSONException {
        final String text = new String(SubtitleSave.read(context, file), StandardCharsets.UTF_8);
        return apply(context, SyncData.fromJson(text));
    }

    /** @return false when the name is taken */
    private static boolean create(final Context context, final Uri folder, final String name,
                                  final byte[] content) throws IOException {
        final String scheme = folder.getScheme();
        if ("file".equals(scheme)) {
            final File target = new File(folder.getPath(), name);
            if (!target.createNewFile()) {
                return false;
            }
            try (OutputStream out = new FileOutputStream(target)) {
                out.write(content);
            }
            return true;
        }
        if (SmbSessions.SCHEME.equals(scheme)) {
            return SmbSessions.create(context, folder.buildUpon().appendPath(name).build(), content);
        }
        if (DavFiles.speaks(folder)) {
            return DavFiles.create(context, folder.buildUpon().appendPath(name).build(), content,
                    "application/json");
        }
        final DocumentFile dir = DocumentFile.fromTreeUri(context, folder);
        if (dir == null) {
            throw new IOException("Not a folder: " + folder);
        }
        if (dir.findFile(name) != null) {
            return false;
        }
        final DocumentFile target = dir.createFile("application/json", name);
        if (target == null) {
            throw new IOException("Folder refused " + name);
        }
        try (OutputStream out = context.getContentResolver().openOutputStream(target.getUri())) {
            if (out == null) {
                throw new IOException("No stream for " + target.getUri());
            }
            out.write(content);
        }
        return true;
    }
}
