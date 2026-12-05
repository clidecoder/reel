package com.deluxified.reel;

import android.app.DownloadManager;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Iterator;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

// Pulls media from clide's media-sync server (~/media-sync, :4311) so nothing has to be pushed over adb.
// Each playlist it publishes is written to <external files>/<name>.txt, and every library file this
// phone lacks is handed to DownloadManager, landing at /sdcard/Movies/<path>. Runs when Reel opens
// and hourly from SyncJob. Tailnet first so it works away from home, then the LAN address.
// A phone clide lists as a music device (the S10e) also gets wendy's music video tiles: it says which
// videos it has and how much room is left, and gets back the lists, ratings and videos to fetch (Music).
class MediaSync {
    static final String[] HOSTS = {"http://100.92.203.28:4311", "http://192.168.254.137:4311"};
    static final int JOB = 1;

    static void schedule(Context c) {
        JobScheduler js = c.getSystemService(JobScheduler.class);
        if (js.getPendingJob(JOB) != null) return;
        js.schedule(new JobInfo.Builder(JOB, new ComponentName(c, SyncJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(60 * 60 * 1000L)
            .setPersisted(true)
            .build());
    }

    // Returns how many downloads it queued, or -1 when no server answered.
    static synchronized int run(Context c) {
        JSONObject m = null;
        String base = null;
        for (String h : HOSTS) {
            try { m = new JSONObject(get(h + "/manifest.json")); base = h; break; }
            catch (Exception ignored) {}
        }
        if (m == null) return -1;
        try {
            int n = take(c, base, m, false);
            drop(c, m);
            Music.flush(c);
            JSONObject mv = music(base);
            if (mv != null) { drop(c, mv); n += take(c, base, mv, true); Music.save(c, mv.getJSONObject("music")); }
            return n;
        } catch (Exception e) {
            return 0;
        }
    }

    // POST /music/sync: what this phone has in MusicVideos/ and its free space. Null if clide has
    // no music for this phone.
    static JSONObject music(String base) {
        try {
            JSONArray have = new JSONArray();
            File[] fs = new File(ReelActivity.ROOT + "MusicVideos").listFiles();
            if (fs != null) for (File f : fs) if (f.isFile() && !f.getName().startsWith("."))
                have.put(new JSONObject().put("name", f.getName()).put("size", f.length()));
            long free = new android.os.StatFs(ReelActivity.ROOT).getAvailableBytes();
            String body = new JSONObject().put("have", have).put("free", free).toString();
            HttpURLConnection h = (HttpURLConnection) new URL(base + "/music/sync?dev=" + Uri.encode(android.os.Build.MODEL)).openConnection();
            h.setConnectTimeout(3000);
            h.setReadTimeout(30000);
            h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json");
            try (java.io.OutputStream out = h.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
            if (h.getResponseCode() != 200) { h.disconnect(); return null; }
            try (InputStream in = h.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                for (int k; (k = in.read(buf)) > 0; ) out.write(buf, 0, k);
                return new JSONObject(out.toString("UTF-8"));
            } finally { h.disconnect(); }
        } catch (Exception e) {
            return null;
        }
    }

    // Write the lists in a manifest and queue the files this phone lacks; how many it queued. Music
    // comes hundreds at a time, so those show while downloading but don't each leave a "done" behind.
    static int take(Context c, String base, JSONObject m, boolean quiet) throws Exception {
        JSONObject lists = m.optJSONObject("lists");
        if (lists != null) for (Iterator<String> it = lists.keys(); it.hasNext(); ) {
            String name = it.next();
            File f = new File(c.getExternalFilesDir(null), name + ".txt");
            byte[] text = lists.getString(name).getBytes(StandardCharsets.UTF_8);
            if (!f.isFile() || !java.util.Arrays.equals(Files.readAllBytes(f.toPath()), text)) Files.write(f.toPath(), text);
        }
        DownloadManager dm = c.getSystemService(DownloadManager.class);
        Set<String> busy = pending(dm);
        JSONArray files = m.optJSONArray("files");
        int n = 0;
        // The music list comes best first. When something new turns up behind hundreds still waiting
        // (a new tile, a fresh ★), take the waiting ones back off and queue the lot in that order, so
        // it comes down next instead of last. Downloads already under way carry on.
        if (quiet && files != null) {
            boolean fresh = false;
            for (int i = 0; i < files.length() && !fresh; i++) {
                String path = files.getJSONObject(i).getString("path");
                fresh = !new File(ReelActivity.ROOT + path).exists() && !busy.contains(path);
            }
            if (fresh && unqueueWaiting(dm) > 0) busy = pending(dm);
        }
        for (int i = 0; files != null && i < files.length(); i++) {
            String path = files.getJSONObject(i).getString("path");
            if (new File(ReelActivity.ROOT + path).exists() || busy.contains(path)) continue;
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(base + "/files/" + Uri.encode(path, "/")));
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_MOVIES, path);
            String name = new File(path).getName();
            r.setTitle(name.replaceFirst("\\.[^.]+$", ""));
            r.setDescription("Reel");
            r.setNotificationVisibility(quiet ? DownloadManager.Request.VISIBILITY_VISIBLE
                                              : DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            dm.enqueue(r);
            n++;
        }
        return n;
    }

    // Videos clide wants off the phone: ones moved to ~/media-sync/removed/ (manifest), and on a full
    // music phone the unrated ones music.ts picks to make room (never ★/👍/your lists/NEW). Only plain
    // files straight under MusicVideos/. A file DownloadManager fetched is taken off through it; anything
    // else (what adb put there) needs MANAGE_EXTERNAL_STORAGE (appops set com.deluxified.reel MANAGE_EXTERNAL_STORAGE allow).
    static void drop(Context c, JSONObject m) {
        JSONArray d = m.optJSONArray("drop");
        if (d == null || d.length() == 0) return;
        DownloadManager dm = c.getSystemService(DownloadManager.class);
        int gone = 0, kept = 0;
        for (int i = 0; i < d.length(); i++) {
            String path = d.optString(i);
            if (!path.startsWith("MusicVideos/") || path.indexOf('/', 12) >= 0 || path.contains("..")) continue;
            File f = new File(ReelActivity.ROOT + path);
            if (!f.isFile()) continue;
            if (f.delete() || (unload(dm, path) && !f.exists())) gone++; else kept++;
        }
        if (gone + kept > 0) android.util.Log.i("Reel", "dropped " + gone + ", could not drop " + kept);
    }

    // Removes this app's finished download of a library path, which deletes the file too.
    static boolean unload(DownloadManager dm, String path) {
        List<Long> ids = new ArrayList<>();
        try (Cursor q = dm.query(new DownloadManager.Query().setFilterByStatus(DownloadManager.STATUS_SUCCESSFUL))) {
            int col = q.getColumnIndex(DownloadManager.COLUMN_ID), uri = q.getColumnIndex(DownloadManager.COLUMN_URI);
            while (q.moveToNext()) if (("/files/" + path).equals(Uri.parse(q.getString(uri)).getPath())) ids.add(q.getLong(col));
        }
        long[] a = new long[ids.size()];
        for (int i = 0; i < a.length; i++) a[i] = ids.get(i);
        return a.length > 0 && dm.remove(a) > 0;
    }

    // Takes this app's waiting downloads off DownloadManager (running ones carry on); how many.
    static int unqueueWaiting(DownloadManager dm) {
        List<Long> ids = new ArrayList<>();
        // waiting = pending, or paused between retries (Samsung parks most of a long queue there);
        // a paused one loses its few MB, which is nothing next to coming down an hour late
        int running = 0;
        try (Cursor q = dm.query(new DownloadManager.Query().setFilterByStatus(
                DownloadManager.STATUS_PENDING | DownloadManager.STATUS_PAUSED | DownloadManager.STATUS_RUNNING))) {
            int col = q.getColumnIndex(DownloadManager.COLUMN_ID), st = q.getColumnIndex(DownloadManager.COLUMN_STATUS);
            while (q.moveToNext()) { if (q.getInt(st) == DownloadManager.STATUS_RUNNING) running++; else ids.add(q.getLong(col)); }
        }
        long[] a = new long[ids.size()];
        for (int i = 0; i < a.length; i++) a[i] = ids.get(i);
        android.util.Log.i("Reel", "reordering downloads: " + running + " running, " + a.length + " waiting");
        return a.length == 0 ? 0 : dm.remove(a);
    }

    // Library paths this app already has downloading (DownloadManager only shows us our own).
    static Set<String> pending(DownloadManager dm) {
        Set<String> s = new HashSet<>();
        int busy = DownloadManager.STATUS_PENDING | DownloadManager.STATUS_RUNNING | DownloadManager.STATUS_PAUSED;
        try (Cursor q = dm.query(new DownloadManager.Query().setFilterByStatus(busy))) {
            int col = q.getColumnIndex(DownloadManager.COLUMN_URI);
            while (q.moveToNext()) {
                String p = Uri.parse(q.getString(col)).getPath();
                if (p != null && p.startsWith("/files/")) s.add(p.substring(7));
            }
        }
        return s;
    }

    static String get(String u) throws java.io.IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(3000);
        h.setReadTimeout(10000);
        try (InputStream in = h.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int k; (k = in.read(buf)) > 0; ) out.write(buf, 0, k);
            return out.toString("UTF-8");
        } finally {
            h.disconnect();
        }
    }
}
