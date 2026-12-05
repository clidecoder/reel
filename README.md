# Reel

An Android video looper for a TV box. Reel plays videos from `/sdcard/Movies/` forever: a single slideshow on
loop, a whole folder shuffled back to back, or a named playlist. With an HDMI display attached it plays on the
TV, and the phone becomes the remote. Without one it plays on the phone, with picture-in-picture and
background audio.

Each launcher icon is a different reel:

<img src="docs/screenshots/icons.png" width="560" alt="Launcher icons: Games Reel, Originals Reel, Music Videos, Dance, 80s, 90s, Synth, Slopcore">

<p>
  <img src="docs/screenshots/games-reel.png" width="420" alt="A slideshow reel playing">
  <img src="docs/screenshots/music-videos-remote.png" width="420" alt="Music Videos with the remote up: Stop, List, Prev, Play, Next">
</p>

*Screenshots are from an emulator with generated demo videos.*

## Features

- **Three kinds of reel**, picked by the launcher icon (an `<activity-alias>` with `<meta-data android:name="reel">`):
  - `deluxified-games-tv.mp4`: one file under `Movies/deluxified/`, looped (a slideshow)
  - `dir:MusicVideos`: every video in that folder, shuffled, back to back
  - `list:80s`: the videos named in `<app files>/80s.txt`, one path per line
- **TV output.** On an HDMI / presentation display the video plays there. The phone shows the remote: Stop,
  List, Prev, Play/Pause, Next and a scrubber. Plugging or unplugging the display moves playback over.
- **Wide-mode fix.** Some phones (the Galaxy S10e) only send 4096x2160 over HDMI, and the TV squeezes that back to
  16:9. Reel fits each video into a 16:9 frame and stretches it by 4096/3840 so it comes out true.
- **On the phone.** Letterboxed, tap for the remote. Home shrinks it to picture-in-picture, and the sound
  carries on with the screen off. Notification, lock screen and headset controls come from a `MediaSession`.
- **Remembers its place.** Each reel keeps its current video and position.
- **Media sync (optional).** It pulls playlists and new videos from a media-sync server on the home network
  (`MediaSync.java`) when opened and hourly. Without that server, Reel just plays what's on the phone.
- **Ratings and tiles (optional).** Rate the song playing (★ 👍 👎), add it to lists, and browse the same playlist
  tiles as the living-room TV. These sync through the same server.

## Build

No Gradle: `build.sh` runs aapt2 → javac → d8 → zipalign → apksigner.

```bash
./build.sh                       # → deluxified-reel.apk
adb install -r deluxified-reel.apk
```

It expects the Android SDK at `~/Android/Sdk` with build-tools 36.0.0 and platform android-35, and signs with
the standard debug keystore (`~/.android/debug.keystore`). Min SDK 29.

## Setup on the device

```bash
adb push my-slideshow.mp4 /sdcard/Movies/deluxified/deluxified-games-tv.mp4
adb push videos/. /sdcard/Movies/MusicVideos/
adb shell appops set com.deluxified.reel MANAGE_EXTERNAL_STORAGE allow   # or grant it on screen
```

To point media sync at your own server, edit `HOSTS` in `MediaSync.java`.

## Code

A guided tour: [docs/walkthrough.md](docs/walkthrough.md).

| file | lines | what |
|---|---|---|
| `ReelActivity.java` | ~1080 | the player, TV/phone layouts, remote, list, PiP, MediaSession, tiles and ratings |
| `MediaSync.java` | ~210 | pulls playlists and videos from the media-sync server through DownloadManager |
| `Music.java` | ~180 | the music-video tiles, ratings and lists, with an outbox for offline changes |
| `PlaybackService.java` | 22 | keeps the process in the foreground while playing out of sight |
| `SyncJob.java` | 14 | the hourly background sync |

## License

MIT. See [LICENSE](LICENSE).
