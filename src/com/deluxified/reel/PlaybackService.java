package com.deluxified.reel;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

// Holds Reel in the foreground while it plays out of sight (PiP, screen off), showing the media
// notification ReelActivity builds; the player itself stays in the activity.
public class PlaybackService extends Service {
    static final int ID = 1;
    static Notification note;

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (note == null) { stopSelf(); return START_NOT_STICKY; }
        startForeground(ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
