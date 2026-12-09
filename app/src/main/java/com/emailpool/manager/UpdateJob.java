package com.emailpool.manager;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/** Asks the server for a new app version about every 15 minutes, also when the app is closed (shows the "Update available" notification). */
public class UpdateJob extends JobService {
    private static final int ID = 7100;

    static void schedule(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            for (JobInfo j : js.getAllPendingJobs()) if (j.getId() == ID) return;     // already scheduled
            js.schedule(new JobInfo.Builder(ID, new ComponentName(c, UpdateJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(15 * 60_000L)
                    .setPersisted(true)
                    .build());
        } catch (Exception ignored) { }
    }

    @Override public boolean onStartJob(final JobParameters params) {
        final Context app = getApplicationContext();
        new Thread(() -> { Updater.check(app, true); Chat.poll(app); jobFinished(params, false); }).start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { return true; }
}
