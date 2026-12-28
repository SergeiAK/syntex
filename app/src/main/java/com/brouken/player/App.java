package com.brouken.player;

import android.app.Application;
import android.os.SystemClock;

import androidx.appcompat.app.AppCompatDelegate;

import com.brouken.player.skip.SegmentFinder;

public class App extends Application {

    /**
     * Process start, captured when this class is loaded — the first app code to run. Used by the error
     * report's uptime line. Written when there was still an API 23 build to serve, before minSdk 24
     * made Process.getStartElapsedRealtime() available everywhere; kept because it answers the same.
     */
    static final long START_ELAPSED = SystemClock.elapsedRealtime();

    @Override
    public void onCreate() {
        super.onCreate();
        // Before any screen reads them: the settings screen is an entry point of its own, and a value
        // left by a withdrawn option would otherwise sit there unnamed until something played.
        Prefs.migrateWithdrawnValues(
                androidx.preference.PreferenceManager.getDefaultSharedPreferences(this));
        // Before the browser reads them, which it does with no Prefs of its own (Prefs.readPositions).
        Prefs.migrateToSyncKeys(this);
        // Here rather than in PlayerActivity, because "System" appearance resolves to whatever default
        // is in force and this is the only place guaranteed to have run. Prefs.isLight answers false on
        // a television whatever the system says, and Prefs.getNightMode leaves "System" UNSPECIFIED so
        // it defers to this default - but SettingsActivity is an APPLICATION_PREFERENCES entry point,
        // so it can be the first activity in the process. Set in PlayerActivity, the default was not yet
        // there: a television reporting a light or undefined night mode got the light Material base with
        // the dark accent overlay on top - dark grounds lettered in near-black.
        if (Utils.isTvBox(this)) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
        }
        // The defaults the settings screen would otherwise write the first time somebody opens it -
        // androidx.preference persists every default as it inflates. Written here instead, before any
        // playback, because the player compares the whole preference store across a trip to that screen
        // (Prefs.snapshot): three dozen keys appearing at once while a film is paused behind it read as
        // "a setting changed" and rebuilt the player - over a torrent server, a stream re-opened from
        // zero for a screen that was opened and closed. false: existing choices are never overwritten.
        // Two defaults depend on the device, which the XML cannot say: written first, or the XML's
        // would be stored in their place and every later read would find it (a fresh install on a
        // Shield kept 59.94 Hz under a 23.976 film, 27.10.2026).
        final android.content.SharedPreferences stored =
                androidx.preference.PreferenceManager.getDefaultSharedPreferences(this);
        final boolean tv = Utils.isTvBox(this);
        final android.content.SharedPreferences.Editor deviceDefaults = stored.edit();
        if (!stored.contains("frameRateMatching")) {
            deviceDefaults.putBoolean("frameRateMatching", tv);
        }
        if (!stored.contains("allowSystemFrameRate")) {
            deviceDefaults.putBoolean("allowSystemFrameRate", !tv);
        }
        deviceDefaults.apply();
        androidx.preference.PreferenceManager.setDefaultValues(this, R.xml.root_preferences, false);
        // After the defaults, so writing them is not taken for a choice made at this moment.
        Sync.watchSettings(this);
        // Lets the skip-segment lookups honour the caching their sources ask for (see the method).
        SegmentFinder.setCacheDir(getCacheDir());
        // Drain any persisted live progress updates from a previous session.
        ProgressQueue.init(this);
        // Any uncaught crash lands on ErrorActivity.
        ErrorActivity.installCrashHandler(this);
    }
}
