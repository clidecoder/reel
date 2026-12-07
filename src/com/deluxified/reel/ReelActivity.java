package com.deluxified.reel;

import android.app.Activity;
import android.app.DownloadManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.Presentation;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.LayerDrawable;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.os.Bundle;
import android.os.PowerManager;
import android.util.Rational;
import android.text.TextUtils;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

// Plays from /sdcard/Movies/ forever. The launcher alias's <meta-data android:name="reel"> is either
// one file under deluxified/ (looped: the slideshows), "dir:<folder>" (every video in that folder,
// shuffled, back to back: the music videos), or "list:<name>" (the videos named, one per line, in
// <app external files>/<name>.txt; paths are relative to /sdcard/Movies/). Reel is also a video
// player for the rest of the phone: a video opened from elsewhere (a finished download's
// notification, Files) that lives under Movies/ plays in its folder's reel, starting with it; any
// other video plays on its own, looped ("file:<path>", or "uri:<content uri>" if it has no path). With an HDMI/presentation display attached it plays
// there; the S10e can only send 4096x2160 and the TV squeezes that back to 16:9, so every video is
// fitted into a 16:9 frame and then stretched by 4096/3840 to come out true. Without one it plays
// letterboxed on the phone, and a tap brings the same remote up over the video. Lists and new videos
// come from clide (MediaSync); a video that arrives while its list is playing goes in to play next.
// On the phone, Home while playing shrinks it to a picture-in-picture window; with the screen off or
// that window closed the sound carries on (PlaybackService keeps the process up, the MediaSession
// gives notification, lock screen and headset controls). Each reel remembers its video and spot.
// Music videos get wendy's living-room setup (Music): ▦ Playlists puts up the same tiles as the TV
// (Favorites, Liked, NEW, your own lists, the eras, NOPE), ♥ Song rates the one playing (★ 👍 👎,
// and in NOPE deletes it from wendy) or puts it in your lists, and a rated song says so on the TV.
public class ReelActivity extends Activity implements DisplayManager.DisplayListener {
    static final String ROOT = "/sdcard/Movies/";
    String reel = "deluxified-games-tv.mp4";
    List<File> queue = new ArrayList<>();
    int pos;
    MediaPlayer player;
    SurfaceView surface;
    FrameLayout box;
    Presentation pres;
    DisplayManager dm;
    FrameLayout root;
    TextView nowPlaying, elapsed, total;
    // Phone remote: the playlist (play order, or A-Z), a scrub bar and the big buttons.
    static final int GOLD = 0xFFF2B544, TEXT = 0xffeef0f4, KEY = 0xff222633;
    ListView list;
    QueueAdapter adapter;
    boolean sorted, prepared, dragging;
    SeekBar seek;
    Button playPause, order;
    View controls;        // the remote; with no TV it sits over the video, shown by a tap
    View listPane, gap;   // the playlist, hidden until ☰ List; the clear gap in its place
    View tilesPane, songPane;      // ▦ Playlists and ♥ Song, in the same place as the list
    LinearLayout tilesBox, songBox;
    Button songBtn;
    TextView badge;       // "★ One of your favorites" over the video as a rated song starts
    Button listBtn;
    boolean overlay;
    final Runnable autoHide = () -> { if (controls != null) { controls.setVisibility(View.GONE); showList(false); } };
    int ticks;
    final Runnable tick = new Runnable() { public void run() {
        updateSeek();
        if (++ticks % 10 == 0) saveSpot();
        root.postDelayed(this, 500);
    } };
    final BroadcastReceiver downloaded = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { addArrivals(); }
    };
    // Buttons on the PiP window and the notification, plus headphones coming out.
    static final String CTL = "com.deluxified.reel.CTL";
    final BroadcastReceiver ctl = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())) { setPlaying(false); return; }
            String d = i.getStringExtra("do");
            if ("prev".equals(d)) step(-1);
            else if ("next".equals(d)) step(1);
            else if ("toggle".equals(d)) togglePause();
            else if ("stop".equals(d)) finish();
        }
    };
    MediaSession session;
    AudioManager audio;
    AudioFocusRequest focusReq;
    boolean resumeOnGain, live, serviceUp, pip;
    SharedPreferences spots;
    String resumeFile;    // the video to pick up part way through, and where
    int resumeMs;
    String opened;        // the video opened from elsewhere, for loadQueue to start on

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);
        dm = getSystemService(DisplayManager.class);
        audio = getSystemService(AudioManager.class);
        spots = getSharedPreferences("spots", MODE_PRIVATE);
        Music.load(this);
        pickReel(getIntent());
        MediaSync.schedule(this);
        dm.registerDisplayListener(this, null);
        IntentFilter done = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        IntentFilter cf = new IntentFilter(CTL);
        cf.addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(downloaded, done, RECEIVER_EXPORTED);
            registerReceiver(ctl, cf, RECEIVER_NOT_EXPORTED);
        } else { registerReceiver(downloaded, done); registerReceiver(ctl, cf); }
        session = new MediaSession(this, "Reel");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { setPlaying(true); }
            @Override public void onPause() { setPlaying(false); }
            @Override public void onSkipToNext() { step(1); }
            @Override public void onSkipToPrevious() { step(-1); }
            @Override public void onStop() { finish(); }
            @Override public void onCustomAction(String a, Bundle e) { if ("stop".equals(a)) finish(); }
            @Override public void onSeekTo(long ms) { if (player != null && prepared) player.seekTo((int) ms, MediaPlayer.SEEK_CLOSEST); }
        });
        session.setActive(true);
        focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs())
            .setOnAudioFocusChangeListener(this::focusChanged)
            .build();
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("playback", "Playing", NotificationManager.IMPORTANCE_LOW));
    }

    AudioAttributes attrs() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
    }

    // A call or another player takes the sound: pause, and pick back up after a short interruption.
    void focusChanged(int f) {
        if (f == AudioManager.AUDIOFOCUS_GAIN) { if (resumeOnGain) setPlaying(true); resumeOnGain = false; }
        else if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) { resumeOnGain = player != null && prepared && player.isPlaying(); setPlaying(false); }
        else if (f == AudioManager.AUDIOFOCUS_LOSS) { resumeOnGain = false; setPlaying(false); }
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String before = reel;
        saveSpot();
        pickReel(i);
        if (!reel.equals(before) || opened != null) { loadQueue(); restart(); }
    }

    void pickReel(Intent i) {
        try {
            if (i.getComponent() != null) {
                ActivityInfo ai = getPackageManager().getActivityInfo(i.getComponent(), PackageManager.GET_META_DATA);
                if (ai.metaData != null && ai.metaData.getString("reel") != null) reel = ai.metaData.getString("reel");
            }
        } catch (PackageManager.NameNotFoundException ignored) {}
        if (i.getStringExtra("reel") != null) reel = i.getStringExtra("reel");
        if (Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) openVideo(i.getData());
    }

    void openVideo(Uri u) {
        String p = pathOf(u);
        if (p == null || !new File(p).isFile()) { reel = "uri:" + u; opened = nameOf(u); return; }
        if (p.startsWith("/storage/emulated/0/")) p = "/sdcard/" + p.substring(20);
        if (!p.startsWith(ROOT)) { reel = "file:" + p; opened = p; return; }
        String rel = p.substring(ROOT.length()), dir = new File(rel).getParent();
        if ("deluxified".equals(dir)) reel = new File(rel).getName();
        else reel = "dir:" + (dir == null ? "" : dir);
        opened = p;
    }

    // The file behind a content:// link: Reel's own downloads by id, else MediaStore's _data.
    String pathOf(Uri u) {
        if ("file".equals(u.getScheme())) return u.getPath();
        String id = u.getLastPathSegment();
        if (id != null && id.startsWith("raw:")) return id.substring(4);
        if (u.getAuthority() != null && u.getAuthority().contains("downloads"))
            try (Cursor q = getSystemService(DownloadManager.class).query(new DownloadManager.Query().setFilterById(Long.parseLong(id)))) {
                if (q.moveToFirst()) {
                    String local = q.getString(q.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI));
                    if (local != null) return Uri.parse(local).getPath();
                }
            } catch (RuntimeException ignored) {}
        try (Cursor q = getContentResolver().query(u, new String[]{"_data"}, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) return q.getString(0);
        } catch (RuntimeException ignored) {}
        return null;
    }

    String nameOf(Uri u) {
        try (Cursor q = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) return q.getString(0);
        } catch (RuntimeException ignored) {}
        return "Video";
    }

    boolean isDir() { return reel.startsWith("dir:") || reel.startsWith("list:"); }

    void loadQueue() {
        queue.clear();
        pos = 0;
        if (reel.startsWith("file:") || reel.startsWith("uri:")) { queue.add(new File(opened != null ? opened : reel.substring(reel.indexOf(':') + 1))); opened = null; resumeSpot(); return; }
        if (!isDir()) { queue.add(new File(ROOT + "deluxified/" + reel)); resumeSpot(); return; }
        if (reel.startsWith("list:")) {
            File list = new File(getExternalFilesDir(null), reel.substring(5) + ".txt");
            try {
                for (String line : java.nio.file.Files.readAllLines(list.toPath())) {
                    File f = new File(ROOT + line.trim());
                    if (!line.isBlank() && f.isFile()) queue.add(f);
                }
            } catch (java.io.IOException ignored) {}
            Collections.shuffle(queue);
            resumeSpot();
            return;
        }
        File[] fs = new File(ROOT + reel.substring(4)).listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String n = f.getName().toLowerCase();
            if (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".webm") || n.endsWith(".m4v") || n.endsWith(".mpg")) queue.add(f);
        }
        Collections.shuffle(queue);
        if (opened != null && queue.contains(new File(opened))) {
            pos = queue.indexOf(new File(opened));
            resumeFile = null;
        } else resumeSpot();
        opened = null;
    }

    // Start on the video this reel was last playing, at the spot it was at.
    void resumeSpot() {
        String f = spots.getString(reel + "|file", null);
        resumeFile = null;
        if (f == null) return;
        int i = queue.indexOf(new File(f));
        if (i < 0) return;
        pos = i;
        resumeFile = f;
        resumeMs = spots.getInt(reel + "|ms", 0);
    }

    void saveSpot() {
        if (queue.isEmpty() || player == null || !prepared) return;
        try {
            spots.edit().putString(reel + "|file", queue.get(pos).getPath())
                .putInt(reel + "|ms", player.getCurrentPosition()).apply();
        } catch (IllegalStateException ignored) {}
    }

    // Coming back from the background or PiP the player is still going (the surface just comes
    // back), so only a reel that isn't playing yet gets started.
    @Override protected void onResume() {
        super.onResume();
        hideBars();
        if (checkSelfPermission(perm()) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{perm()}, 1);
            return;
        }
        if (!live) {
            if (queue.isEmpty()) loadQueue();
            restart();
        }
        sync();
    }

    // The TV reel stops when the phone leaves it; the phone reel keeps playing, sound only.
    @Override protected void onStop() {
        super.onStop();
        saveSpot();
        if (pres != null && !isFinishing()) { stop(); stopService(); }
    }

    @Override protected void onDestroy() {
        saveSpot();
        stop();
        stopService();
        dm.unregisterDisplayListener(this);
        unregisterReceiver(downloaded);
        unregisterReceiver(ctl);
        session.release();
        audio.abandonAudioFocusRequest(focusReq);
        super.onDestroy();
    }

    // Home while a video plays on the phone: float it in a PiP window (Android 12+ does this itself).
    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (android.os.Build.VERSION.SDK_INT < 31 && overlay && player != null && prepared && player.isPlaying())
            try { enterPictureInPictureMode(pipParams()); } catch (IllegalStateException ignored) {}
    }

    @Override public void onPictureInPictureModeChanged(boolean on, Configuration c) {
        super.onPictureInPictureModeChanged(on, c);
        pip = on;
        if (on) {
            root.removeCallbacks(autoHide);
            autoHide.run();
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    PictureInPictureParams pipParams() {
        int vw = 16, vh = 9;
        try { if (player != null && player.getVideoWidth() > 0) { vw = player.getVideoWidth(); vh = player.getVideoHeight(); } }
        catch (IllegalStateException ignored) {}
        float r = (float) vw / vh;   // PiP allows 1:2.39 to 2.39:1
        Rational ratio = r > 2.39f ? new Rational(239, 100) : r < 1 / 2.39f ? new Rational(100, 239) : new Rational(vw, vh);
        boolean on = player != null && prepared && player.isPlaying();
        List<RemoteAction> acts = new ArrayList<>();
        if (isDir()) acts.add(action("prev", android.R.drawable.ic_media_previous, "Previous"));
        acts.add(action("toggle", on ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, on ? "Pause" : "Play"));
        if (isDir()) acts.add(action("next", android.R.drawable.ic_media_next, "Next"));
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder().setAspectRatio(ratio).setActions(acts);
        if (android.os.Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(overlay && on).setSeamlessResizeEnabled(false);
        return b.build();
    }

    PendingIntent ctlIntent(String d) {
        return PendingIntent.getBroadcast(this, d.hashCode(), new Intent(CTL).setPackage(getPackageName()).putExtra("do", d),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    RemoteAction action(String d, int icon, String label) {
        return new RemoteAction(Icon.createWithResource(this, icon), label, label, ctlIntent(d));
    }

    // Play/pause from anywhere (buttons, PiP, notification, headset), asking for the sound first.
    void setPlaying(boolean on) {
        if (player == null || !prepared) return;
        if (on && !player.isPlaying()) {
            if (audio.requestAudioFocus(focusReq) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
            player.start();
        } else if (!on && player.isPlaying()) { player.pause(); saveSpot(); }
        refresh();
    }

    String nowTitle() {
        if (queue.isEmpty()) return "Reel";
        String t = title(queue.get(pos));
        return isDir() ? t : t.replace("-tv", "").replace('-', ' ');
    }

    // Everything that shows play state: the Pause button, PiP buttons, the session and notification.
    void refresh() {
        boolean on = false;
        long at = 0, d = 0;
        try { if (player != null && prepared) { on = player.isPlaying(); at = player.getCurrentPosition(); d = player.getDuration(); } }
        catch (IllegalStateException ignored) {}
        if (playPause != null) playPause.setText(on ? "❚❚ Pause" : "▶ Play");
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, nowTitle())
            .putLong(MediaMetadata.METADATA_KEY_DURATION, d).build());
        session.setPlaybackState(new PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
            .addCustomAction("stop", "Stop", android.R.drawable.ic_menu_close_clear_cancel)
            .setState(on ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, at, on ? 1f : 0f).build());
        if (overlay) try { setPictureInPictureParams(pipParams()); } catch (IllegalStateException ignored) {}
        PlaybackService.note = note(on);
        if (serviceUp) getSystemService(NotificationManager.class).notify(PlaybackService.ID, PlaybackService.note);
    }

    Notification note(boolean on) {
        Intent back = new Intent(this, ReelActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        Notification.Builder b = new Notification.Builder(this, "playback")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(nowTitle())
            .setContentText("Reel")
            .setContentIntent(PendingIntent.getActivity(this, 0, back, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (isDir()) b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_previous), "Previous", ctlIntent("prev")).build());
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, on ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play),
            on ? "Pause" : "Play", ctlIntent("toggle")).build());
        if (isDir()) b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_next), "Next", ctlIntent("next")).build());
        b.addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Stop", ctlIntent("stop")).build());
        b.setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
            .setShowActionsInCompactView(isDir() ? new int[]{0, 1, 2} : new int[]{0}));
        return b.build();
    }

    // Only allowed while Reel is on screen, which is when restart() runs from onResume.
    void startService() {
        if (serviceUp) return;
        PlaybackService.note = note(false);
        try { startForegroundService(new Intent(this, PlaybackService.class)); serviceUp = true; }
        catch (RuntimeException ignored) {}
    }

    void stopService() {
        if (!serviceUp) return;
        stopService(new Intent(this, PlaybackService.class));
        serviceUp = false;
    }

    void sync() {
        new Thread(() -> {
            int n = MediaSync.run(getApplicationContext());
            runOnUiThread(() -> {
                if (n > 0) Toast.makeText(this, "Downloading " + n + " new video" + (n > 1 ? "s" : "") + " from clide", Toast.LENGTH_LONG).show();
                addArrivals();
                // the very first sync brings the music tiles: put the remote up again with their buttons
                if (live && isDir() && tilesPane == null && !Music.tiles.isEmpty() && controls != null) {
                    boolean shown = controls.getVisibility() == View.VISIBLE;
                    root.removeView(controls);
                    root.removeCallbacks(tick);
                    remote(!overlay);
                    if (overlay && !shown) controls.setVisibility(View.GONE);
                }
                showSong();
            });
        }).start();
    }

    // Videos in this list that are on the phone now but not in the queue (just synced or just
    // downloaded) go in right after the one playing.
    void addArrivals() {
        if (isFinishing() || !reel.startsWith("list:")) return;
        File list = new File(getExternalFilesDir(null), reel.substring(5) + ".txt");
        List<File> fresh = new ArrayList<>();
        try {
            for (String line : java.nio.file.Files.readAllLines(list.toPath())) {
                File f = new File(ROOT + line.trim());
                if (!line.isBlank() && f.isFile() && !queue.contains(f) && !fresh.contains(f)) fresh.add(f);
            }
        } catch (java.io.IOException ignored) {}
        if (fresh.isEmpty()) return;
        boolean was = queue.isEmpty();
        queue.addAll(was ? 0 : pos + 1, fresh);
        if (was) { pos = 0; restart(); }
        else if (adapter != null) adapter.notifyDataSetChanged();
    }

    @Override public void onRequestPermissionsResult(int c, String[] p, int[] r) {
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) { loadQueue(); restart(); sync(); }
        else message("Reel needs access to videos to play them");
    }

    String perm() {
        return android.os.Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_VIDEO"
                                                      : "android.permission.READ_EXTERNAL_STORAGE";
    }

    void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    void stop() {
        live = false;
        if (player != null) { player.release(); player = null; }
        if (pres != null) { pres.dismiss(); pres = null; }
        root.removeCallbacks(tick);
        root.removeCallbacks(autoHide);
        controls = listPane = gap = tilesPane = songPane = null;
        tilesBox = songBox = null;
        listBtn = songBtn = null;
        badge = null;
        root.removeAllViews();
        surface = null;
        nowPlaying = elapsed = total = null;
        list = null;
        seek = null;
        playPause = order = null;
        prepared = dragging = false;
    }

    void restart() {
        stop();
        if (queue.isEmpty()) { message("Nothing to play in\n" + (reel.startsWith("list:") ? new File(getExternalFilesDir(null), reel.substring(5) + ".txt").getPath()
                : ROOT + (isDir() ? reel.substring(4) : "deluxified/" + reel))); return; }
        live = true;
        startService();
        Display[] tv = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (tv.length > 0) {
            pres = new Presentation(this, tv[0]) {
                @Override protected void onCreate(Bundle b) {
                    super.onCreate(b);
                    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    setContentView(stage(getContext(), true));
                }
            };
            pres.show();
            overlay = false;
            remote(true);
        } else {
            overlay = true;
            root.addView(stage(this, false));
            remote(false);
            controls.setVisibility(View.GONE);
            zones(box);
        }
    }

    // A black box holding the video surface; the surface is sized per video in layoutVideo().
    View stage(Context ctx, boolean tv) {
        box = new FrameLayout(ctx);
        box.setBackgroundColor(Color.BLACK);
        surface = new SurfaceView(ctx);
        box.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        badge = new TextView(ctx);
        badge.setTextColor(GOLD);
        GradientDrawable bb = new GradientDrawable();
        bb.setColor(0xd00b0b12);
        bb.setCornerRadius(24);
        bb.setStroke(4, GOLD);
        badge.setBackground(bb);
        badge.setVisibility(View.GONE);
        badge.setTextScaleX(1f);
        box.addView(badge, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));
        box.addOnLayoutChangeListener((v, l, t, r, bo, ol, ot, or, ob) -> layoutVideo(tv));
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            // Back from the background: hand the running player the new surface.
            public void surfaceCreated(SurfaceHolder h) {
                if (player == null) { open(h, tv); return; }
                try { player.setDisplay(h); } catch (IllegalStateException ignored) {}
                layoutVideo(tv);
            }
            public void surfaceChanged(SurfaceHolder h, int f, int w, int ht) {}
            // Screen off or PiP closed: the sound carries on without a picture.
            public void surfaceDestroyed(SurfaceHolder h) {
                if (player != null) try { player.setDisplay(null); } catch (IllegalStateException ignored) {}
            }
        });
        return box;
    }

    void open(SurfaceHolder h, boolean tv) {
        if (player != null) player.release();
        player = new MediaPlayer();
        player.setAudioAttributes(attrs());
        player.setDisplay(h);
        player.setScreenOnWhilePlaying(true);
        player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        player.setLooping(!isDir());
        player.setOnPreparedListener(mp -> {
            prepared = true;
            layoutVideo(tv);
            if (resumeFile != null && resumeFile.equals(queue.get(pos).getPath()) && resumeMs > 0)
                mp.seekTo(resumeMs, MediaPlayer.SEEK_CLOSEST);
            resumeFile = null;
            if (audio.requestAudioFocus(focusReq) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) mp.start();
            refresh();
            updateSeek();
            flashMark(tv);
        });
        player.setOnVideoSizeChangedListener((mp, w, ht) -> { layoutVideo(tv); refresh(); });
        player.setOnCompletionListener(mp -> step(1));
        player.setOnErrorListener((mp, what, extra) -> { step(1); return true; });
        play();
    }

    void play() {
        if (player == null || queue.isEmpty()) return;
        File f = queue.get(pos);
        prepared = false;
        if (nowPlaying != null && isDir()) nowPlaying.setText(songLine(f));
        if (badge != null) badge.setVisibility(View.GONE);
        showSong();
        if (seek != null) { seek.setProgress(0); elapsed.setText("0:00"); total.setText(""); }
        if (list != null) { adapter.notifyDataSetChanged(); scrollToCurrent(); }
        try {
            player.reset();
            player.setLooping(!isDir());
            if (reel.startsWith("uri:")) player.setDataSource(this, Uri.parse(reel.substring(4)));
            else player.setDataSource(f.getPath());
            player.prepareAsync();
        } catch (Exception e) {
            if (queue.size() > 1) surface.postDelayed(() -> step(1), 300);
            else message("Can't play " + f + "\n" + e);
        }
    }

    void step(int d) {
        if (queue.isEmpty()) return;
        pos = ((pos + d) % queue.size() + queue.size()) % queue.size();
        resumeFile = null;
        play();
    }

    // Fit the video into a 16:9 frame the height of the display, then (on the TV) stretch it
    // horizontally by display width / 16:9 width to undo the TV's squeeze.
    void layoutVideo(boolean tv) {
        if (box == null || surface == null) return;
        int W = box.getWidth(), H = box.getHeight();
        if (W == 0 || H == 0) return;
        int vw = 16, vh = 9;
        if (player != null) {
            try { if (player.getVideoWidth() > 0) { vw = player.getVideoWidth(); vh = player.getVideoHeight(); } }
            catch (IllegalStateException ignored) {}
        }
        float frameW = tv ? H * 16f / 9 : W, stretch = tv ? W / frameW : 1;
        float s = Math.min(frameW / vw, (float) H / vh);
        int dw = Math.round(vw * s * stretch), dh = Math.round(vh * s);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
        if (lp.width != dw || lp.height != dh) {
            lp.width = dw; lp.height = dh; lp.gravity = Gravity.CENTER;
            surface.post(() -> surface.setLayoutParams(lp));
        }
    }

    String title(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    // Phone side while the TV plays: the title, a scrub bar and the big buttons along the bottom.
    // For a folder the playlist (scroll and tap) stays tucked away behind ☰ List, so a tap to pause
    // leaves the video in view above the buttons.
    void remote(boolean tv) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        nowPlaying = new TextView(this);
        nowPlaying.setTextColor(GOLD);
        if (isDir()) {
            LinearLayout head = new LinearLayout(this);
            head.setGravity(Gravity.END);
            head.setPadding(0, 0, 0, 12);
            head.addView(order = button(sorted ? "Up next" : "A–Z", this::toggleOrder));
            list = new ListView(this);
            list.setAdapter(adapter = new QueueAdapter());
            list.setDivider(new ColorDrawable(0xff1c1f29));
            list.setDividerHeight(2);
            list.setFastScrollEnabled(true);
            list.setFastScrollAlwaysVisible(true);
            list.setOnItemClickListener((p, v, i, id) -> { pos = queue.indexOf(adapter.shown().get(i)); resumeFile = null; play(); });
            LinearLayout pane = new LinearLayout(this);
            pane.setOrientation(LinearLayout.VERTICAL);
            pane.setPadding(30, 16, 30, 0);
            pane.setBackgroundColor(tv ? Color.BLACK : 0xcc0b0b12);
            pane.addView(head);
            pane.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
            pane.setVisibility(View.GONE);
            listPane = pane;
            col.addView(pane, new LinearLayout.LayoutParams(-1, 0, 1));
            if (!Music.tiles.isEmpty()) {
                col.addView(tilesPane = pane(tilesBox = new LinearLayout(this), tv), new LinearLayout.LayoutParams(-1, 0, 1));
                col.addView(songPane = pane(songBox = new LinearLayout(this), tv), new LinearLayout.LayoutParams(-1, 0, 1));
            }
        }
        // Where the list would be: clear, so the video shows through and takes the same taps as the video.
        gap = !isDir() && tv ? nowPlaying : new View(this);
        if (!tv) zones(gap);
        col.addView(gap, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(30, 16, 30, 24);
        bar.setClickable(true);
        if (!tv) bar.setBackgroundColor(0xcc0b0b12);
        if (isDir()) {
            nowPlaying.setTextSize(22);
            nowPlaying.setSingleLine(true);
            nowPlaying.setEllipsize(TextUtils.TruncateAt.END);
            nowPlaying.setPadding(10, 0, 10, 0);
            nowPlaying.setText(songLine(queue.get(pos)));
            bar.addView(nowPlaying);
        } else {
            nowPlaying.setTextSize(24);
            nowPlaying.setGravity(Gravity.CENTER);
            nowPlaying.setText("▶ " + title(queue.get(0)).replace("-tv", "").replace('-', ' ') + (tv ? "\nplaying on the TV" : ""));
            if (!tv) bar.addView(nowPlaying);
        }
        bar.addView(scrubber());
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        // Next sits at the right edge, under the thumb; Stop is far left, out of the way.
        row.addView(button("✕ Stop", this::finish));
        if (isDir() && tilesPane != null) row.addView(button("▦ Playlists", () -> showPane(tilesPane.getVisibility() == View.VISIBLE ? null : tilesPane)));
        if (isDir()) {
            row.addView(listBtn = button("☰ List", () -> showList(listPane.getVisibility() != View.VISIBLE)));
            row.addView(button("⏮ Prev", () -> step(-1)));
        }
        row.addView(playPause = button("❚❚ Pause", this::togglePause));
        if (isDir() && songPane != null) row.addView(songBtn = button("♥ Song", () -> showPane(songPane.getVisibility() == View.VISIBLE ? null : songPane)));
        if (isDir()) row.addView(button("⏭ Next", () -> step(1)));
        // seven buttons with the music ones: share the width rather than run off the edge
        if (row.getChildCount() > 5) for (int i = 0; i < row.getChildCount(); i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 150, 1);
            lp.setMargins(10, 0, 10, 0);
            Button b = (Button) row.getChildAt(i);
            b.setLayoutParams(lp);
            b.setPadding(4, 0, 4, 0);
            b.setSingleLine(true);
            b.setTextSize(17);
        }
        bar.addView(row);
        showSong();
        col.addView(bar);
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        controls = col;
        root.post(tick);
    }

    void showList(boolean on) {
        if (listPane == null) return;
        showPane(on ? listPane : null);
    }

    // One pane at a time where the clear gap is: the list, the playlist tiles or the song menu.
    void showPane(View p) {
        if (gap == null) return;
        for (View v : new View[]{listPane, tilesPane, songPane}) if (v != null) v.setVisibility(v == p ? View.VISIBLE : View.GONE);
        gap.setVisibility(p == null ? View.VISIBLE : View.GONE);
        if (listBtn != null) listBtn.setText(p != null && p == listPane ? "▾ Hide list" : "☰ List");
        if (p != null && p == listPane) list.post(this::scrollToCurrent);
        if (p != null && p == tilesPane) fillTiles();
        if (p != null && p == songPane) fillSong();
    }

    View pane(LinearLayout inner, boolean tv) {
        inner.setOrientation(LinearLayout.VERTICAL);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setPadding(30, 16, 30, 0);
        sv.setBackgroundColor(tv ? Color.BLACK : 0xcc0b0b12);
        sv.addView(inner, new FrameLayout.LayoutParams(-1, -2));
        sv.setVisibility(View.GONE);
        return sv;
    }

    // ---- wendy's music: tiles, the song menu, the mark on the TV ----------------------------------

    String songLine(File f) {
        String m = Music.mark(Music.rating(Music.keyOf(f)));
        return (m.isEmpty() ? "" : m + "  ") + title(f);
    }

    File current() { return queue.isEmpty() ? null : queue.get(pos); }

    boolean inNope() { return "list:NOPE".equals(reel); }

    // The ♥ Song button only lights for one of wendy's songs; the title carries its mark.
    void showSong() {
        String k = Music.keyOf(current());
        if (songBtn != null) { songBtn.setEnabled(k != null); songBtn.setAlpha(k != null ? 1f : 0.35f); }
        if (nowPlaying != null && isDir() && current() != null) nowPlaying.setText(songLine(current()));
        if (songPane != null && songPane.getVisibility() == View.VISIBLE) fillSong();
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    // "★ One of your favorites" for 4 s as a rated song starts, like wendy's TV.
    void flashMark(boolean tv) {
        if (badge == null || box == null) return;
        String line = Music.markLine(Music.rating(Music.keyOf(current())));
        if (line.isEmpty()) { badge.setVisibility(View.GONE); return; }
        if (inNope()) line += "\n🗑 Delete it from ♥ Song · ⏭ keeps it";
        int H = box.getHeight();
        float frameW = tv ? H * 16f / 9 : box.getWidth();
        badge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Math.max(36, H / 22f));
        badge.setTextScaleX(tv ? box.getWidth() / frameW : 1f);   // the TV squeezes it back
        int pad = Math.round(H / 40f);
        badge.setPadding(pad * 2, pad, pad * 2, pad);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) badge.getLayoutParams();
        lp.setMargins(Math.round(H / 18f), Math.round(H / 18f), 0, 0);   // inside the TV's overscan
        badge.setLayoutParams(lp);
        badge.setText(line);
        badge.setVisibility(View.VISIBLE);
        badge.removeCallbacks(hideBadge);
        badge.postDelayed(hideBadge, 4000);
    }
    final Runnable hideBadge = () -> { if (badge != null) badge.setVisibility(View.GONE); };

    // The tiles, six to a row, in wendy's colours; the one playing is outlined in gold.
    void fillTiles() {
        tilesBox.removeAllViews();
        LinearLayout row = null;
        int i = 0;
        for (Music.Tile t : Music.tiles) {
            if (t.count == 0) continue;
            if (i++ % 6 == 0) {
                row = new LinearLayout(this);
                tilesBox.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(10, 22, 10, 22);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(KEY);
            bg.setCornerRadius(18);
            if (t.reel.equals(reel)) bg.setStroke(6, GOLD);
            tile.setBackground(bg);
            tile.addView(text(t.label, t.label.length() > 5 ? 23 : 30, t.color, true));
            tile.addView(text(t.title, 16, TEXT, false));
            tile.addView(text(t.count + " videos", 13, 0xff9aa0b4, false));
            tile.setOnClickListener(v -> switchReel(t.reel));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(10, 10, 10, 10);
            row.addView(tile, lp);
        }
        // keep the last row's tiles the same width as the rest
        while (row != null && row.getChildCount() < 6) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1);
            lp.setMargins(10, 10, 10, 10);
            row.addView(new View(this), lp);
        }
    }

    TextView text(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    void switchReel(String r) {
        if (r.equals(reel)) { showPane(null); return; }
        saveSpot();
        reel = r;
        loadQueue();
        restart();
    }

    // The song menu: ★ 👍 👎 (tap the lit one again to take it off), 🗑 in NOPE, then your lists.
    void fillSong() {
        songBox.removeAllViews();
        File f = current();
        String k = Music.keyOf(f);
        if (k == null) { songBox.addView(text("Not one of wendy's videos", 20, TEXT, false)); return; }
        TextView head = text(title(f), 22, GOLD, false);
        head.setGravity(Gravity.START);
        head.setPadding(10, 0, 10, 16);
        songBox.addView(head);
        int r = Music.rating(k);
        LinearLayout rates = new LinearLayout(this);
        rates.addView(chip("★ Favorite", r >= 2, 0xffffd84d, () -> rate(k, r >= 2 ? 0 : 2)));
        rates.addView(chip("👍 Like", r == 1, 0xffff5c7a, () -> rate(k, r == 1 ? 0 : 1)));
        rates.addView(chip("👎 NOPE", r == -1, 0xff9aa0b4, () -> rate(k, r == -1 ? 0 : -1)));
        if (inNope()) rates.addView(chip("🗑 Delete from wendy", false, 0xffff6b6b, () -> rate(k, -2)));
        songBox.addView(rates);
        if (Music.lists.isEmpty()) return;
        TextView yl = text("YOUR LISTS", 15, 0xff9aa0b4, false);
        yl.setGravity(Gravity.START);
        yl.setPadding(10, 26, 10, 6);
        songBox.addView(yl);
        LinearLayout row = null;
        int i = 0;
        for (Music.UList u : Music.lists) {
            if (i++ % 4 == 0) { row = new LinearLayout(this); songBox.addView(row); }
            boolean on = u.keys.contains(k);
            row.addView(chip((on ? "✓ " : "＋ ") + u.name, on, u.color, () -> { Music.setInList(this, u.id, k, !on); fillSong(); }));
        }
        while (row != null && row.getChildCount() < 4) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1);
            lp.setMargins(10, 8, 10, 8);
            row.addView(new View(this), lp);
        }
    }

    Button chip(String label, boolean on, int color, Runnable r) {
        Button b = button(label, r);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(on ? color : KEY);
        bg.setCornerRadius(18);
        if (!on) bg.setStroke(3, color);
        b.setBackground(bg);
        b.setTextColor(on ? 0xff0b0b12 : TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 140, 1);
        lp.setMargins(10, 8, 10, 8);
        b.setLayoutParams(lp);
        return b;
    }

    void rate(String k, int verdict) {
        Music.rate(this, k, verdict, inNope());
        if (verdict <= -2 && inNope()) {
            // gone from wendy after its grace period; off this tile now
            Toast.makeText(this, "Deleting " + title(current()) + " from wendy", Toast.LENGTH_LONG).show();
            queue.remove(pos);
            if (queue.isEmpty()) { finish(); return; }
            if (pos >= queue.size()) pos = 0;
            if (adapter != null) adapter.notifyDataSetChanged();
            showPane(null);
            resumeFile = null;
            play();
            return;
        }
        showSong();
        flashMark(pres != null);
    }

    void showControls() {
        if (controls == null) return;
        controls.setVisibility(View.VISIBLE);
        root.removeCallbacks(autoHide);
        root.postDelayed(autoHide, 5000);
    }

    // Taps on the video (no TV): left third Prev, right third Next, the middle Play/Pause and the remote.
    // A single video has nothing to step to, so the whole width is the middle.
    float tapX;
    void zones(View v) {
        v.setOnTouchListener((w, e) -> { if (e.getAction() == MotionEvent.ACTION_DOWN) tapX = e.getX(); return false; });
        v.setOnClickListener(w -> {
            int third = isDir() ? (int) (3 * tapX / Math.max(1, w.getWidth())) : 1;
            if (third <= 0) { step(-1); flash("⏮", Gravity.START); }
            else if (third >= 2) { step(1); flash("⏭", Gravity.END); }
            else {
                boolean was = player != null && prepared && player.isPlaying();
                togglePause();
                flash(was ? "❚❚" : "▶", Gravity.CENTER_HORIZONTAL);
                showControls();
            }
        });
    }

    // A big glyph over the tapped zone for a moment, so a tap shows it landed.
    TextView tapMark;
    final Runnable hideFlash = () -> { if (tapMark != null) tapMark.setVisibility(View.GONE); };
    void flash(String glyph, int side) {
        if (box == null) return;
        if (tapMark == null || tapMark.getParent() != box) {
            tapMark = new TextView(this);
            tapMark.setTextColor(TEXT);
            tapMark.setTextSize(64);
            tapMark.setShadowLayer(16, 0, 0, Color.BLACK);
            tapMark.setPadding(80, 0, 80, 0);
            box.addView(tapMark, new FrameLayout.LayoutParams(-2, -2));
        }
        ((FrameLayout.LayoutParams) tapMark.getLayoutParams()).gravity = side | Gravity.CENTER_VERTICAL;
        tapMark.setText(glyph);
        tapMark.setVisibility(View.VISIBLE);
        tapMark.requestLayout();
        tapMark.removeCallbacks(hideFlash);
        tapMark.postDelayed(hideFlash, 600);
    }

    // Any touch on the overlay keeps it up another 5 seconds.
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (overlay && controls != null && controls.getVisibility() == View.VISIBLE) {
            root.removeCallbacks(autoHide);
            root.postDelayed(autoHide, 5000);
        }
        return super.dispatchTouchEvent(e);
    }

    View scrubber() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 4, 0, 12);
        elapsed = clockLabel();
        total = clockLabel();
        seek = new SeekBar(this);
        GradientDrawable back = new GradientDrawable(), fill = new GradientDrawable(), thumb = new GradientDrawable();
        back.setColor(0xff333846); back.setCornerRadius(9);
        fill.setColor(GOLD); fill.setCornerRadius(9);
        LayerDrawable track = new LayerDrawable(new Drawable[]{back, new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)});
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        seek.setProgressDrawable(track);
        seek.setMinHeight(18);
        seek.setMaxHeight(18);
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(GOLD);
        thumb.setSize(54, 54);
        seek.setThumb(thumb);
        seek.setSplitTrack(false);
        seek.setPadding(40, 0, 40, 0);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar b, int ms, boolean user) { if (user) elapsed.setText(clock(ms)); }
            public void onStartTrackingTouch(SeekBar b) { dragging = true; }
            public void onStopTrackingTouch(SeekBar b) {
                dragging = false;
                if (player != null && prepared) player.seekTo(b.getProgress(), MediaPlayer.SEEK_CLOSEST);
            }
        });
        row.addView(elapsed);
        row.addView(seek, new LinearLayout.LayoutParams(0, 110, 1));
        row.addView(total);
        return row;
    }

    TextView clockLabel() {
        TextView t = new TextView(this);
        t.setTextColor(TEXT);
        t.setTextSize(18);
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(150);
        return t;
    }

    void updateSeek() {
        if (seek == null || player == null || !prepared || dragging) return;
        try {
            int d = player.getDuration(), at = player.getCurrentPosition();
            if (d > 0 && seek.getMax() != d) seek.setMax(d);
            seek.setProgress(at);
            elapsed.setText(clock(at));
            total.setText(d > 0 ? clock(d) : "");
        } catch (IllegalStateException ignored) {}
    }

    String clock(int ms) {
        int s = ms / 1000, h = s / 3600, m = s / 60 % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, s % 60) : String.format("%d:%02d", m, s % 60);
    }

    void togglePause() {
        if (player != null && prepared) setPlaying(!player.isPlaying());
    }

    // The list shows play order (what's coming up) or A-Z by filename (artist first) for finding one.
    void toggleOrder() {
        sorted = !sorted;
        order.setText(sorted ? "Up next" : "A–Z");
        adapter.notifyDataSetChanged();
        scrollToCurrent();
    }

    void scrollToCurrent() {
        if (list == null || queue.isEmpty()) return;
        list.setSelectionFromTop(Math.max(0, adapter.shown().indexOf(queue.get(pos))), list.getHeight() / 3);
    }

    class QueueAdapter extends BaseAdapter {
        List<File> az;
        List<File> shown() {
            if (!sorted) return queue;
            if (az == null || az.size() != queue.size()) {
                az = new ArrayList<>(queue);
                az.sort((x, y) -> x.getName().compareToIgnoreCase(y.getName()));
            }
            return az;
        }
        public int getCount() { return shown().size(); }
        public Object getItem(int i) { return shown().get(i); }
        public long getItemId(int i) { return i; }
        public View getView(int i, View v, ViewGroup parent) {
            TextView t = v instanceof TextView ? (TextView) v : new TextView(ReelActivity.this);
            boolean now = shown().get(i) == queue.get(pos);
            t.setText((now ? "▶  " : "") + songLine(shown().get(i)));
            t.setTextSize(20);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setPadding(24, 30, 90, 30);
            t.setTextColor(now ? GOLD : TEXT);
            t.setBackgroundColor(now ? 0xff1a1d27 : 0);
            return t;
        }
    }

    Button button(String label, Runnable r) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setTextColor(TEXT);
        b.setBackgroundColor(KEY);
        b.setStateListAnimator(null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(340, 150);
        lp.setMargins(18, 0, 18, 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> r.run());
        return b;
    }

    void message(String s) {
        root.removeAllViews();
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(0xFFF2B544);
        t.setTextSize(22);
        t.setGravity(Gravity.CENTER);
        root.addView(t, new FrameLayout.LayoutParams(-1, -1));
    }

    @Override public void onBackPressed() { finish(); }

    public void onDisplayAdded(int id) { saveSpot(); loadQueueKeep(); restart(); }
    public void onDisplayRemoved(int id) { saveSpot(); loadQueueKeep(); restart(); }

    // Switching between phone and TV keeps the queue, and picks up where it was.
    void loadQueueKeep() {
        if (queue.isEmpty()) return;
        resumeFile = spots.getString(reel + "|file", null);
        resumeMs = spots.getInt(reel + "|ms", 0);
    }
    public void onDisplayChanged(int id) {}
}
