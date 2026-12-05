package com.deluxified.reel;

import android.content.Context;
import java.io.File;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

// Wendy's music videos as the living-room TV has them: the tiles (Favorites, Liked, NEW, your own
// lists, the eras, NOPE), every song's rating, and which of your lists it is in. MediaSync fetches
// it from clide (music.ts in ~/media-sync, which relays wendy's marquee hub) into music.json; a
// rating or list change made here is applied at once, kept in outbox.json, and sent to clide
// (which holds it for the hub if wendy is in Game Day mode) until it gets through.
class Music {
    static class Tile { String name, title, label, reel; int color, count; }   // name = the list file, title = wendy's name
    static class UList { int id; String name, label; int color; Set<String> keys = new HashSet<>(); }

    static List<Tile> tiles = new ArrayList<>();
    static List<UList> lists = new ArrayList<>();
    static Map<String, String> keys = new HashMap<>();      // file name in MusicVideos/ -> song key
    static Map<String, Integer> ratings = new HashMap<>();
    static boolean loaded;

    static File stateFile(Context c) { return new File(c.getFilesDir(), "music.json"); }
    static File outboxFile(Context c) { return new File(c.getFilesDir(), "outbox.json"); }

    static synchronized void load(Context c) {
        if (loaded) return;
        loaded = true;
        try { parse(new JSONObject(new String(Files.readAllBytes(stateFile(c).toPath()), StandardCharsets.UTF_8))); }
        catch (Exception ignored) {}
        try { JSONArray o = outbox(c); for (int i = 0; i < o.length(); i++) apply(o.getJSONObject(i)); }
        catch (Exception ignored) {}
    }

    // A fresh copy from clide; anything still in the outbox goes back on top of it.
    static synchronized void save(Context c, JSONObject m) {
        try {
            Files.write(stateFile(c).toPath(), m.toString().getBytes(StandardCharsets.UTF_8));
            parse(m);
            loaded = true;
            JSONArray o = outbox(c);
            for (int i = 0; i < o.length(); i++) apply(o.getJSONObject(i));
        } catch (Exception ignored) {}
    }

    static void parse(JSONObject m) throws Exception {
        List<Tile> t = new ArrayList<>();
        JSONArray ts = m.getJSONArray("tiles");
        for (int i = 0; i < ts.length(); i++) {
            JSONObject o = ts.getJSONObject(i);
            Tile x = new Tile();
            x.name = o.getString("name"); x.label = o.getString("label"); x.reel = o.getString("reel");
            x.title = o.optString("title", x.name);
            x.color = color(o.optString("color")); x.count = o.optInt("count");
            t.add(x);
        }
        Map<String, String> k = new HashMap<>();
        JSONObject ks = m.getJSONObject("keys");
        for (Iterator<String> it = ks.keys(); it.hasNext(); ) { String n = it.next(); k.put(n, ks.getString(n)); }
        Map<String, Integer> r = new HashMap<>();
        JSONObject rs = m.getJSONObject("ratings");
        for (Iterator<String> it = rs.keys(); it.hasNext(); ) { String n = it.next(); r.put(n, rs.getInt(n)); }
        List<UList> u = new ArrayList<>();
        JSONArray us = m.getJSONArray("userlists");
        for (int i = 0; i < us.length(); i++) {
            JSONObject o = us.getJSONObject(i);
            UList x = new UList();
            x.id = o.getInt("id"); x.name = o.getString("name"); x.label = o.optString("label", x.name);
            x.color = color(o.optString("color"));
            JSONArray mk = o.getJSONArray("keys");
            for (int j = 0; j < mk.length(); j++) x.keys.add(mk.getString(j));
            u.add(x);
        }
        tiles = t; keys = k; ratings = r; lists = u;
    }

    static int color(String s) {
        try { return 0xff000000 | Integer.parseInt(s.replace("#", ""), 16); } catch (Exception e) { return 0xffeef0f4; }
    }

    // The song key for a video, or null when it isn't one of wendy's (Slopcore, the old extras).
    static String keyOf(File f) {
        if (f == null || !f.getPath().startsWith(ReelActivity.ROOT + "MusicVideos/")) return null;
        return keys.get(f.getName());
    }

    static int rating(String key) { Integer r = key == null ? null : ratings.get(key); return r == null ? 0 : r; }

    static String mark(int r) { return r >= 2 ? "★" : r == 1 ? "👍" : r == -1 ? "👎" : ""; }

    static String markLine(int r) {
        return r >= 2 ? "★ One of your favorites" : r == 1 ? "👍 You liked this" : r == -1 ? "👎 On your NOPE list" : "";
    }

    static void rate(Context c, String key, int verdict, boolean nope) {
        try { send(c, op("rate", key).put("verdict", verdict).put("nope", nope)); } catch (Exception ignored) {}
    }

    static void setInList(Context c, int id, String key, boolean on) {
        try { send(c, op("list", key).put("id", id).put("on", on)); } catch (Exception ignored) {}
    }

    static JSONObject op(String t, String key) {
        JSONObject o = new JSONObject();
        try { o.put("t", t).put("key", key); } catch (Exception ignored) {}
        return o;
    }

    static synchronized void apply(JSONObject o) {
        String key = o.optString("key");
        if ("rate".equals(o.optString("t"))) {
            int v = o.optInt("verdict");
            if (v <= -2 && !o.optBoolean("nope")) v = -1;
            if (v == 0) ratings.remove(key); else ratings.put(key, v);
        } else for (UList u : lists) if (u.id == o.optInt("id")) {
            if (o.optBoolean("on")) u.keys.add(key); else u.keys.remove(key);
        }
    }

    static void send(Context c, JSONObject o) {
        synchronized (Music.class) {
            apply(o);
            try {
                JSONArray a = outbox(c);
                a.put(o);
                Files.write(outboxFile(c).toPath(), a.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}
        }
        Context app = c.getApplicationContext();
        new Thread(() -> flush(app)).start();
    }

    static JSONArray outbox(Context c) {
        try { return new JSONArray(new String(Files.readAllBytes(outboxFile(c).toPath()), StandardCharsets.UTF_8)); }
        catch (Exception e) { return new JSONArray(); }
    }

    // Send the outbox to clide in order, oldest first; stops at the first failure and tries again later.
    static synchronized void flush(Context c) {
        JSONArray a = outbox(c);
        int done = 0;
        for (; done < a.length(); done++) {
            JSONObject o = a.optJSONObject(done);
            int code = post("rate".equals(o.optString("t")) ? "/music/rate" : "/music/list", o.toString());
            if (code != 200 && code != 404) break;   // 404 = not one of wendy's: nothing to retry
        }
        if (done == 0) return;
        JSONArray rest = new JSONArray();
        for (int i = done; i < a.length(); i++) rest.put(a.opt(i));
        try { Files.write(outboxFile(c).toPath(), rest.toString().getBytes(StandardCharsets.UTF_8)); } catch (Exception ignored) {}
    }

    // POST to the first media-sync host that answers; the HTTP status, or -1 if none did.
    static int post(String path, String body) {
        for (String h : MediaSync.HOSTS) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(h + path).openConnection();
                c.setConnectTimeout(3000);
                c.setReadTimeout(15000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = c.getOutputStream()) { out.write(body.getBytes(StandardCharsets.UTF_8)); }
                int code = c.getResponseCode();
                c.disconnect();
                return code;
            } catch (Exception ignored) {}
        }
        return -1;
    }
}
