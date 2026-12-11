package com.emailpool.manager;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After a reboot or an app update (auto-update included): schedule the background update check again and check right away. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        final Context app = context.getApplicationContext();
        UpdateJob.schedule(app);
        new Thread(() -> Updater.check(app, true)).start();
    }
}
