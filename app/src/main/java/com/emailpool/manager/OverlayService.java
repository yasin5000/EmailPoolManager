package com.emailpool.manager;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground service that owns the draggable always-on-top 4-button overlay. */
public class OverlayService extends Service {
    static final String ACTION_STOP = "com.emailpool.manager.STOP";
    static volatile boolean running;
    /** Automation (I agree / Gender / Sign in / ...) works ONLY between PLAY and STOP, not merely while the floating tool is shown. */
    static volatile boolean autoOn;
    static volatile OverlayService instance;
    /** READY mode: the clone flow runs WITHOUT the email pool. Whatever mail Google shows on the account chooser after "Google" is tapped is used;
     *  nothing is copied / pasted from the pool and nothing is removed from it. Set by READY / READY RESUME, cleared by PLAY / RESUME / STOP. */
    static volatile boolean readyMode;

    private static final String CHANNEL = "overlay";
    private static final int NOTIF_ID = 1;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable onQueueChanged = this::refresh;
    private final Runnable ticker = this::tick;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private long lastSyncAt;
    private long lastPullAt;
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private DragLayout root;
    private TextView countView, handleView;
    private LinearLayout counterBox, gridBox;
    private GradientDrawable rootBg;
    private boolean collapsed;
    /** Shown INSTEAD of the panel while a job runs (PLAY / READY / RESUME / REPEAT pause): the only thing on screen is this small STOP button. */
    private Button stopChip;
    private boolean wasRunning;
    private Button copyMailBtn, copyPassBtn, pasteMailBtn, pastePassBtn, yesBtn, noBtn, playBtn, stopBtn, resumeBtn, appBtn, readyBtn, readyStopBtn, readyResumeBtn;
    private volatile boolean playing;
    private boolean repeatOn;                                   // REPEAT button: after a finished mission start the next one by itself
    private Button repeatBtn, countYesBtn, countClearBtn;
    private volatile boolean nextPending;                                // waiting the 4 s pause before the next account
    private final Runnable nextCycle = this::startNextCycle;

    /** Failed clone / open attempts in a row that were answered with "close the app and try again" instead of stopping. */
    private int cloneRetries;
    private static final int MAX_CLONE_RETRIES = 4;

    /** Remembers that a job is running, so that after the phone killed this service and restarted it the job goes on by itself. */
    private void persistRun() {
        applyMode();                                            // every change of playing / nextPending passes here: show the panel or only STOP
        try { prefs.edit().putBoolean("auto_run", playing || nextPending).putBoolean("auto_ready", readyMode).apply(); } catch (Exception ignored) { }   // READY and PLAY (with REPEAT) both survive a kill of the tool
    }
    /** Watchdog: with REPEAT ON, a mission that neither finishes nor fails for 6 minutes is abandoned and a fresh account is started. */
    private static final long WATCHDOG_MS = 10 * 60_000L;
    private final Runnable watchdog = () -> restartCycle("Stuck for 10 min");
    private int findTries;
    /** The app that is cloned / opened inside the clone app (Settings > Target app: Mako, Tigo or Niko). */
    private static String cloneApp() { return Cfg.targetApp(); }
    /** The app PLAY opens first: "Multiple App" or "Clone Master" (Settings > Clone app). */
    private static String target() { return Cfg.cloneApp(); }
    private TextView statsView, pendView;
    private long lastTap;
    private SharedPreferences prefs;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        prefs = getSharedPreferences("overlay", MODE_PRIVATE);
        Cfg.init(this);
        Chat.startFast(this);
        repeatOn = prefs.getBoolean("repeat", false);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Floating tool", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            try { getSharedPreferences("overlay", MODE_PRIVATE).edit().putBoolean("auto_run", false).apply(); } catch (Exception ignored) { }
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        // Must be called promptly after startForegroundService().
        Notification n = buildNotification(QueueStore.get(this).count());
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
        if (!LicenseManager.isActive(this)) {
            Toast.makeText(this, "Activation key needed or expired", Toast.LENGTH_LONG).show();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow “Display over other apps” first", Toast.LENGTH_LONG).show();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (root == null) { createOverlay(); autoOn = false; }   // fresh start: the floating tool alone never auto-clicks, wait for PLAY
        instance = this;
        uploadYes(false);                                       // retry YES emails that could not be saved earlier
        QueueBus.register(onQueueChanged);
        running = true;
        refresh();
        main.removeCallbacks(ticker);
        main.post(ticker);
        main.removeCallbacks(a11yGuard);
        main.postDelayed(a11yGuard, 1000);
        if (a11yObserver == null) {                                              // react the moment the setting changes (no waiting for the timer)
            a11yObserver = new android.database.ContentObserver(main) {
                @Override public void onChange(boolean selfChange) { guardSafe(); }
            };
            getContentResolver().registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, a11yObserver);
        }
        if (intent == null && prefs.getBoolean("auto_run", false) && (prefs.getBoolean("auto_ready", false) || QueueStore.get(this).peek() != null)) resumeAfterKill();
        return START_STICKY;   // system restarts the tool if the process is killed
    }

    /** The phone killed the tool while a job was running (battery saver / low memory) and restarted it: do not sit idle, carry on. */
    private void resumeAfterKill() {
        readyMode = prefs.getBoolean("auto_ready", false);                                  // the same kind of job (READY or PLAY) goes on
        autoOn = true; reopenSame = false; playing = true; findTries = 0; cloneRetries = 0;
        updatePlayState();
        Toast.makeText(this, "Tool was restarted by the phone - continuing", Toast.LENGTH_LONG).show();
        main.postDelayed(() -> {
            if (!playing || !autoOn) return;                                       // STOP pressed meanwhile
            final EmailAccessibilityService a = EmailAccessibilityService.instance;
            if (a == null) { findAndOpen(); return; }
            a.closeAppViaRecents(ok -> main.post(() -> { if (playing && autoOn) findAndOpen(); }));
        }, 4000);
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (root != null) root.post(() -> root.clampAndApply());
    }

    @Override public void onDestroy() {
        try { prefs.edit().putBoolean("auto_run", false).apply(); } catch (Exception ignored) { }   // a normal stop; if the PHONE kills the process onDestroy never runs and the flag stays
        running = false;
        autoOn = false;
        nextPending = false; main.removeCallbacks(nextCycle);
        if (instance == this) instance = null;
        main.removeCallbacks(ticker);
        main.removeCallbacks(a11yGuard);
        try { if (a11yObserver != null) getContentResolver().unregisterContentObserver(a11yObserver); } catch (Exception ignored) { }
        main.removeCallbacks(findRetry);
        if (LicenseServer.configured()) {                       // tell the server the tool is no longer running
            final android.content.Context app = getApplicationContext();
            io.execute(() -> LicenseManager.sync(app, false));
        }
        io.shutdown();
        QueueBus.unregister(onQueueChanged);
        if (stopH != null) {
            stopH.post(() -> { try { if (fastAttached) { wm.removeView(fastStopBtn); fastAttached = false; } } catch (Exception ignored) { } if (stopThread != null) stopThread.quitSafely(); });
        }
        if (root != null) {
            try { wm.removeView(root); } catch (Exception ignored) { }
            root = null;
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- license

    /** Keeps the notification's time-left fresh and shuts the tool down the moment the key runs out. */
    // ---- Accessibility guard: when "Email Pool" is switched OFF in Accessibility settings (by the phone, by Close all, by mistake) it is switched ON again.
    //      Android only lets an app do this with the WRITE_SECURE_SETTINGS permission, granted ONCE from a computer:
    //      adb shell pm grant com.emailpool.manager android.permission.WRITE_SECURE_SETTINGS
    private long lastA11yHint;
    private final Runnable a11yGuard = new Runnable() {
        @Override public void run() {
            guardSafe();
            main.postDelayed(this, 2000);
        }
    };

    private long lastGuardErr;
    private boolean guardAnnounced;
    private android.database.ContentObserver a11yObserver;

    private void guardSafe() {
        try {
            if (!guardAnnounced) {
                guardAnnounced = true;
                boolean ok = checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == android.content.pm.PackageManager.PERMISSION_GRANTED;
                Toast.makeText(this, "Accessibility auto-on: permission " + (ok ? "OK" : "MISSING"), Toast.LENGTH_SHORT).show();
            }
            guardAccessibility();
        } catch (Throwable e) {
            long t = SystemClock.elapsedRealtime();
            if (t - lastGuardErr > 10_000L) { lastGuardErr = t; Toast.makeText(this, "Accessibility auto-on failed: " + e, Toast.LENGTH_LONG).show(); }
        }
    }

    /** Called by the accessibility service the moment it is switched off / unbound. */
    static void guardNow() {
        final OverlayService s = instance;
        if (s != null) { s.main.postDelayed(s::guardSafe, 300); s.main.postDelayed(s::guardSafe, 1500); }
    }

    private void guardAccessibility() {
        final String comp = new android.content.ComponentName(this, EmailAccessibilityService.class).flattenToString();
        String cur = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        boolean listed = false;
        if (cur != null) for (String p : cur.split(":")) if (p.equalsIgnoreCase(comp) || p.equalsIgnoreCase(getPackageName() + "/" + EmailAccessibilityService.class.getName())) listed = true;
        if (listed && Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1) return;      // ON
        if (checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            String now = cur == null || cur.isEmpty() ? comp : (listed ? cur : cur + ":" + comp);
            Settings.Secure.putString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, now);
            Settings.Secure.putInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            Toast.makeText(this, "Accessibility was OFF - switched ON again", Toast.LENGTH_SHORT).show();
            return;
        }
        long t = SystemClock.elapsedRealtime();
        if (t - lastA11yHint > 60_000L) {                                         // no permission: say it (once a minute)
            lastA11yHint = t;
            Toast.makeText(this, "Accessibility \u201cEmail Pool\u201d is OFF. Turn it on. (Auto-on needs: adb shell pm grant " + getPackageName() + " android.permission.WRITE_SECURE_SETTINGS - once)", Toast.LENGTH_LONG).show();
        }
    }

    private void tick() {
        final android.content.Context appU = getApplicationContext();
        new Thread(() -> Updater.check(appU, false)).start();     // own update check: independent of Remote.pull and of the licence
        LicenseManager.Status s = LicenseManager.status(this);
        if (s.state != LicenseManager.ACTIVE) { expire(); return; }
        long nowMs = SystemClock.elapsedRealtime();
        if (LicenseServer.configured() && (lastSyncAt == 0 || nowMs - lastSyncAt >= 5 * 60_000L)) {
            lastSyncAt = nowMs;                                  // heartbeat: shows 'running' in keygen.html, applies disable/move
            final android.content.Context app = getApplicationContext();
            io.execute(() -> LicenseManager.sync(app, true));
        }
        if (LicenseServer.configured() && (lastPullAt == 0 || nowMs - lastPullAt >= 30_000L)) {
            lastPullAt = nowMs;                                  // files the admin sent to this phone
            final android.content.Context app2 = getApplicationContext();
            io.execute(() -> Remote.pull(app2));
        }
        refresh();
        long next = s.lifetime ? 60_000L : Math.min(15_000L, s.remainingMs + 50);
        main.postDelayed(ticker, Math.max(next, 500));
    }

    private void expire() {
        Toast.makeText(this, "Activation expired — enter a new key", Toast.LENGTH_LONG).show();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        QueueBus.changed();
    }

    /** Every action re-checks the license so an expired key can't be used even for one more tap. */
    private boolean licensed() {
        if (LicenseManager.isActive(this)) return true;
        expire();
        return false;
    }

    // ---------------------------------------------------------------- notification

    private String timeLeft() {
        LicenseManager.Status ls = LicenseManager.status(this);
        return LicenseManager.describe(ls) + (ls.lifetime ? "" : " left");
    }

    private Notification buildNotification(int count) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, OverlayService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Email Pool is active")
                .setContentText(count + " pair" + (count == 1 ? "" : "s") + " remaining • " + timeLeft())
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stat), "Stop", stop).build());
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    private void refresh() {
        int n = QueueStore.get(this).count();
        if (countView != null) {
            String t = n >= 10000 ? (n / 1000) + "k" : String.valueOf(n);
            countView.setText(t);
            if (handleView != null) handleView.setText(t);
            float a = n > 0 ? 1f : 0.45f;
            copyMailBtn.setAlpha(a);
            copyPassBtn.setAlpha(a);
            String nm = Tally.name(this), pend = Tally.pending(this);
            int un = Tally.unsentCount(this);
            statsView.setText((nm.isEmpty() ? "No name" : nm) + "\n✔ " + Tally.yes(this) + "   ✘ " + Tally.no(this)
                    + (un > 0 ? "   ⇡" + un : ""));
            pendView.setText(pend == null ? "Pending: none" : "Pending:\n" + pend);
            pendView.setTextColor(pend == null ? 0x99FFFFFF : 0xFFFBBF24);
            yesBtn.setAlpha(pend == null ? 0.45f : 1f);
            noBtn.setAlpha(pend == null ? 0.45f : 1f);
        }
        getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification(n));
    }

    // ---------------------------------------------------------------- actions

    private boolean debounced() {
        long now = SystemClock.uptimeMillis();
        if (now - lastTap < 250) return true;  // ignore accidental double taps
        lastTap = now;
        return false;
    }

    private void doCopyMail() {
        if (!licensed() || debounced()) return;
        QueueStore.Pair p = QueueStore.get(this).peek();
        if (p == null) { Toast.makeText(this, "Queue is empty", Toast.LENGTH_SHORT).show(); return; }
        QueueStore.lastEmail = p.email;
        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                .setPrimaryClip(ClipData.newPlainText("email", p.email));
        flash(copyMailBtn, "COPIED", "COPY\nMAIL");
    }

    /** Called by the accessibility service when Google's "Sign in" screen appears:
     *  opens the tool if it is hidden, presses COPY MAIL, taps the "Email or phone" box, PASTE MAIL (verified), then NEXT. */
    static void autoCopyMail() {
        final OverlayService s = instance;
        autoBusyAt = SystemClock.uptimeMillis();
        if (s != null && !readyMode) s.main.post(() -> s.runAuto(false));
    }

    /** v3.20: heartbeat of the mail / password fill chain (set at every step of it). The screen handler starts the chain again only when this is old = the chain died. */
    static volatile long autoBusyAt;
    static boolean autoChainAlive() { return SystemClock.uptimeMillis() - autoBusyAt < 1200L; }

    /** Same for Google's password screen: COPY PASS, tap the password box, PASTE PASS (verified), then NEXT. */
    static void autoCopyPass() {
        final OverlayService s = instance;
        autoBusyAt = SystemClock.uptimeMillis();
        if (s != null && !readyMode) s.main.post(() -> s.runAuto(true));
    }

    /** The tool's personal stock: the pair being worked on. It is taken from the pool WITHOUT removing it and is kept
     *  (also across app restarts) until the sign-in is finished, so a retry (Back, stuck loading, ...) pastes the SAME pair. */
    private QueueStore.Pair stockPair() {
        String e = prefs.getString("stock_e", null), p = prefs.getString("stock_p", null);
        if (e != null && p != null && !QueueStore.get(this).contains(e)) {     // removed from the queue meanwhile: never reuse it
            prefs.edit().remove("stock_e").remove("stock_p").apply();
            e = null; p = null;
        }
        if (e != null && p != null) return new QueueStore.Pair(e, p);
        QueueStore.Pair n = QueueStore.get(this).peek();
        if (n == null) { Toast.makeText(this, "Queue is empty", Toast.LENGTH_SHORT).show(); return null; }
        prefs.edit().putString("stock_e", n.email).putString("stock_p", n.password).apply();
        return n;
    }

    /** Google keeps showing "Something went wrong": close the app (Recents), reopen Multiple App, new clone, same pair. */
    static void onGoogleError() {
        final OverlayService s = instance;
        if (s != null) s.main.post(s::restartAfterError);
    }

    /** Google refused the account for good ("...2-Step Verification policy", "Contact your admin"): retrying the SAME
     *  email would only fail again, so it is removed from the pool and a brand-new clone signs in with the next one. */
    static void onAdminBlocked() {
        final OverlayService s = instance;
        if (s != null) s.main.post(s::restartAfterAdminBlock);
    }

    /** Org refused this mail for good: remove it from the pool and the stock. False (and the tool stops) when no mail is left. */
    static boolean dropBlockedMail() {
        final OverlayService s = instance;
        return s == null || s.dropBlocked();
    }

    private boolean dropBlocked() {
        if (readyMode) return true;                              // READY: no pool mail is involved, nothing to drop
        QueueStore.Pair blocked = stockPair();
        if (blocked != null) QueueStore.get(this).remove(blocked.email);
        prefs.edit().remove("stock_e").remove("stock_p").apply();
        if (QueueStore.get(this).peek() == null) {
            playing = false; autoOn = false; updatePlayState();
            Toast.makeText(this, "Email removed (blocked by admin policy) - the pool is now empty", Toast.LENGTH_LONG).show();
            return false;
        }
        Toast.makeText(this, "Email removed (blocked by admin policy) - trying the next one", Toast.LENGTH_SHORT).show();
        return true;
    }

    private void restartAfterAdminBlock() {
        final EmailAccessibilityService a = EmailAccessibilityService.instance;
        if (a == null) return;
        if (!licensed()) { a.errorResetFinished(); return; }
        if (a.progressScreenVisible()) { a.errorResetFinished(); return; }          // moved on to a normal screen: do not close the app
        // the blocked mail was already dropped by dropBlockedMail() (before TRY AGAIN was pressed)
        if (!readyMode && QueueStore.get(this).peek() == null) {
            a.errorResetFinished();
            playing = false; autoOn = false; updatePlayState();
            return;
        }
        playing = true;
        findTries = 0;
        updatePlayState();
        reopenSame = a.lastCloneNo > 0;                                           // the clone stays: only the mail changes
        Toast.makeText(this, "Email removed (blocked by admin policy) - trying the next one in the same clone", Toast.LENGTH_LONG).show();
        a.closeAppViaRecents(ok -> main.post(() -> { if (playing) findAndOpen(); }));
    }

    /** The tool's stock pair (taken from the pool on first use, then kept until the sign-in is finished). */
    static QueueStore.Pair stock(Context c) {
        OverlayService s = instance;
        return s != null ? s.stockPair() : QueueStore.get(c).peek();
    }

    /** true: the next startClone() re-opens the SAME clone instead of making a new one. */
    private boolean reopenSame;

    private void restartAfterError() {
        final EmailAccessibilityService a = EmailAccessibilityService.instance;
        if (a == null) return;
        if (!licensed()) { a.errorResetFinished(); return; }
        if (a.pastLogin) {                               // signed in already: the app is NEVER closed
            a.errorResetFinished();
            Toast.makeText(this, "Signed in - not closing the app", Toast.LENGTH_SHORT).show();
            return;
        }
        if (a.progressScreenVisible()) {                 // Google services / I agree / Gender / home ... is on screen: the sign-in is moving on, do NOT close the app
            a.errorResetFinished();
            Toast.makeText(this, "Sign-in is still moving - not closing the app", Toast.LENGTH_SHORT).show();
            main.removeCallbacks(watchdog);
            if (repeatOn && playing) main.postDelayed(watchdog, WATCHDOG_MS);
            return;
        }
        a.beginReset();
        reopenSame = a.lastCloneNo > 0;                  // sign-in failed: close the app, open the SAME clone again (no new clone)
        // The pair stays in the stock (saved on the phone): the same clone signs in with the SAME mail/pass.
        playing = true;
        findTries = 0;
        updatePlayState();
        a.closeAppViaRecents(ok -> main.post(() -> {
            if (playing) findAndOpen();                          // Multiple App -> new clone -> open -> Google -> same pair
        }));
    }

    /** Mother code bound (Confirm worked): the mission is over, same as pressing STOP. */
    static void missionDone() {
        final OverlayService s = instance;
        if (s == null) { autoOn = false; return; }
        s.main.post(() -> {
            if (s.nextPending) return;                          // the same finished mission reported twice: the 2nd report must never start a 2nd next account / cancel the running one
            if (!s.playing && !autoOn) return;                  // really stopped (STOP clears both flags). If only 'playing' was cleared by a late callback while autoOn is still set, the finish still counts -> REPEAT goes on
            EmailAccessibilityService a = EmailAccessibilityService.instance;
            hideForClose(false);                                // the tool was hidden during Bind: show it again
            s.main.removeCallbacks(s.findRetry);
            s.main.removeCallbacks(s.watchdog);
            if (a != null) { a.cancelFind(); a.resetAuto(); }
            autoOn = false;                                     // nothing is clicked during the pause
            s.playing = false;
            s.updatePlayState();
            if (readyMode && readyTotal > 0) {
                readyDone++;
                if (readyDone >= readyTotal) {                  // every Play Store clone has been done: stop for good
                    s.nextPending = false; s.main.removeCallbacks(s.nextCycle); s.persistRun(); s.updatePlayState();
                    Toast.makeText(s, "All " + readyTotal + " done in " + fmtTime(s.lastMissionMs) + " (last one) - stopped", Toast.LENGTH_LONG).show();
                    return;
                }
                Toast.makeText(s, readyDone + " of " + readyTotal + " done", Toast.LENGTH_SHORT).show();
            }
            if (s.repeatOn) {                                   // REPEAT: begin the next account after a short pause
                s.nextPending = true; s.persistRun();
                Toast.makeText(s, "Mission finished in " + fmtTime(s.lastMissionMs) + " - next account in " + Cfg.i("repeat_s") + " s (STOP to cancel)", Toast.LENGTH_LONG).show();
                s.main.postDelayed(s.nextCycle, Cfg.i("repeat_s") * 1000L);
                s.scheduleRepeatHeal();
                return;
            }
            Toast.makeText(s, "Mission finished in " + fmtTime(s.lastMissionMs) + " - code bound", Toast.LENGTH_LONG).show();
        });
    }

    /** A mission step failed for good (code did not paste, Confirm did not work ...): with REPEAT ON start a fresh account instead of idling. */
    /** Google is on a slow loading screen ("Checking info" / "Getting account info"): push the REPEAT watchdog back so it does not
     *  abandon the account and start a new one while Google is only slow. */
    static void loadingAlive() {
        final OverlayService s = instance;
        if (s == null) return;
        s.main.post(() -> {
            if (s.repeatOn && s.playing && !s.nextPending) {
                s.main.removeCallbacks(s.watchdog);
                s.main.postDelayed(s.watchdog, WATCHDOG_MS);
            }
        });
    }

    static void missionFailed(String why) {
        final OverlayService s = instance;
        if (s != null) s.main.post(() -> {
            EmailAccessibilityService a = EmailAccessibilityService.instance;
            hideForClose(false);
            if (a != null && a.pastLogin) { a.retryBind(why); return; }   // signed in: never close the app before the code is bound
            s.restartCycle(why);
        });
    }

    /** Bind failed too many times: the tool STOPS (REPEAT on or off) and the app is left exactly where it is - nothing is closed, no next account. */
    static void stopBindFailed(final String why) {
        final OverlayService s = instance;
        autoOn = false;
        if (s == null) return;
        s.main.post(() -> {
            if (s.repeatOn && s.playing) {                      // REPEAT ON: this account cannot be bound - never sit idle on its page: skip it, close the app, next account
                EmailAccessibilityService a0 = EmailAccessibilityService.instance;
                hideForClose(false);
                s.main.removeCallbacks(s.watchdog); s.main.removeCallbacks(s.findRetry);
                if (a0 != null) { a0.cancelFind(); a0.resetAuto(); }
                s.playing = false; autoOn = false;
                if (readyMode && readyTotal > 0 && ++readyDone >= readyTotal) {
                    s.nextPending = false; s.persistRun(); s.updatePlayState();
                    Toast.makeText(s, "All " + readyTotal + " done (last one failed: " + why + ") - stopped", Toast.LENGTH_LONG).show();
                    return;
                }
                s.nextPending = true; s.persistRun();
                Toast.makeText(s, why + " - skipping this account, next one in " + Cfg.i("repeat_s") + " s (STOP to cancel)", Toast.LENGTH_LONG).show();
                s.main.postDelayed(s.nextCycle, Cfg.i("repeat_s") * 1000L);
                s.scheduleRepeatHeal();
                return;
            }
            readyMode = false;
            hideForClose(false);
            s.nextPending = false; s.main.removeCallbacks(s.nextCycle);
            s.main.removeCallbacks(s.watchdog); s.main.removeCallbacks(s.findRetry);
            s.playing = false;
            EmailAccessibilityService a = EmailAccessibilityService.instance;
            if (a != null) { a.cancelClose(); a.cancelFind(); a.resetAuto(); }
            s.updatePlayState();
            Toast.makeText(s, "STOPPED: " + why + " - the app was NOT closed", Toast.LENGTH_LONG).show();
        });
    }

    private void restartCycle(String why) {
        main.removeCallbacks(watchdog);
        if (!repeatOn || nextPending || !playing) return;      // REPEAT off, already restarting, or STOP pressed
        EmailAccessibilityService a = EmailAccessibilityService.instance;
        if (a != null && !a.pastLogin && a.lastCloneNo > 0) {  // not signed in after the long wait: close the app, open the SAME clone again
            Toast.makeText(this, why + " - closing the app, same clone again", Toast.LENGTH_LONG).show();
            restartAfterError();
            return;
        }
        if (a != null && a.pastLogin) {                        // signed in but the code is not bound yet: NEVER clear Recents, keep trying the bind
            main.postDelayed(watchdog, WATCHDOG_MS);
            if (!a.bindBusy()) a.retryBind(why);                 // bind already running = leave it alone
            return;
        }
        main.removeCallbacks(findRetry);
        if (a != null) { a.cancelFind(); a.resetAuto(); }
        autoOn = false;
        nextPending = true; persistRun();
        Toast.makeText(this, why + " - next account in " + Cfg.i("repeat_s") + " s (STOP to cancel)", Toast.LENGTH_LONG).show();
        main.postDelayed(nextCycle, Cfg.i("repeat_s") * 1000L);
    }

    /** Called when the whole sign-in succeeded: now the pair leaves the pool and becomes "Pending" (YES / NO). */
    static void finishStock() {
        final OverlayService s = instance;
        if (s != null && !readyMode) s.main.post(s::finishPairNow);
    }

    private void finishPairNow() {
        String e = prefs.getString("stock_e", null), p = prefs.getString("stock_p", null);
        if (e == null || p == null) return;
        prefs.edit().remove("stock_e").remove("stock_p").apply();
        QueueStore.get(this).remove(e);
        String old = Tally.pending(this);
        Tally.setPending(this, e, p);
        if (old != null && !old.equals(e))
            Toast.makeText(this, "Previous pending (" + old + ") was skipped", Toast.LENGTH_SHORT).show();
        QueueBus.changed();
    }

    private void runAuto(final boolean pass) {
        if (root == null || copyMailBtn == null) return;
        final boolean wasHidden = collapsed && !isRunning();     // while a job runs the panel stays hidden (only STOP shows); the buttons still work invisibly
        if (wasHidden) setCollapsed(false);                      // tool was off/hidden -> open it first
        main.postDelayed(() -> {
            if (root == null) return;
            lastTap = 0;                                         // never let the debounce swallow the auto COPY
            QueueStore.Pair sp = stockPair();                    // 1) COPY MAIL / COPY PASS from the stock (pool is not touched)
            if (sp == null) return;
            QueueStore.lastEmail = sp.email;
            QueueStore.lastPassword = sp.password;
            try {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                        .setPrimaryClip(ClipData.newPlainText(pass ? "password" : "email", pass ? sp.password : sp.email));
            } catch (Exception ignored) { }
            if (pass) flash(copyPassBtn, "COPIED", "COPY\nPASS"); else flash(copyMailBtn, "COPIED", "COPY\nMAIL");
            // 2) tap the text box right away (the clipboard is already set), 3) PASTE the moment the box has focus
            autoFocusTry(pass, android.os.SystemClock.uptimeMillis(), false);
        }, Cfg.msp(wasHidden ? 200 : 0));
    }

    /** Taps the box (once it exists) and goes on to PASTE as soon as it has focus - or after the max wait at the latest. All waits follow the ONE speed slider live. */
    private void autoFocusTry(final boolean pass, final long t0, boolean tapped) {
        autoBusyAt = SystemClock.uptimeMillis();
        if (root == null || !autoOn) return;
        EmailAccessibilityService a = EmailAccessibilityService.instance;
        if (a == null) return;
        if (!tapped) tapped = a.focusEmailField();
        final boolean tp = tapped;
        // v3.20: the box is not on screen yet (page still loading): WAIT for it (up to 10 s, looking every 30 ms) instead of pasting into nothing and retrying slowly
        if (!tp) {
            if (android.os.SystemClock.uptimeMillis() - t0 < 10_000L && !a.wrongScreenFor(pass)) { main.postDelayed(() -> autoFocusTry(pass, t0, false), 30); return; }
            autoBusyAt = 0; return;
        }
        long max = Math.max(Cfg.msp(Cfg.i("paste_tap_ms") + Cfg.i("paste_focus_ms")), 120L);   // v3.19: wait for the cursor up to 0.12 s (real time), paste the moment it is there; the old 5 ms cap pasted into a box that was not ready yet, got wiped and had to paste again
        if ((tp && a.fieldFocused()) || android.os.SystemClock.uptimeMillis() - t0 >= max) { autoPasteTry(pass, 0); return; }
        main.postDelayed(() -> autoFocusTry(pass, t0, tp), Math.max(8L, Cfg.msp(40)));
    }

    /** PASTE MAIL / PASTE PASS with verification: the moment the text is really in the box -> NEXT. If not, paste again. */
    private void autoPasteTry(final boolean pass, final int attempt) {
        autoBusyAt = SystemClock.uptimeMillis();
        if (root == null || !autoOn) return;                    // STOP pressed: only then does it end
        EmailAccessibilityService s = EmailAccessibilityService.instance;
        final String text = pass ? QueueStore.lastPassword : QueueStore.lastEmail;
        if (s == null || text == null) return;
        if (s.wrongScreenFor(pass)) { autoBusyAt = 0; return; }  // v3.20: the screen moved on (mail chain on the password screen ...): never paste the wrong text; the screen handler starts the right chain
        try {
            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("value", text));
        } catch (Exception ignored) { }
        final boolean ok = s.pasteIntoFocused(text) == EmailAccessibilityService.OK;
        if (ok) { if (pass) flash(pastePassBtn, "PASTED", "PASTE\nPASS"); else flash(pasteMailBtn, "PASTED", "PASTE\nMAIL"); }
        autoPasteWatch(pass, attempt, ok, text, android.os.SystemClock.uptimeMillis());
    }

    /** Looks at the box every ~40 ms after a paste: text there -> NEXT at once. Only when it is still not there after the max wait, decide to paste again. */
    private void autoPasteWatch(final boolean pass, final int attempt, final boolean ok, final String text, final long t0) {
        autoBusyAt = SystemClock.uptimeMillis();
        if (root == null || !autoOn) return;
        EmailAccessibilityService sv = EmailAccessibilityService.instance;
        if (sv == null) return;
        if (sv.wrongScreenFor(pass)) { autoBusyAt = 0; return; } // v3.20: wrong screen for this chain: stop (no NEXT, no retry)
        if (ok && sv.fieldHasText(text)) { autoNextTry(pass, 0); return; }                 // landed: NEXT right now
        // The 1st paste often lands before the box is really ready (it is accepted but wiped at once): look only ~90 ms for it, then paste again right away.
        // The 2nd / 3rd look is also short, so the second try never feels late.
        long chk = Cfg.i("paste_check_ms");
        chk = attempt == 0 ? Math.min(chk, 60L) : Math.min(chk, 100L);   // v3.17: look sooner, paste again sooner
        long max = Cfg.msp(ok ? chk : Math.max(100L, Math.min(Cfg.i("paste_retry_ms"), 200L)));
        if (android.os.SystemClock.uptimeMillis() - t0 < max) {
            main.postDelayed(() -> autoPasteWatch(pass, attempt, ok, text, t0), Math.max(10L, Cfg.msp(40)));
            return;
        }
        // password boxes may hide their text from accessibility, so after a few accepted pastes trust the result
        if (ok && pass && attempt >= Cfg.i("paste_pass_trust") - 1) { autoNextTry(pass, 0); return; }
        // never gives up while the screen is still there: only STOP (autoOn false) or the screen moving on ends it
        if (attempt >= Cfg.i("paste_max_tries") - 1 && !(pass ? sv.passwordVisible() : sv.signinVisible())) return;
        if ((attempt + 1) % Cfg.i("paste_refocus_every") == 0) sv.focusEmailField();                         // tap the box again every second retry
        autoPasteTry(pass, attempt >= Cfg.i("paste_max_tries") - 1 ? Math.max(0, Cfg.i("paste_max_tries") - 8) : attempt + 1);
    }

    /** After a verified paste: press NEXT at once, then watch; the moment the screen moves on we stop. Same screen after ~0.8 s = NEXT did nothing: press again. */
    private void autoNextTry(final boolean pass, final int attempt) {
        autoBusyAt = SystemClock.uptimeMillis();
        if (root == null || !autoOn) return;
        EmailAccessibilityService s = EmailAccessibilityService.instance;
        if (s == null) return;
        if (attempt > 0 && !(pass ? s.passwordVisible() : s.signinVisible())) { autoBusyAt = 0; return; }   // screen moved on: NEXT worked
        if (attempt >= Cfg.i("next_tries")) { autoPasteTry(pass, 0); return; }            // NEXT did nothing several times: paste again and keep going (STOP ends it)
        boolean pressed = s.tapNext(attempt);
        if (pressed) Toast.makeText(this, "NEXT", Toast.LENGTH_SHORT).show();
        autoNextWatch(pass, attempt, pressed, android.os.SystemClock.uptimeMillis());
    }

    private void autoNextWatch(final boolean pass, final int attempt, final boolean pressed, final long t0) {
        autoBusyAt = SystemClock.uptimeMillis();
        if (root == null || !autoOn) return;
        EmailAccessibilityService s = EmailAccessibilityService.instance;
        if (s == null) return;
        if (pressed && !(pass ? s.passwordVisible() : s.signinVisible())) { autoBusyAt = 0; return; }       // screen moved on: done
        long now = android.os.SystemClock.uptimeMillis();
        if (now - t0 >= Math.max(300L, Cfg.msp(Cfg.i("next_wait_ms")))) { autoNextTry(pass, attempt + 1); return; }
        boolean p = pressed || s.tapNext(attempt);                                       // NEXT button was not on screen yet: press it the moment it shows
        main.postDelayed(() -> autoNextWatch(pass, attempt, p, p && !pressed ? android.os.SystemClock.uptimeMillis() : t0), Math.max(8L, Cfg.msp(40)));
    }

    private void doCopyPass() {
        if (!licensed() || debounced()) return;
        QueueStore.Pair p = QueueStore.get(this).peek();
        if (p == null) { Toast.makeText(this, "Queue is empty", Toast.LENGTH_SHORT).show(); return; }
        QueueStore.lastEmail = p.email;
        QueueStore.lastPassword = p.password;
        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                .setPrimaryClip(ClipData.newPlainText("password", p.password));
        flash(copyPassBtn, "COPIED", "COPY\nPASS");
        QueueStore.get(this).remove(p.email);   // pair is done once its password has been taken
        if (p.email.equals(prefs.getString("stock_e", null))) prefs.edit().remove("stock_e").remove("stock_p").apply();
        String old = Tally.pending(this);
        Tally.setPending(this, p.email, p.password);   // now waiting for YES / NO (password kept for the sheet)
        if (old != null && !old.equals(p.email))
            Toast.makeText(this, "Previous pending (" + old + ") was skipped", Toast.LENGTH_SHORT).show();
        QueueBus.changed();
    }

    /** YES: counts it and saves the email (+ "yes") into the Google Sheet. NO: only counts it. */
    private void doDecide(boolean yes) {
        if (!licensed() || debounced()) return;
        String pend = Tally.pending(this);
        if (pend == null) { Toast.makeText(this, "Nothing pending — copy a password first", Toast.LENGTH_SHORT).show(); return; }
        if (yes && !Tally.sheetId(this).isEmpty() && Tally.name(this).isEmpty()) {
            Toast.makeText(this, "Set a name in the app first (the sheet row needs it)", Toast.LENGTH_LONG).show();
            return;
        }
        if (yes) {
            Tally.decideYes(this, pend);
            if (Tally.sheetId(this).isEmpty())
                Toast.makeText(this, "YES counted — add your Google Sheet link in the app to save it", Toast.LENGTH_LONG).show();
        } else {
            Tally.decideNo(this);
        }
        QueueBus.changed();
        if (yes) uploadYes(true);
    }

    /** Sends waiting YES emails to the sheet in the background; keeps them queued if it fails. */
    private void uploadYes(final boolean report) {
        if (Tally.unsentCount(this) == 0) return;
        final Context app = getApplicationContext();
        try {
            io.execute(() -> {
                Tally.flush(app);
                main.post(() -> {
                    QueueBus.changed();
                    String err = Tally.error(app);
                    if (report && !err.isEmpty() && !Tally.sheetId(app).isEmpty())
                        Toast.makeText(app, err, Toast.LENGTH_LONG).show();
                });
            });
        } catch (Exception ignored) { }          // executor already shut down
    }

    private void doPaste(String text, String emptyMsg, Button btn, String temp, String normal) {
        if (!licensed()) return;
        if (text == null) { Toast.makeText(this, emptyMsg, Toast.LENGTH_SHORT).show(); return; }
        EmailAccessibilityService s = EmailAccessibilityService.instance;
        if (s == null) {
            Toast.makeText(this, "Turn on Email Pool in Accessibility settings to enable PASTE", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) { }
            return;
        }
        // Put the exact field we want on the clipboard first, since the clipboard may currently
        // hold the *other* field (e.g. password was copied after email).
        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                .setPrimaryClip(ClipData.newPlainText("value", text));
        switch (s.pasteIntoFocused(text)) {
            case EmailAccessibilityService.OK: flash(btn, temp, normal); break;
            case EmailAccessibilityService.NO_FIELD:
                Toast.makeText(this, "Tap a text field first", Toast.LENGTH_SHORT).show(); break;
            default:
                Toast.makeText(this, "This field doesn’t accept pasting", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------------------------------------------------------------- PLAY / STOP (opens "Multiple App")

    private final Runnable findRetry = this::findAndOpen;

    private void doPlay() {
        if (!licensed() || debounced()) return;
        autoOn = true;                                          // from now on every screen handler is active
        readyMode = false;
        reopenSame = false;
        cloneRetries = 0;
        nextPending = false; main.removeCallbacks(nextCycle);
        playing = true;
        findTries = 0;
        updatePlayState();
        findAndOpen();
    }

    /** RESUME: carry on from whatever screen is in front now (nothing is closed or restarted). Works after a STOP, after an error stop and while running. */
    private void doResume() { resumeCommon(false); }

    /** READY RESUME: exactly like RESUME (carry on from whatever screen is in front) but in READY mode: no pool mail, the mail shown by Google is used. */
    private void doReadyResume() { resumeCommon(true); }

    /** READY: same as PLAY (open Multiple App / Clone Master, clone the target app from Settings, open the clone, tap Google) but the pool is NOT used. */
    private void doReady() {
        if (!licensed() || debounced()) return;
        autoOn = true;
        readyMode = true;
        readyTotal = -1; readyDone = 0;                         // fresh READY: count the Play Store clones again
        reopenSame = false;
        cloneRetries = 0;
        nextPending = false; main.removeCallbacks(nextCycle);
        playing = true;
        findTries = 0;
        updatePlayState();
        Toast.makeText(this, "READY: " + cloneApp() + " - the mail shown by Google will be used (pool not touched)", Toast.LENGTH_LONG).show();
        findAndOpen();
    }

    private void resumeCommon(final boolean ready) {
        if (!licensed() || debounced()) return;
        final EmailAccessibilityService a = EmailAccessibilityService.instance;
        if (a == null) {
            Toast.makeText(this, "Turn on Email Pool in Accessibility first", Toast.LENGTH_LONG).show();
            return;
        }
        if (!ready && stockPair() == null) return;               // pool empty and nothing in stock (toast shown); READY does not need the pool
        main.removeCallbacks(findRetry); main.removeCallbacks(nextCycle); main.removeCallbacks(watchdog);
        hideForClose(false);
        nextPending = false;
        readyMode = ready;
        autoOn = true;
        reopenSame = false;
        cloneRetries = 0;
        findTries = 0;
        playing = true;
        updatePlayState();
        if (repeatOn) main.postDelayed(watchdog, WATCHDOG_MS);
        Intent launch = findAppLauncher();
        final String pkg = launch != null && launch.getComponent() != null ? launch.getComponent().getPackageName() : null;
        switch (a.resumeFromScreen(target(), pkg, cloneCallback())) {
            case EmailAccessibilityService.RESUME_CLONE_APP:
                Toast.makeText(this, "Resume: " + target() + " is open - continuing", Toast.LENGTH_SHORT).show();
                startClone(pkg);
                break;
            case EmailAccessibilityService.RESUME_UNKNOWN:
                Toast.makeText(this, "Resume: screen not recognised - opening " + target(), Toast.LENGTH_SHORT).show();
                findAndOpen();
                break;
            default:                                            // handlers / login step already carrying on
                break;
        }
    }

    /** Cycles the target app (Mako, Tigo, Niko). Not while a job is running. */
    private void doChangeApp() {
        if (debounced()) return;
        if (playing) { Toast.makeText(this, "Press STOP first", Toast.LENGTH_SHORT).show(); return; }
        String[] t = Cfg.TARGETS;
        int i = 0;
        for (int k = 0; k < t.length; k++) if (t[k].equalsIgnoreCase(cloneApp())) i = k;
        Cfg.setTargetApp(t[(i + 1) % t.length]);
        appBtn.setText("APP: " + cloneApp());
        Toast.makeText(this, "App: " + cloneApp(), Toast.LENGTH_SHORT).show();
    }

    // ---- FAST STOP: its own small window that lives on its OWN thread. The main thread is often busy for seconds (screen scans of heavy screens),
    //      so a STOP button on the main thread reacted late. This one reacts at once and cancels the job before the main thread is free again.
    private android.os.HandlerThread stopThread;
    private android.os.Handler stopH;
    private LinearLayout fastStopBtn;          // STOP button + the mission timer under it
    private TextView fastTimerTv;
    private WindowManager.LayoutParams fastLp;
    private volatile boolean fastAttached;
    private volatile long fPassUntil, fPassSince;
    private boolean fastMoved;

    // ---- READY + REPEAT: the number of "Google Play Store" clones found in Multiple App = how many accounts to do; then the tool stops by itself
    private static volatile int readyTotal = -1, readyDone = 0;
    static boolean wantReadyCount() { final OverlayService s = instance; return s != null && readyMode && s.repeatOn && readyTotal < 0; }
    /** READY + REPEAT start: {@code n} = "Google Play Store" clones (= the last number), {@code existing} = target clones (Mako / Tigo / Niko) that are ALREADY in the list.
     *  Counting starts after the existing ones (existing + 1 ... n). Returns true when there is nothing left to do (the tool is stopped). */
    static boolean setReadyTotal(final int n, final int existing) {
        final OverlayService s = instance;
        if (s == null || n <= 0 || readyTotal >= 0) return false;
        readyTotal = n;
        readyDone = Math.max(0, existing);
        if (readyDone >= n) {
            s.main.post(() -> {
                s.doStop();
                Toast.makeText(s, "Google Play Store clones: " + n + ", " + cloneApp() + " clones already: " + existing + " - nothing left to do", Toast.LENGTH_LONG).show();
            });
            return true;
        }
        s.main.post(() -> Toast.makeText(s, "Google Play Store clones: " + n + ", " + cloneApp() + " clones already: " + existing
                + " - READY will do " + (n - existing) + " more (" + (existing + 1) + " to " + n + "), then stop", Toast.LENGTH_LONG).show());
        return false;
    }

    /** The target app was left (Home screen in front) before the code was bound: open the SAME clone again (nothing is closed, no new clone). */
    static void reopenAfterLeave() {
        final OverlayService s = instance;
        if (s == null) return;
        s.main.post(() -> {
            final EmailAccessibilityService a = EmailAccessibilityService.instance;
            if (a == null || !s.playing || !autoOn || a.lastCloneNo <= 0) return;
            if (a.isClosing()) return;                              // a close is already running
            s.reopenSame = true;
            s.findTries = 0;
            s.updatePlayState();
            // v3.11: remove the Multiple App / clone cards from Recents first (a half-dead app is cleaned), then open the SAME clone again.
            // The account stays signed in inside the clone, so the screen checks go on from whatever the interface shows.
            a.closeAppViaRecents(ok -> s.main.post(() -> { if (s.playing && autoOn) { s.reopenSame = a.lastCloneNo > 0; s.findAndOpen(); } }));
        });
    }

    // ---- mission timer (shown under the STOP button): counts from PLAY / READY / RESUME / next REPEAT account until the mission ends or STOP
    private volatile long missionStart, lastMissionMs;
    private boolean timerWasPlaying;

    private static String fmtTime(long ms) {
        long t = Math.max(0, ms) / 1000, h = t / 3600, m = (t % 3600) / 60, sec = t % 60;
        return h > 0 ? String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, sec) : String.format(java.util.Locale.US, "%02d:%02d", m, sec);
    }

    private String timerText() {
        if (playing && missionStart > 0) {
            String t = fmtTime(android.os.SystemClock.uptimeMillis() - missionStart);
            return readyMode && readyTotal > 0 ? (Math.min(readyDone + 1, readyTotal) + "/" + readyTotal + " " + t) : "Time " + t;
        }
        if (lastMissionMs > 0) return "Last " + fmtTime(lastMissionMs);
        return "Time 00:00";
    }

    private void trackMissionTimer() {                          // called on every change of playing (via applyMode)
        final long now = android.os.SystemClock.uptimeMillis();
        if (playing && !timerWasPlaying) { missionStart = now; timerWasPlaying = true; }
        else if (!playing && timerWasPlaying) { lastMissionMs = now - missionStart; timerWasPlaying = false; }
    }

    private final Runnable fastTick = new Runnable() {
        @Override public void run() {
            try {
                if (!fastAttached || fastTimerTv == null) return;
                fastTimerTv.setText(timerText());
                stopH.postDelayed(this, 500);
            } catch (Exception ignored) { }
        }
    };

    private void showFastStop(final boolean show) {
        if (stopThread == null) {
            if (!show) return;
            stopThread = new android.os.HandlerThread("fast-stop");
            stopThread.start();
            stopH = new Handler(stopThread.getLooper());
        }
        final int px = lp != null ? lp.x : dp(12), py = lp != null ? lp.y : dp(120);
        stopH.post(() -> {
            try {
                if (show) {
                    if (fastStopBtn == null) buildFastStop();
                    if (!fastMoved) { fastLp.x = px; fastLp.y = py; }
                    if (!fastAttached) { wm.addView(fastStopBtn, fastLp); fastAttached = true; }
                    else wm.updateViewLayout(fastStopBtn, fastLp);
                    stopH.removeCallbacks(fastTick); stopH.post(fastTick);
                } else if (fastAttached) {
                    wm.removeView(fastStopBtn); fastAttached = false;
                }
            } catch (Exception ignored) { }
        });
    }

    private void buildFastStop() {
        final Button b = makeButton("■  STOP", 0xFFEF4444, 0xFFB91C1C, v -> { });
        b.setTextSize(12f);
        final TextView tv = new TextView(this);
        tv.setTextColor(0xFFFFFFFF); tv.setTextSize(11f); tv.setTypeface(Typeface.DEFAULT_BOLD); tv.setGravity(Gravity.CENTER);
        tv.setText(timerText()); tv.setBackground(grad(0xFF1E293B, 0xFF0F172A, 10));
        fastTimerTv = tv;
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(b, new LinearLayout.LayoutParams(dp(78), dp(40)));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(78), dp(22));
        tlp.topMargin = dp(2);
        box.addView(tv, tlp);
        fastStopBtn = box;
        fastLp = new WindowManager.LayoutParams(dp(78), dp(64), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);
        fastLp.gravity = Gravity.TOP | Gravity.START;
        final float[] st = new float[4];
        final boolean[] mv = {false};
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop() * 2;
        final View.OnTouchListener dragStop = (v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    st[0] = e.getRawX(); st[1] = e.getRawY(); st[2] = fastLp.x; st[3] = fastLp.y; mv[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!mv[0] && (Math.abs(e.getRawX() - st[0]) > slop || Math.abs(e.getRawY() - st[1]) > slop)) mv[0] = true;
                    if (mv[0]) {
                        fastLp.x = (int) (st[2] + e.getRawX() - st[0]); fastLp.y = (int) (st[3] + e.getRawY() - st[1]);
                        try { wm.updateViewLayout(fastStopBtn, fastLp); } catch (Exception ignored) { }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!mv[0] && v == b) fastStopClicked(); else if (mv[0]) fastMoved = true;   // only the STOP button stops; the timer under it just drags
                    return true;
                default: return true;
            }
        };
        b.setOnTouchListener(dragStop);
        tv.setOnTouchListener(dragStop);
    }

    /** Runs on the fast-stop thread: flags are flipped at once (volatile), the rest of STOP follows on the main thread. */
    private void fastStopClicked() {
        stopSeq++;
        autoOn = false; playing = false; nextPending = false;
        EmailAccessibilityService a = EmailAccessibilityService.instance;
        if (a != null) a.userStop();
        main.post(this::doStop);
    }

    private final Runnable fastRestore = new Runnable() {
        @Override public void run() {
            try {
                long left = fPassUntil - android.os.SystemClock.uptimeMillis();
                if (left > 10) { stopH.postDelayed(this, left + 20); return; }
                fPassSince = 0;
                if (fastAttached && fastLp != null) {
                    fastLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                    wm.updateViewLayout(fastStopBtn, fastLp);
                }
            } catch (Exception ignored) { }
        }
    };

    private boolean fastPassThrough(final long ms) {
        final long now = android.os.SystemClock.uptimeMillis();
        final boolean ready = fPassSince != 0 && now - fPassSince > 100 && fPassUntil > now;
        fPassUntil = Math.max(fPassUntil, now + ms);
        if (fPassSince == 0) fPassSince = now;
        stopH.post(() -> {
            try {
                if (!fastAttached || fastLp == null) return;
                if ((fastLp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0) {
                    fastLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                    wm.updateViewLayout(fastStopBtn, fastLp);
                }
                stopH.removeCallbacks(fastRestore);
                stopH.postDelayed(fastRestore, Math.max(0L, fPassUntil - android.os.SystemClock.uptimeMillis()) + 20);
            } catch (Exception ignored) { }
        });
        return ready;
    }

    static boolean jobActive() { final OverlayService s = instance; return s != null && (s.playing || s.nextPending); }
    static void stopFromOutside() { final OverlayService s = instance; if (s != null) s.main.post(s::doStop); }

    /** Screen rectangle of the floating tool (null when not shown). */
    static android.graphics.Rect toolRect() {
        final OverlayService s = instance;
        if (s != null && s.fastAttached && s.fastLp != null)
            return new android.graphics.Rect(s.fastLp.x, s.fastLp.y, s.fastLp.x + s.dp(78), s.fastLp.y + s.dp(64));
        if (s == null || s.root == null || s.lp == null || !s.root.isShown()) return null;
        int w = s.root.getWidth(), h = s.root.getHeight();
        if (w <= 0 || h <= 0) return null;
        return new android.graphics.Rect(s.lp.x, s.lp.y, s.lp.x + w, s.lp.y + h);
    }

    // ---- REPEAT self-heal: a finished mission with REPEAT on MUST be followed by the next account. If nothing started it a few seconds after the pause
    //      (the flags were cleared by some late callback), it is started here - unless the user pressed STOP meanwhile (stopSeq changed).
    private static volatile int stopSeq;
    private void scheduleRepeatHeal() {
        final int seq = stopSeq;
        main.postDelayed(() -> {
            if (seq != stopSeq || !repeatOn) return;             // STOP pressed / REPEAT switched off
            if (playing && autoOn) return;                       // the next account is already running
            if (!nextPending) { nextPending = true; persistRun(); }
            Toast.makeText(this, "Repeat: next account did not start by itself - starting it now", Toast.LENGTH_SHORT).show();
            startNextCycle();
        }, Cfg.i("repeat_s") * 1000L + 6000L);
    }

    private void doStop() {                                     // never debounced: STOP must always work
        stopSeq++;
        autoOn = false;                                         // every screen handler stops at once
        readyMode = false;
        hideForClose(false);
        nextPending = false; main.removeCallbacks(nextCycle);   // also cancels a REPEAT that is waiting
        main.removeCallbacks(watchdog);
        playing = false;
        main.removeCallbacks(findRetry);
        openTries = 0;
        EmailAccessibilityService s = EmailAccessibilityService.instance;
        if (s != null) { s.userStop(); s.cancelClose(); s.cancelFind(); s.resetAuto(); }
        updatePlayState();
        Toast.makeText(this, "Stopped", Toast.LENGTH_SHORT).show();
    }

    private void doRepeatToggle() {
        if (debounced()) return;
        repeatOn = !repeatOn;
        prefs.edit().putBoolean("repeat", repeatOn).apply();
        if (!repeatOn) { nextPending = false; main.removeCallbacks(nextCycle); persistRun(); }
        updateRepeatState();
        Toast.makeText(this, repeatOn ? "Repeat ON: after the code is bound the next account starts by itself" : "Repeat OFF", Toast.LENGTH_SHORT).show();
    }

    private void updateRepeatState() {
        if (repeatBtn == null) return;
        repeatBtn.setText(repeatOn ? "REPEAT\nON" : "REPEAT\nOFF");
        repeatBtn.setAlpha(repeatOn ? 1f : 0.6f);
        repeatBtn.setBackground(new RippleDrawable(ColorStateList.valueOf(0x66FFFFFF),
                repeatOn ? grad(0xFF22C55E, 0xFF16A34A, 14) : grad(0xFF64748B, 0xFF475569, 14), null));
    }

    /** Mission finished with REPEAT on: close the app, open Multiple App again and clone a NEW Mako (same flow as PLAY). */
    private void startNextCycle() {
        if (!nextPending || !repeatOn) return;                  // STOP / PLAY / repeat switched off while waiting
        nextPending = false;
        if (!licensed()) { autoOn = false; updatePlayState(); return; }
        if (!readyMode && QueueStore.get(this).peek() == null) {
            autoOn = false; playing = false; updatePlayState();
            Toast.makeText(this, "Repeat stopped: the email pool is empty", Toast.LENGTH_LONG).show();
            return;
        }
        autoOn = true;
        reopenSame = false;
        cloneRetries = 0;
        playing = true;
        findTries = 0;
        updatePlayState();
        Toast.makeText(this, "Repeat: starting the next account", Toast.LENGTH_SHORT).show();
        final EmailAccessibilityService a = EmailAccessibilityService.instance;
        if (a == null) { findAndOpen(); return; }
        final int seq = stopSeq;
        a.closeAppViaRecents(ok -> main.post(() -> {
            if (seq != stopSeq || !repeatOn) return;             // the user pressed STOP (or switched REPEAT off) meanwhile
            if (!playing || !autoOn) { playing = true; autoOn = true; updatePlayState(); }   // some late callback cleared the flags: the next account still starts
            findAndOpen();
        }));
    }

    /** A job is running (or REPEAT is waiting to start the next account): the panel is hidden, only the STOP button shows. */
    private boolean isRunning() { return playing || nextPending; }

    /** Idle: normal panel (or the round handle when folded). Running: panel hidden, just a small STOP button, so the automation can work
     *  on the screen undisturbed and the user can still stop it at any moment. */
    private void applyMode() {
        if (root == null || stopChip == null || counterBox == null) return;
        trackMissionTimer();
        final boolean run = isRunning();
        if (wasRunning && !run) collapsed = false;                 // job over: the full panel comes back
        wasRunning = run;
        final boolean panel = !run && !collapsed;
        counterBox.setVisibility(panel ? View.VISIBLE : View.GONE);
        gridBox.setVisibility(panel ? View.VISIBLE : View.GONE);
        handleView.setVisibility(!run && collapsed ? View.VISIBLE : View.GONE);
        stopChip.setVisibility(View.GONE);                         // the running-STOP is the separate fast window
        root.setVisibility(run ? View.GONE : View.VISIBLE);
        showFastStop(run);
        rootBg.setCornerRadius(dp(run ? 22 : collapsed ? 24 : 20));
        if (panel) root.setPadding(dp(8), dp(6), dp(6), dp(6));
        else root.setPadding(dp(4), dp(4), dp(4), dp(4));
        root.post(root::clampAndApply);
    }

    private void updatePlayState() {
        persistRun();
        applyMode();
        if (playBtn == null) return;
        playBtn.setText(playing && !readyMode ? "RUNNING" : "PLAY");
        playBtn.setAlpha(playing && !readyMode ? 0.6f : 1f);
        stopBtn.setAlpha(playing ? 1f : 0.45f);
        if (appBtn != null) { appBtn.setText("APP: " + cloneApp()); appBtn.setAlpha(playing ? 0.45f : 1f); }
        if (readyBtn != null) {
            readyBtn.setText(playing && readyMode ? "RUNNING" : "READY");
            readyBtn.setAlpha(playing && readyMode ? 0.6f : 1f);
            readyStopBtn.setAlpha(playing ? 1f : 0.45f);
        }
    }

    /** Finds the launcher app labelled "Multiple App" and opens it. */
    private void findAndOpen() {
        if (!playing) return;
        main.removeCallbacks(watchdog);
        if (repeatOn) main.postDelayed(watchdog, WATCHDOG_MS);
        Intent launch = findAppLauncher();
        if (launch != null) {
            try {
                startActivity(launch);
                Toast.makeText(this, "Opening " + target(), Toast.LENGTH_SHORT).show();
                startVerified(launch, launch.getComponent() == null ? null : launch.getComponent().getPackageName(), 0);
                return;
            } catch (Exception ignored) { }
        }
        // Not in the launcher list: go Home and tap the "Multiple App" icon on screen via Accessibility.
        EmailAccessibilityService s = EmailAccessibilityService.instance;
        if (s != null) {
            Toast.makeText(this, "Searching home screen for " + target() + "…", Toast.LENGTH_SHORT).show();
            s.openAppByLabel(target(), ok -> main.post(() -> {
                if (ok) { startClone(null); return; }
                Toast.makeText(this, target() + " not found", Toast.LENGTH_LONG).show();
                playing = false;
                updatePlayState();
            }));
        } else {
            Toast.makeText(this, target() + " not found. Turn on Email Pool in Accessibility to search the screen.",
                    Toast.LENGTH_LONG).show();
            playing = false;
            updatePlayState();
        }
    }

    /** Android may silently refuse to open an app from the background (typical with REPEAT: the tool only sees Home, nothing opens and the
     *  clone loop waits for Multiple App forever). So: wait up to 3 s for the app to really be in front (the launch is repeated once);
     *  if it still is not, go Home and tap its icon through Accessibility. Only then the clone step starts. */
    private void startVerified(final Intent launch, final String pkg, final int n) {
        if (!playing) return;
        final EmailAccessibilityService s = EmailAccessibilityService.instance;
        if (s == null || pkg == null || pkg.equals(s.frontPkg())) { startClone(pkg); return; }
        if (n < 112) {                                          // up to 9 s (v3.18: looked at every 80 ms, was 500 ms): a cold start of a clone app with many clones is slow - pressing Home
            if (n == 31 || n == 69) { try { startActivity(launch); } catch (Exception ignored) { } }   // after 2.5 s / 5.5 s: launch again (while it is still starting, Home would throw it out)
            main.postDelayed(() -> startVerified(launch, pkg, n + 1), 80);
            return;
        }
        Toast.makeText(this, target() + " did not open by itself - tapping its icon", Toast.LENGTH_SHORT).show();
        s.openAppByLabel(target(), ok -> main.post(() -> {
            if (!playing) return;
            waitFront(pkg, 0, stopSeq);                         // a tap is not proof: check that the app really came to the front
        }));
    }

    private int openTries;
    private static final int MAX_OPEN_TRIES = 3;

    /** After the icon tap: wait up to 5 s for the app to be in front. Still not there -> the whole open (launch + wait + icon) runs again,
     *  up to MAX_OPEN_TRIES times. After that the clone step starts anyway; it re-launches the app by itself while it is not in front. */
    private void waitFront(final String pkg, final int n, final int seq) {
        if (!playing || seq != stopSeq) return;
        final EmailAccessibilityService s = EmailAccessibilityService.instance;
        if (s == null || pkg.equals(s.frontPkg())) { startClone(pkg); return; }
        if (n < 62) { main.postDelayed(() -> waitFront(pkg, n + 1, seq), 80); return; }   // v3.18: 5 s in 80 ms steps (was 500 ms steps)
        if (openTries < MAX_OPEN_TRIES) {
            openTries++;
            Toast.makeText(this, target() + " did not open - trying again (" + openTries + "/" + MAX_OPEN_TRIES + ")", Toast.LENGTH_SHORT).show();
            main.postDelayed(() -> { if (playing && seq == stopSeq) findAndOpen(); }, 1500);
            return;
        }
        Toast.makeText(this, target() + " still not open - the clone step keeps re-opening it", Toast.LENGTH_LONG).show();
        startClone(pkg);
    }

    /** What happens when the clone / open step ends (also used by RESUME). */
    private EmailAccessibilityService.Done cloneCallback() {
        return ok -> main.post(() -> {
            if (!ok && EmailAccessibilityService.instance != null && (EmailAccessibilityService.instance.pastLogin || EmailAccessibilityService.instance.progressScreenVisible())) {
                updatePlayState();                               // timed out, but the sign-in screens are clearly moving: keep running, never close the app
                return;
            }
            if (!ok) {
                final EmailAccessibilityService a2 = EmailAccessibilityService.instance;
                if (a2 != null && playing && autoOn && cloneRetries < MAX_CLONE_RETRIES && (readyMode || QueueStore.get(this).peek() != null)) {
                    cloneRetries++;                                // do not just stop: close the app (chosen Close method) and try the same account again
                    Toast.makeText(this, "Attempt failed - closing the app and trying again (" + cloneRetries + "/" + MAX_CLONE_RETRIES + ")", Toast.LENGTH_LONG).show();
                    reopenSame = a2.lastCloneNo > 0;
                    a2.beginReset();
                    findTries = 0;
                    updatePlayState();
                    a2.closeAppViaRecents(r -> main.post(() -> { if (playing && autoOn) findAndOpen(); }));
                    return;
                }
                playing = false; autoOn = false;
                if (repeatOn && !nextPending) {                  // failed attempt with REPEAT on: do not stay stopped, start a fresh account
                    nextPending = true; persistRun();
                    Toast.makeText(this, "Attempt failed - retrying in " + Cfg.i("repeat_s") + " s (STOP to cancel)", Toast.LENGTH_LONG).show();
                    main.postDelayed(nextCycle, Cfg.i("repeat_s") * 1000L);
                    scheduleRepeatHeal();
                }
            }
            updatePlayState();
        });
    }

    /** Inside Multiple App: clone the target app (Mako / Tigo / Niko) and open the new clone. Inside Clone Master: open the existing clone (no cloning). */
    private void startClone(String pkg) {
        openTries = 0;
        EmailAccessibilityService s = EmailAccessibilityService.instance;
        if (s == null) {
            Toast.makeText(this, "Turn on Email Pool in Accessibility to clone " + cloneApp(), Toast.LENGTH_LONG).show();
            playing = false;
            updatePlayState();
            return;
        }
        final boolean same = reopenSame; reopenSame = false;
        EmailAccessibilityService.Done cb = cloneCallback();   // ok: stays RUNNING until the mission ends, STOP or an error
        if (same) s.reopenClone(cloneApp(), pkg, cb); else s.cloneAndOpen(cloneApp(), pkg, cb);
    }

    private Intent findAppLauncher() {
        android.content.pm.PackageManager pm = getPackageManager();
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        android.content.pm.ResolveInfo best = null;
        for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
            if (getPackageName().equals(ri.activityInfo.packageName)) continue;
            String label = String.valueOf(ri.loadLabel(pm)).trim();
            if (label.equalsIgnoreCase(target())) { best = ri; break; }
            if (best == null && label.toLowerCase().contains(target().toLowerCase())) best = ri;
        }
        if (best == null) return null;
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(best.activityInfo.packageName, best.activityInfo.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
    }

    private Button clearDataBtn;
    private boolean clearArmed, clearRunning;
    private final Runnable clearDisarm = () -> { clearArmed = false; if (!clearRunning && clearDataBtn != null) clearDataBtn.setText("CLEAR APP DATA"); };

    /** 1st tap arms ("SURE? <app>"), 2nd tap within 4 s clears the data of the chosen clone app via App info > Storage > Clear data. */
    private void doClearData() {
        if (clearRunning) return;
        if (playing) { Toast.makeText(this, "Press STOP first", Toast.LENGTH_SHORT).show(); return; }
        EmailAccessibilityService a = EmailAccessibilityService.instance;
        if (a == null) { Toast.makeText(this, "Turn on Email Pool in Accessibility first", Toast.LENGTH_LONG).show(); return; }
        if (!clearArmed) {
            clearArmed = true;
            clearDataBtn.setText("SURE? clear " + target() + " data");
            main.removeCallbacks(clearDisarm); main.postDelayed(clearDisarm, 4000);
            return;
        }
        clearArmed = false; clearRunning = true; main.removeCallbacks(clearDisarm);
        clearDataBtn.setText("CLEARING...");
        a.clearAppData(ok -> main.post(() -> {
            clearRunning = false;
            clearDataBtn.setText(ok ? "DATA CLEARED" : "FAILED");
            main.postDelayed(() -> clearDataBtn.setText("CLEAR APP DATA"), 1500);
            a.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME);
        }));
    }

    private void flash(Button b, String temp, String normal) {
        b.setText(temp);
        main.postDelayed(() -> b.setText(normal), 700);
    }

    // ---------------------------------------------------------------- overlay UI

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private GradientDrawable grad(int c1, int c2, float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{c1, c2});
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private Button makeButton(String label, int c1, int c2, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(10f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setLetterSpacing(0.02f);
        b.setLineSpacing(0, 0.95f);
        b.setGravity(Gravity.CENTER);
        b.setStateListAnimator(null);
        b.setMinWidth(0); b.setMinHeight(0); b.setMinimumWidth(0); b.setMinimumHeight(0);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x66FFFFFF), grad(c1, c2, 14), null));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(64), dp(38));
        p.setMargins(dp(3), dp(3), dp(3), dp(3));
        b.setLayoutParams(p);
        return b;
    }

    private void createOverlay() {
        root = new DragLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(8), dp(6), dp(6), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2121826);
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x33FFFFFF);
        rootBg = bg;
        root.setBackground(bg);
        root.setElevation(dp(8));

        LinearLayout counter = new LinearLayout(this);       // drag handle + remaining count
        counterBox = counter;
        counter.setOrientation(LinearLayout.VERTICAL);
        counter.setGravity(Gravity.CENTER);
        counter.setMinimumWidth(dp(34));
        countView = new TextView(this);
        countView.setTextColor(0xFFFFFFFF);
        countView.setTextSize(15f);
        countView.setTypeface(Typeface.DEFAULT_BOLD);
        countView.setGravity(Gravity.CENTER);
        TextView cap = new TextView(this);
        cap.setText("LEFT");
        cap.setTextColor(0x99FFFFFF);
        cap.setTextSize(8f);
        cap.setLetterSpacing(0.08f);
        cap.setGravity(Gravity.CENTER);
        counter.addView(countView);
        counter.addView(cap);
        root.addView(counter);

        LinearLayout grid = new LinearLayout(this);
        gridBox = grid;
        grid.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        copyMailBtn = makeButton("COPY\nMAIL", 0xFF6366F1, 0xFF4F46E5, v -> doCopyMail());
        copyPassBtn = makeButton("COPY\nPASS", 0xFF8B5CF6, 0xFF7C3AED, v -> doCopyPass());
        row1.addView(copyMailBtn);
        row1.addView(copyPassBtn);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        pasteMailBtn = makeButton("PASTE\nMAIL", 0xFF0EA5A4, 0xFF0D9488, v ->
                doPaste(QueueStore.lastEmail, "Copy an email first", pasteMailBtn, "PASTED", "PASTE\nMAIL"));
        pastePassBtn = makeButton("PASTE\nPASS", 0xFF22C55E, 0xFF16A34A, v ->
                doPaste(QueueStore.lastPassword, "Copy a password first", pastePassBtn, "PASTED", "PASTE\nPASS"));
        row2.addView(pasteMailBtn);
        row2.addView(pastePassBtn);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        yesBtn = makeButton("YES", 0xFF16A34A, 0xFF15803D, v -> doDecide(true));
        noBtn = makeButton("NO", 0xFFEF4444, 0xFFDC2626, v -> doDecide(false));
        row3.addView(yesBtn);
        row3.addView(noBtn);

        LinearLayout row4 = new LinearLayout(this);
        row4.setOrientation(LinearLayout.HORIZONTAL);
        playBtn = makeButton("PLAY", 0xFF0284C7, 0xFF0369A1, v -> doPlay());
        stopBtn = makeButton("STOP", 0xFFF59E0B, 0xFFD97706, v -> doStop());
        row4.addView(playBtn);
        row4.addView(stopBtn);

        LinearLayout rowResume = new LinearLayout(this);
        rowResume.setOrientation(LinearLayout.HORIZONTAL);
        resumeBtn = makeButton("RESUME", 0xFF06B6D4, 0xFF0891B2, v -> doResume());
        LinearLayout.LayoutParams rp = (LinearLayout.LayoutParams) resumeBtn.getLayoutParams();
        rp.width = dp(134);                                   // same width as two buttons
        resumeBtn.setLayoutParams(rp);
        rowResume.addView(resumeBtn);

        // READY (no pool: uses the mail Google shows) + its own STOP, and RESUME for READY below it
        LinearLayout rowReady = new LinearLayout(this);
        rowReady.setOrientation(LinearLayout.HORIZONTAL);
        readyBtn = makeButton("READY", 0xFF10B981, 0xFF059669, v -> doReady());
        readyStopBtn = makeButton("STOP", 0xFFF59E0B, 0xFFD97706, v -> doStop());
        rowReady.addView(readyBtn);
        rowReady.addView(readyStopBtn);

        LinearLayout rowReadyResume = new LinearLayout(this);
        rowReadyResume.setOrientation(LinearLayout.HORIZONTAL);
        readyResumeBtn = makeButton("RESUME\n(READY)", 0xFF14B8A6, 0xFF0F766E, v -> doReadyResume());
        LinearLayout.LayoutParams rrp = (LinearLayout.LayoutParams) readyResumeBtn.getLayoutParams();
        rrp.width = dp(134);                                  // same width as two buttons
        readyResumeBtn.setLayoutParams(rrp);
        rowReadyResume.addView(readyResumeBtn);

        // APP: choose the app that PLAY / READY clone and open (same as Settings > Target app): Mako -> Tigo -> Niko
        LinearLayout rowApp = new LinearLayout(this);
        rowApp.setOrientation(LinearLayout.HORIZONTAL);
        appBtn = makeButton("APP: " + cloneApp(), 0xFF6366F1, 0xFF4338CA, v -> doChangeApp());
        LinearLayout.LayoutParams ap = (LinearLayout.LayoutParams) appBtn.getLayoutParams();
        ap.width = dp(134);
        appBtn.setLayoutParams(ap);
        rowApp.addView(appBtn);

        statsView = new TextView(this);
        statsView.setTextColor(0xFFFFFFFF);
        statsView.setTextSize(10f);
        statsView.setTypeface(Typeface.DEFAULT_BOLD);
        statsView.setGravity(Gravity.CENTER);
        statsView.setSingleLine(false);
        statsView.setMaxLines(2);
        statsView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statsView.setLayoutParams(new LinearLayout.LayoutParams(dp(134), LinearLayout.LayoutParams.WRAP_CONTENT));
        pendView = new TextView(this);
        pendView.setTextSize(9f);
        pendView.setGravity(Gravity.CENTER);
        pendView.setMaxLines(2);
        pendView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        pendView.setLayoutParams(new LinearLayout.LayoutParams(dp(134), LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout row5 = new LinearLayout(this);
        row5.setOrientation(LinearLayout.HORIZONTAL);
        Button motherBtn = makeButton("MOTHER\nCODE", 0xFFEC4899, 0xFFDB2777, null);
        motherBtn.setOnClickListener(v -> doPaste(Codes.mother(this).isEmpty() ? null : Codes.mother(this),
                "Save a Mother code in the app first", motherBtn, "PASTED", "MOTHER\nCODE"));
        row5.addView(motherBtn);
        repeatBtn = makeButton("REPEAT\nOFF", 0xFF64748B, 0xFF475569, v -> doRepeatToggle());
        row5.addView(repeatBtn);

        LinearLayout row6 = new LinearLayout(this);
        row6.setOrientation(LinearLayout.HORIZONTAL);
        Button hostBtn = makeButton("HOST CODE", 0xFF14B8A6, 0xFF0F766E, null);
        hostBtn.setOnClickListener(v -> doPaste(Codes.host(this).isEmpty() ? null : Codes.host(this),
                "Save a Host code in the app first", hostBtn, "PASTED", "HOST CODE"));
        LinearLayout.LayoutParams hp = (LinearLayout.LayoutParams) hostBtn.getLayoutParams();
        hp.width = dp(134);                                   // same width as two buttons
        hostBtn.setLayoutParams(hp);
        row6.addView(hostBtn);

        // Simple tap counter: every YES press adds 1 (shown on the button), CLEAR sets it back to 0. Saved on the phone.
        LinearLayout row7 = new LinearLayout(this);
        row7.setOrientation(LinearLayout.HORIZONTAL);
        countYesBtn = makeButton("YES\n" + prefs.getInt("quick_yes", 0), 0xFF84CC16, 0xFF65A30D, v -> {
            int n = prefs.getInt("quick_yes", 0) + 1;
            prefs.edit().putInt("quick_yes", n).apply();
            countYesBtn.setText("YES\n" + n);
        });
        countClearBtn = makeButton("CLEAR", 0xFFE11D48, 0xFFBE123C, v -> {
            prefs.edit().putInt("quick_yes", 0).apply();
            countYesBtn.setText("YES\n0");
        });
        row7.addView(countYesBtn);
        row7.addView(countClearBtn);

        // CLEAR DATA: wipes the data of the chosen clone app (Multiple App / Clone Master). Two taps (SURE?) so it never happens by accident.
        LinearLayout row8 = new LinearLayout(this);
        row8.setOrientation(LinearLayout.HORIZONTAL);
        clearDataBtn = makeButton("CLEAR APP DATA", 0xFF7F1D1D, 0xFF450A0A, v -> doClearData());
        LinearLayout.LayoutParams cp = (LinearLayout.LayoutParams) clearDataBtn.getLayoutParams();
        cp.width = dp(134);
        clearDataBtn.setLayoutParams(cp);
        row8.addView(clearDataBtn);

        grid.addView(statsView);
        grid.addView(row1);
        grid.addView(row2);
        grid.addView(pendView);
        grid.addView(row3);
        grid.addView(row4);
        grid.addView(rowResume);
        grid.addView(rowReady);
        grid.addView(rowReadyResume);
        grid.addView(rowApp);
        grid.addView(row5);
        grid.addView(row6);
        grid.addView(row7);
        grid.addView(row8);
        updatePlayState();
        updateRepeatState();
        root.addView(grid);

        // Small round handle shown while the tool is hidden; tap it to bring the buttons back.
        handleView = new TextView(this);
        handleView.setTextColor(0xFFFFFFFF);
        handleView.setTextSize(13f);
        handleView.setTypeface(Typeface.DEFAULT_BOLD);
        handleView.setGravity(Gravity.CENTER);
        handleView.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        handleView.setVisibility(View.GONE);
        root.addView(handleView);

        // The only thing visible while a job runs.
        stopChip = makeButton("■  STOP", 0xFFEF4444, 0xFFB91C1C, v -> doStop());
        stopChip.setTextSize(12f);
        LinearLayout.LayoutParams scp = (LinearLayout.LayoutParams) stopChip.getLayoutParams();
        scp.width = dp(78); scp.height = dp(40);
        stopChip.setLayoutParams(scp);
        stopChip.setVisibility(View.GONE);
        root.addView(stopChip);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                // NOT_FOCUSABLE keeps keyboard/input focus in the app underneath.
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,   // tap anywhere else -> hide
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = prefs.getInt("x", dp(12));
        lp.y = prefs.getInt("y", dm.heightPixels / 4);
        wm.addView(root, lp);
        applyMode();
        root.post(root::clampAndApply);
    }

    /** Slides the tool up to the top of the screen (like dragging it there) so it does not cover buttons such as
     *  Google's "I agree". Not saved, so the user's own position is untouched. Returns true if it had to move. */
    static boolean dragToTop() {
        final OverlayService s = instance;
        if (s == null || s.root == null || s.lp == null) return false;
        if (s.lp.y <= s.dp(8)) return false;
        if (s.dragOrigY < 0) s.dragOrigY = s.lp.y;                 // remember where the user had it, to put it back afterwards
        s.main.post(() -> {
            if (s.root == null) return;
            final int from = s.lp.y, steps = 8;
            for (int i = 1; i <= steps; i++) {
                final int y = from - from * i / steps;
                s.main.postDelayed(() -> {
                    if (s.root == null) return;
                    s.lp.y = y;
                    s.root.clampAndApply();
                }, i * 30L);
            }
        });
        return true;
    }

    private int dragOrigY = -1;
    private boolean closeHidden;                 // true while hideForClose(true) is active
    static boolean isHidden() { final OverlayService s = instance; return s != null && s.closeHidden; }
    private long passUntil, passSince;
    private final Runnable passRestore = new Runnable() {
        @Override public void run() {
            if (root == null || lp == null) return;
            long left = passUntil - android.os.SystemClock.uptimeMillis();
            if (left > 10) { main.postDelayed(this, left + 20); return; }
            passSince = 0;
            if (!closeHidden) {
                lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                try { if (root.isAttachedToWindow()) wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
            }
        }
    };

    /** Makes the tool touch-through (still visible) for {@code ms} ms, so the automation's gestures reach the app under it. Returns true when it already was
     *  touch-through (and the flag has had time to take effect), false when it was just switched on (the caller waits ~100 ms before its gesture). */
    static boolean passThrough(final long ms) {
        final OverlayService s = instance;
        if (s == null) return true;
        if (s.fastAttached && s.stopH != null) return s.fastPassThrough(ms);
        final long now = android.os.SystemClock.uptimeMillis();
        final boolean ready = s.passSince != 0 && now - s.passSince > 100 && s.passUntil > now;
        s.main.post(() -> {
            if (s.root == null || s.lp == null) return;
            long t = android.os.SystemClock.uptimeMillis();
            s.passUntil = Math.max(s.passUntil, t + ms);
            if (s.passSince == 0) s.passSince = t;
            if ((s.lp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0) {
                s.lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                try { if (s.root.isAttachedToWindow()) s.wm.updateViewLayout(s.root, s.lp); } catch (Exception ignored) { }
            }
            s.main.removeCallbacks(s.passRestore);
            s.main.postDelayed(s.passRestore, s.passUntil - t + 20);
        });
        if (!ready && s.passSince == 0) s.passSince = now;      // so a continuing gesture right after can tell the flag is on
        return ready;
    }
    private final Runnable hideRestore = () -> hideForClose(false);

    /** After the "I agree" step: slide the tool back to the spot it was moved from. */
    static void restoreAfterDrag() {
        final OverlayService s = instance;
        if (s == null || s.root == null || s.lp == null || s.dragOrigY < 0) return;
        final int to = s.dragOrigY; s.dragOrigY = -1;
        s.main.post(() -> {
            if (s.root == null) return;
            final int from = s.lp.y, steps = 8;
            for (int i = 1; i <= steps; i++) {
                final int y = from + (to - from) * i / steps;
                s.main.postDelayed(() -> { if (s.root != null) { s.lp.y = y; s.root.clampAndApply(); } }, i * 30L);
            }
        });
    }

    /** While the automation works in Recents / App info (Force stop) the tool is invisible and touch-through: its gestures can no longer
     *  grab and drag the tool (that moved it to the side and also stopped the card swipe), and it never covers the buttons. Its position is NOT changed. */
    static void hideForClose(final boolean hide) {
        final OverlayService s = instance;
        if (s == null) return;
        s.main.post(() -> {
            if (s.root == null || s.lp == null) return;
            s.main.removeCallbacks(s.hideRestore);
            s.closeHidden = hide;
            if (hide) {
                return;      // the tool (STOP) stays visible and touchable; gestures that would hit it pass through it (see EmailAccessibilityService.dispatchG)
            } else {
                s.lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                s.lp.alpha = 1f;
            }
            try { if (s.root.isAttachedToWindow()) s.wm.updateViewLayout(s.root, s.lp); } catch (Exception ignored) { }
        });
    }

    /** Hide = shrink to a small round handle; show = full 4-button panel. */
    private void setCollapsed(boolean c) {
        if (root == null || collapsed == c) return;
        collapsed = c;
        applyMode();
    }

    /** Pill-shaped container that can be dragged from anywhere without breaking button taps. */
    private class DragLayout extends LinearLayout {
        private float downX, downY;
        private int startX, startY;
        private boolean dragging;
        private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();

        DragLayout(Context c) { super(c); }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX(); downY = e.getRawY(); startX = lp.x; startY = lp.y; dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging && (Math.abs(e.getRawX() - downX) > slop || Math.abs(e.getRawY() - downY) > slop)) {
                        dragging = true;
                        return true;
                    }
                    break;
                default: break;
            }
            return dragging;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_OUTSIDE:           // touch landed anywhere outside the tool
                    if (!autoOn && !isRunning()) setCollapsed(true);        // while PLAY runs, the automation's own taps must not fold the tool away
                    return true;
                case MotionEvent.ACTION_DOWN: return true;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging && (Math.abs(e.getRawX() - downX) > slop || Math.abs(e.getRawY() - downY) > slop)) dragging = true;
                    if (dragging) {
                        lp.x = startX + (int) (e.getRawX() - downX);
                        lp.y = startY + (int) (e.getRawY() - downY);
                        clampAndApply();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging) prefs.edit().putInt("x", lp.x).putInt("y", lp.y).apply();
                    else if (collapsed && !isRunning() && e.getActionMasked() == MotionEvent.ACTION_UP) setCollapsed(false);
                    dragging = false;
                    return true;
                default: return true;
            }
        }

        void clampAndApply() {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            lp.x = Math.max(0, Math.min(lp.x, dm.widthPixels - Math.max(getWidth(), 1)));
            lp.y = Math.max(0, Math.min(lp.y, dm.heightPixels - Math.max(getHeight(), 1)));
            if (isAttachedToWindow()) wm.updateViewLayout(this, lp);
        }
    }
}
