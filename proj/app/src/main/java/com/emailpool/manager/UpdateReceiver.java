package com.emailpool.manager;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Receives the Android installer's answer for an in-app update (see Updater.install). */
public class UpdateReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent != null) Updater.onInstallResult(context.getApplicationContext(), intent);
    }
}
