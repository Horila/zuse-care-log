package io.github.horila.twa;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.DateFormat;
import java.util.Date;

/**
 * Keeps a walk going with the app closed: an ongoing notification with an End walk button,
 * and GPS that ends the walk once back home (same rule as the page's shouldAutoEnd).
 * Finished walks go into a queue the page drains with takeEntries(), so the log itself
 * stays in the WebView. Started only from the visible page, which is what lets a
 * location foreground service keep its while-in-use location in the background.
 */
public class WalkService extends Service implements LocationListener {
    static final String CHANNEL = "walk", WALK = "walk", QUEUE = "queue", TRACK = "track", EVE = "eve";
    /** Route points worse than this are dropped: network fixes would zigzag the line. */
    static final float TRACK_ACC = 35;
    static final String END = "io.github.horila.twa.END_WALK", NOT_TONIGHT = "io.github.horila.twa.NOT_TONIGHT",
            NOT_WALK = "io.github.horila.twa.NOT_A_WALK";
    /** Night walk: a fix must be this good to count as having left home. */
    static final float LEAVE_ACC = 35;
    static final int ONGOING = 4201, DONE = 4202;

    long start, grace, every, lastPt, until;
    double lat, lon, radius, maxAcc, leave;
    boolean home, ending, waiting, auto;
    JSONObject eveWalk;
    final Handler timer = new Handler(Looper.getMainLooper());
    String what = "walk", who = "Zuse's walk"; // kind and "Reggie's van trip" for the notifications

    /** json {start, lat, lon, radius, grace, acc, every, pet, kind}; lat is null when no home pin is set,
     *  every is seconds between route points (0 or missing = no route), pet is '' (Zuse) or 'reggie',
     *  kind is 'walk' or 'van'. */
    static void begin(Context ctx, String json) {
        // an app open re-arms the same walk: keep "auto" (the Not a walk button) for a walk the night wait started
        try {
            JSONObject old = new JSONObject(Reminders.prefs(ctx).getString(WALK, "")), nw = new JSONObject(json);
            if (old.optBoolean("auto") && old.optLong("start") == nw.optLong("start")) json = nw.put("auto", true).toString();
        } catch (Exception ignored) { }
        Reminders.prefs(ctx).edit().putString(WALK, json).remove(EVE).commit(); // a walk started by hand replaces the night-walk wait
        Intent i = new Intent(ctx, WalkService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i); else ctx.startService(i);
    }

    static synchronized void cancel(Context ctx) { // same lock as addPoint, or a fix landing mid-cancel writes the old route back
        Reminders.prefs(ctx).edit().remove(WALK).remove(TRACK).remove(EVE).commit();
        ctx.stopService(new Intent(ctx, WalkService.class));
    }

    /** Night walk: json {lat, lon, leave, until, walk:{...begin's json without start}}. Waits (from the visible page, so the
     *  location service may keep running) until the phone is `leave` m past the home pin, then starts the walk itself. */
    static void arm(Context ctx, String json) {
        Reminders.prefs(ctx).edit().putString(EVE, json).commit();
        Intent i = new Intent(ctx, WalkService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i); else ctx.startService(i);
    }

    /** Stop waiting for the night walk; a walk already running carries on. */
    static void disarm(Context ctx) {
        Reminders.prefs(ctx).edit().remove(EVE).commit();
        if (!Reminders.prefs(ctx).contains(WALK)) ctx.stopService(new Intent(ctx, WalkService.class));
    }

    /** Zuse's entries (the old page and the old bridge call this). */
    static String take(Context ctx) { return takeFor(ctx, ""); }

    /** Hand the page one dog's queued entries ("" = Zuse, entries with no pet too) and remove exactly those, in one step. */
    static synchronized String takeFor(Context ctx, String pet) {
        if (pet == null) pet = "";
        JSONArray all, mine = new JSONArray(), rest = new JSONArray();
        try { all = new JSONArray(Reminders.prefs(ctx).getString(QUEUE, "[]")); } catch (Exception e) { return "[]"; } // enqueue overwrites a corrupt queue
        for (int i = 0; i < all.length(); i++) {
            JSONObject e = all.optJSONObject(i);
            // an entry that isn't an object can't name a dog: it goes to Zuse's page, never silently dropped
            ((e != null ? e.optString("pet", "") : "").equals(pet) ? mine : rest).put(e != null ? e : all.opt(i));
        }
        if (mine.length() > 0) {
            if (rest.length() == 0) Reminders.prefs(ctx).edit().remove(QUEUE).commit();
            else Reminders.prefs(ctx).edit().putString(QUEUE, rest.toString()).commit();
        }
        return mine.toString();
    }

    static synchronized void enqueue(Context ctx, JSONObject entry) {
        JSONArray q;
        try { q = new JSONArray(Reminders.prefs(ctx).getString(QUEUE, "[]")); } catch (Exception e) { q = new JSONArray(); }
        q.put(entry);
        Reminders.prefs(ctx).edit().putString(QUEUE, q.toString()).commit();
    }

    /** The current walk's route as [[lat,lon,ms],...], or [] when there is none. */
    static synchronized String track(Context ctx) {
        try {
            long walk = new JSONObject(Reminders.prefs(ctx).getString(WALK, "")).optLong("start", -1);
            JSONObject t = new JSONObject(Reminders.prefs(ctx).getString(TRACK, "{}"));
            JSONArray p = t.optJSONArray("pts");
            return p != null && t.optLong("start", -2) == walk ? p.toString() : "[]";
        } catch (Exception e) { return "[]"; }
    }

    static synchronized void addPoint(Context ctx, long start, double lat, double lon, long t) {
        try {
            JSONObject tr = new JSONObject(Reminders.prefs(ctx).getString(TRACK, "{}"));
            if (tr.optLong("start", -1) != start) return;
            JSONArray pts = tr.optJSONArray("pts");
            if (pts == null) { pts = new JSONArray(); tr.put("pts", pts); }
            // ponytail: cap at ~14h of points at 10s; each point rewrites the whole prefs file. Move to an append-only file if longer walks matter.
            if (pts.length() >= 5000) return;
            pts.put(new JSONArray().put(Math.round(lat * 1e6) / 1e6).put(Math.round(lon * 1e6) / 1e6).put(t));
            Reminders.prefs(ctx).edit().putString(TRACK, tr.toString()).apply();
        } catch (Exception ignored) { }
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String act = intent == null ? null : intent.getAction();
        if (END.equals(act)) { finish(System.currentTimeMillis()); return START_NOT_STICKY; }
        if (NOT_TONIGHT.equals(act)) { stopWaiting(); return START_NOT_STICKY; }
        if (NOT_WALK.equals(act)) { discard(); return START_NOT_STICKY; }
        JSONObject w;
        try { w = new JSONObject(Reminders.prefs(this).getString(WALK, "")); }
        catch (Exception e) {
            if (startWaiting()) return START_NOT_STICKY;
            // cancelled before it got here; still owes Android a startForeground
            try { startForeground(ONGOING, builder(this).setContentTitle("🦮 Walk ended").build()); } catch (Exception ignored) { }
            stopSelf(); return START_NOT_STICKY;
        }
        return startWalking(w);
    }

    /** Night-walk wait mode, from prefs EVE; false when there is nothing (valid) to wait for. */
    boolean startWaiting() {
        JSONObject e;
        try { e = new JSONObject(Reminders.prefs(this).getString(EVE, "")); } catch (Exception x) { return false; }
        until = e.optLong("until", 0);
        lat = e.optDouble("lat", Double.NaN); lon = e.optDouble("lon", Double.NaN);
        leave = e.optDouble("leave", 40);
        eveWalk = e.optJSONObject("walk");
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (!fine || eveWalk == null || Double.isNaN(lat) || Double.isNaN(lon) || until <= System.currentTimeMillis()) {
            Reminders.prefs(this).edit().remove(EVE).commit();
            return false;
        }
        waiting = true; ending = false;
        try {
            PendingIntent no = PendingIntent.getService(this, 2, new Intent(this, WalkService.class).setAction(NOT_TONIGHT),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            @SuppressWarnings("deprecation")
            Notification.Action a = new Notification.Action.Builder(0, "Not tonight", no).build();
            Notification n = builder(this).setContentTitle("🌙 Zuse's night walk")
                    .setContentText("Starts by itself when you leave home, until "
                            + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(until)))
                    .setOngoing(true).addAction(a).build();
            if (Build.VERSION.SDK_INT >= 29) startForeground(ONGOING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(ONGOING, n);
        } catch (Exception x) { waiting = false; stopSelf(); return true; } // started from the background: nothing we can do
        LocationManager lm = getSystemService(LocationManager.class);
        lm.removeUpdates(this);
        for (String p : lm.getProviders(true)) {
            if (LocationManager.PASSIVE_PROVIDER.equals(p)) continue;
            try { lm.requestLocationUpdates(p, 15_000, 0, this, Looper.getMainLooper()); } catch (Exception ignored) { }
        }
        timer.removeCallbacksAndMessages(null);
        timer.postDelayed(this::stopWaiting, until - System.currentTimeMillis());
        return true;
    }

    void stopWaiting() {
        waiting = false;
        timer.removeCallbacksAndMessages(null);
        Reminders.prefs(this).edit().remove(EVE).commit();
        if (Reminders.prefs(this).contains(WALK)) return; // a walk is running in this service: leave it be
        getSystemService(LocationManager.class).removeUpdates(this);
        stopForeground(true);
        stopSelf();
    }

    /** Left home while waiting: this becomes Zuse's walk, started on the minute (the page keeps times to the minute). */
    void leftHome() {
        waiting = false;
        timer.removeCallbacksAndMessages(null);
        long now = System.currentTimeMillis(), st = now - now % 60_000;
        try {
            JSONObject w = new JSONObject(eveWalk.toString()).put("start", st).put("auto", true);
            Reminders.prefs(this).edit().putString(WALK, w.toString()).remove(EVE).commit();
            enqueue(this, new JSONObject().put("t", "walkstart").put("start", st).put("pet", w.optString("pet", "")).put("kind", "walk"));
            MainActivity.poke();
            startWalking(w);
        } catch (Exception e) { stopWaiting(); }
    }

    /** "Not a walk" on a walk the night wait started: drop it, tell the page, log nothing. */
    synchronized void discard() {
        getSystemService(LocationManager.class).removeUpdates(this);
        try {
            JSONObject w = new JSONObject(Reminders.prefs(this).getString(WALK, ""));
            enqueue(this, new JSONObject().put("t", "walkcancel").put("start", w.optLong("start")).put("pet", w.optString("pet", "")));
        } catch (Exception ignored) { }
        Reminders.prefs(this).edit().remove(WALK).remove(TRACK).commit();
        ending = true;
        MainActivity.poke();
        stopForeground(true);
        stopSelf();
    }

    int startWalking(JSONObject w) {
        waiting = false;
        auto = w.optBoolean("auto", false);
        start = w.optLong("start", System.currentTimeMillis());
        grace = w.optLong("grace", 300_000);
        radius = w.optDouble("radius", 2);
        maxAcc = w.optDouble("acc", 20);
        lat = w.optDouble("lat", Double.NaN);
        lon = w.optDouble("lon", Double.NaN);
        every = Math.max(0, w.optLong("every", 0)) * 1000;
        lastPt = 0;
        what = "van".equals(w.optString("kind")) ? "van trip" : "walk";
        who = ("reggie".equals(w.optString("pet")) ? "Reggie" : "Zuse") + "'s " + what;
        // Every app open re-arms the walk; only a new walk (a different start) begins a fresh route.
        try {
            if (new JSONObject(Reminders.prefs(this).getString(TRACK, "{}")).optLong("start", -1) != start)
                Reminders.prefs(this).edit().putString(TRACK, new JSONObject().put("start", start).put("pts", new JSONArray()).toString()).commit();
        } catch (Exception ignored) { }
        // Approximate-only location never gets inside 20m, so auto-end needs the precise grant.
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        home = fine && !Double.isNaN(lat) && !Double.isNaN(lon);
        ending = false;
        try {
            Notification n = ongoing(home ? "Ends by itself when you're back home" : "Tap End " + what + " when you're back");
            if (Build.VERSION.SDK_INT >= 29) startForeground(ONGOING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(ONGOING, n);
        } catch (Exception e) { stopSelf(); return START_NOT_STICKY; } // no location grant, or started from the background
        LocationManager lm = getSystemService(LocationManager.class);
        lm.removeUpdates(this);
        boolean rec = fine && every > 0;
        // Auto-end wants a fix every 5s or sooner; with a route too, use a divisor of every so points land on time.
        long ms = home ? (rec ? every / (long) Math.ceil(every / 5000.0) : 5000) : every;
        if (home || rec) for (String p : lm.getProviders(true)) {
            if (LocationManager.PASSIVE_PROVIDER.equals(p)) continue;
            try { lm.requestLocationUpdates(p, ms, 0, this, Looper.getMainLooper()); } catch (Exception ignored) { }
        }
        // Not sticky: a restart from the background gets no location. The next app open re-arms it.
        return START_NOT_STICKY;
    }

    @Override public void onLocationChanged(Location l) {
        if (ending || !l.hasAccuracy()) return;
        if (waiting) {
            if (System.currentTimeMillis() > until) { stopWaiting(); return; }
            float[] d = new float[1];
            Location.distanceBetween(l.getLatitude(), l.getLongitude(), lat, lon, d);
            if (l.getAccuracy() <= LEAVE_ACC && d[0] - l.getAccuracy() > leave) leftHome();
            return;
        }
        long now = System.currentTimeMillis(), mono = SystemClock.elapsedRealtime(); // mono: a clock change mid-walk can't stall the route
        // 500ms slack so fixes arriving a hair early at the same interval aren't skipped every other time.
        if (every > 0 && l.getAccuracy() <= TRACK_ACC && (lastPt == 0 || mono - lastPt >= every - 500)) {
            lastPt = mono;
            addPoint(this, start, l.getLatitude(), l.getLongitude(), now);
        }
        if (!home) return;
        float[] d = new float[1];
        Location.distanceBetween(l.getLatitude(), l.getLongitude(), lat, lon, d);
        float acc = l.getAccuracy();
        if (now - start >= grace && acc <= maxAcc && d[0] - acc <= radius) finish(System.currentTimeMillis());
    }
    // API 24-29 declare these abstract; without them the call is an AbstractMethodError there.
    @Override public void onStatusChanged(String p, int s, Bundle b) { }
    @Override public void onProviderEnabled(String p) { }
    @Override public void onProviderDisabled(String p) { }

    @SuppressWarnings("deprecation")
    void finish(long end) {
        if (ending) return;
        ending = true;
        getSystemService(LocationManager.class).removeUpdates(this);
        String w = Reminders.prefs(this).getString(WALK, null);
        if (w == null) { stopSelf(); return; } // already ended in the app
        JSONObject wj = new JSONObject();
        try { wj = new JSONObject(w); start = wj.optLong("start", start); } catch (Exception ignored) { } // End tapped on a fresh instance
        // End tapped on a fresh instance: name and kind come from the stored walk, not the fields
        what = "van".equals(wj.optString("kind")) ? "van trip" : "walk";
        who = ("reggie".equals(wj.optString("pet")) ? "Reggie" : "Zuse") + "'s " + what;
        try {
            JSONObject e = new JSONObject().put("t", "walk").put("start", start).put("end", end).put("track", new JSONArray(track(this)));
            if (wj.has("pet")) e.put("pet", wj.optString("pet"));
            if (wj.has("kind")) e.put("kind", wj.optString("kind"));
            enqueue(this, e);
        } catch (Exception ignored) { }
        Reminders.prefs(this).edit().remove(WALK).remove(TRACK).remove(EVE).commit();
        stopForeground(true);
        long mins = Math.max(1, Math.round((end - start) / 60000.0));
        try {
            getSystemService(NotificationManager.class).notify(DONE, builder(this)
                    .setContentTitle("🦮 " + who + " logged: " + mins + " min")
                    .setContentText("Back home at " + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(end)))
                    .setAutoCancel(true).build());
        } catch (SecurityException ignored) { }
        MainActivity.poke();
        // Stay alive a little so the page, if it is still in memory, can log and sync before the process is frozen.
        new Handler(Looper.getMainLooper()).postDelayed(this::stopSelf, 15_000);
    }

    @Override public void onDestroy() {
        timer.removeCallbacksAndMessages(null);
        getSystemService(LocationManager.class).removeUpdates(this);
        super.onDestroy();
    }

    Notification ongoing(String text) {
        PendingIntent end = PendingIntent.getService(this, 1, new Intent(this, WalkService.class).setAction(END),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        @SuppressWarnings("deprecation")
        Notification.Action a = new Notification.Action.Builder(0, "End " + what, end).build();
        Notification.Builder b = builder(this).setContentTitle("🦮 " + who + (auto ? " (started when you left home)" : "")).setContentText(text)
                .setWhen(start).setUsesChronometer(true).setShowWhen(true)
                .setOngoing(true).addAction(a);
        if (auto) {
            PendingIntent no = PendingIntent.getService(this, 3, new Intent(this, WalkService.class).setAction(NOT_WALK),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            @SuppressWarnings("deprecation")
            Notification.Action x = new Notification.Action.Builder(0, "Not a walk", no).build();
            b.addAction(x);
        }
        return b.build();
    }

    /** The quiet channel: walk in progress, walk logged, sync finishing. */
    @SuppressWarnings("deprecation")
    static Notification.Builder builder(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Walk in progress", NotificationManager.IMPORTANCE_LOW);
            ctx.getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
        PendingIntent tap = PendingIntent.getActivity(ctx, 0,
                new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(ctx, CHANNEL) : new Notification.Builder(ctx);
        return b.setSmallIcon(R.drawable.ic_notif).setContentIntent(tap);
    }
}
