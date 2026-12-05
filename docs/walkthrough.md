# Reel: code walkthrough

Reel is five Java files and no libraries: plain `android.*` APIs, built without Gradle. Most of it is
`ReelActivity`, and this walkthrough follows a video from the launcher tap to the TV. Search for the method
names given; line numbers drift.

**Reading order:** `AndroidManifest.xml` → `ReelActivity` (`onCreate`, `pickReel`, `loadQueue`, `restart`,
`stage`, `open`, `play`, `layoutVideo`) → the remote (`remote`, `zones`, `scrubber`) → `PlaybackService` and the
`MediaSession` → `MediaSync` → `Music`.

---

## 1. One activity, many icons

`AndroidManifest.xml` declares one real activity, `.ReelActivity`, and several `<activity-alias>` entries that
point at it. Each alias has its own label, icon and one piece of meta-data:

```xml
<activity-alias android:name=".MusicVideos" android:targetActivity=".ReelActivity"
    android:label="Music Videos" android:icon="@mipmap/ic_music" android:exported="true">
    <meta-data android:name="reel" android:value="dir:MusicVideos" />
```

Adding a reel means adding an alias and an icon, with no new code.

## 2. Which reel? `pickReel(Intent)`

In `onCreate`, `pickReel` reads the launching component's meta-data through
`getActivityInfo(…, GET_META_DATA)`, so the alias decides what plays. An `extra` named `reel` overrides it, which
is handy from adb:

```bash
adb shell am start -n com.deluxified.reel/.ReelActivity --es reel dir:MusicVideos
```

## 3. Building the queue: `loadQueue()`

Everything plays from `ROOT` = `/sdcard/Movies/`.

| reel value | queue |
|---|---|
| `deluxified-games-tv.mp4` | that one file under `deluxified/`, looped (`setLooping(!isDir())`) |
| `dir:MusicVideos` | every `.mp4/.mkv/.webm/.m4v/.mpg` in the folder, shuffled |
| `list:80s` | each line of `<external files>/80s.txt` (paths relative to `ROOT`), shuffled |

`resumeSpot()` then looks up `spots` (SharedPreferences) for `<reel>|file` and `<reel>|ms`, so each reel starts
where it left off. `saveSpot()` writes them on pause, on display changes and on stop.

## 4. TV or phone? `restart()`

```java
Display[] tv = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
if (tv.length > 0) { pres = new Presentation(this, tv[0]) { … setContentView(stage(getContext(), true)); }; pres.show(); remote(true); }
else { root.addView(stage(this, false)); remote(false); … zones(box); }
```

- **With a display**, the video goes on a `Presentation` (a dialog that lives on the second screen), and the
  phone screen becomes the remote.
- **Without one**, the video fills the phone, the remote starts hidden, and `zones()` splits the screen in thirds: left =
  previous, right = next, and the middle pauses or plays and brings the remote up.

The activity is a `DisplayListener`. `onDisplayAdded` and `onDisplayRemoved` save the spot, rebuild the queue
(`loadQueueKeep`) and `restart()`, so plugging in HDMI moves playback to the TV mid-video.

## 5. The stage and the player: `stage()`, `open()`, `play()`

- `stage(ctx, tv)` is a black `FrameLayout` holding a `SurfaceView`, plus a badge for the rating mark.
- The `SurfaceHolder.Callback` is what makes picture-in-picture and screen-off work. `surfaceCreated` opens
  the player the first time and later just hands the running player the new surface. `surfaceDestroyed` sets
  the display to `null`, so **the sound keeps going without a picture**.
- `open()` creates one `MediaPlayer` with a wake lock and audio focus. Its listeners seek to the remembered
  spot on prepare, go to the next video on completion, and skip on error.
- `play()` does `reset` → `setDataSource` → `prepareAsync` for `queue.get(pos)`, and updates the title, the
  scrubber and the list. `step(d)` moves `pos` with wrap-around.

## 6. Making 16:9 come out true: `layoutVideo(tv)`

The Galaxy S10e this was built for only sends 4096x2160 over HDMI, and the TV squeezes that back to 16:9.
So on the TV:

```java
float frameW = tv ? H * 16f / 9 : W, stretch = tv ? W / frameW : 1;
float s = Math.min(frameW / vw, (float) H / vh);
int dw = Math.round(vw * s * stretch), dh = Math.round(vh * s);
```

The video is fitted into a 16:9 frame, then stretched horizontally by `W / frameW` (4096/3840). After the TV's
squeeze it comes out undistorted. On the phone `stretch` is 1, so it's plain letterboxing.

## 7. The remote: `remote()`, `scrubber()`, `showList()`

`remote(tv)` builds the control panel in code: the title, a `SeekBar` scrubber (`scrubber`, `updateSeek` ticks it),
and Stop, List, Prev, Play/Pause and Next (`button`). **List** (`showList`) shows the queue in a `ListView`.
Tapping one jumps to it, and `toggleOrder` switches the list between
play order ("Up next") and A–Z. For music reels, **▦ Playlists** and
**♥ Song** open the tiles and the rating sheet (section 9).

## 8. Playing out of sight

- `onUserLeaveHint` → `enterPictureInPictureMode(pipParams())`, with Prev/Play/Next as `RemoteAction`s.
- `startService()` starts `PlaybackService`, a 22-line foreground service that shows the notification
  `note()` builds. Its only job is keeping the process alive while the activity isn't visible.
- The `MediaSession` (created in `onCreate`) gives lock-screen, notification and headset controls. Its
  callback calls the same `togglePause` and `step` the remote buttons use.

## 9. Media sync: `MediaSync`, `SyncJob`, `Music`

All optional. With no server reachable, `run()` returns -1 and nothing changes.

- **`MediaSync.run()`** tries each address in `HOSTS` for `/manifest.json`. The manifest carries `lists`
  (written to `<external files>/<name>.txt`, which is what `list:` reels read) and `files` (anything missing is
  handed to `DownloadManager` → `/sdcard/Movies/<path>`). `drop()` removes videos the server has retired.
- It runs when Reel opens (`sync()` in the activity) and hourly from `SyncJob` (a `JobService` scheduled by
  `MediaSync.schedule`). `addArrivals()` slots a video that lands mid-list in to play next.
- **`Music`** keeps the music-video tiles, every song's rating, and list membership in `music.json`. A rating
  made on the phone (`rate`, `setInList`) is applied locally at once and queued in `outbox.json`. `flush()` sends
  the outbox in order and stops at the first failure, so offline changes are never lost or reordered.

## 10. Build

`build.sh` is the whole toolchain:

```
aapt2 compile res → aapt2 link (R.java + resources.apk) → javac → d8 (classes.dex) → zip → zipalign → apksigner
```

Change `BT` and `JAR` at the top to match your SDK. With no Gradle and no dependencies, a full build takes a few
seconds.

## Where to start changing things

| want to | look at |
|---|---|
| a new reel | add an `<activity-alias>` + icon; no code |
| different remote buttons | `remote()` |
| TV stretch for a different box | `layoutVideo()` (`stretch`) |
| your own sync server | `MediaSync.HOSTS`, and the manifest format in `take()` |
