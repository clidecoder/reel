package com.deluxified.reel;

import android.app.job.JobParameters;
import android.app.job.JobService;

// The hourly background MediaSync, so new videos are on the phone before Reel is opened.
public class SyncJob extends JobService {
    @Override public boolean onStartJob(JobParameters p) {
        new Thread(() -> { MediaSync.run(this); jobFinished(p, false); }).start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters p) { return true; }
}
