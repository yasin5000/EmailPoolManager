package com.emailpool.manager;

import android.accessibilityservice.AccessibilityService;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Lets the floating PASTE buttons insert text into whichever editable field has input focus
 * in another app. Android offers no other way to do this.
 */
public class EmailAccessibilityService extends AccessibilityService {
    public static final int OK = 0, NO_FIELD = 1, FAILED = 2;
    static volatile EmailAccessibilityService instance;

    private AccessibilityNodeInfo lastEditable;
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    private int findToken;

    interface Done { void run(boolean ok); }

    void cancelFind() { findToken++; }

    /** Goes to the home screen, then looks for an icon/label with this text and taps it. */
    void openAppByLabel(final String label, final Done done) {
        final int token = ++findToken;
        performGlobalAction(GLOBAL_ACTION_HOME);
        final int[] tries = {0};
        h.postDelayed(new Runnable() {
            @Override public void run() {
                if (token != findToken) return;
                if (tapLabel(label)) { done.run(true); return; }
                if (++tries[0] >= 8) { done.run(false); return; }
                h.postDelayed(this, 600);
            }
        }, 900);
    }

    private boolean tapLabel(String label) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        java.util.List<AccessibilityNodeInfo> hits = root.findAccessibilityNodeInfosByText(label);
        for (AccessibilityNodeInfo n : hits) {
            CharSequence t = n.getText(), d = n.getContentDescription();
            boolean match = (t != null && t.toString().trim().equalsIgnoreCase(label))
                    || (d != null && d.toString().trim().equalsIgnoreCase(label));
            if (!match) continue;
            AccessibilityNodeInfo x = n;
            while (x != null && !x.isClickable()) x = x.getParent();
            if (x != null && x.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        }
        return false;
    }



    // ------------------------------------------------------------------ clone "Mako" in Multiple App

    private int step, tries, plusTaps;
    private long deadlineAt, signinBy;
    private static final long SIGNIN_WAIT_MS = 8_000;   // how long to wait for the sign-in screen after tapping Google
    private java.util.List<android.graphics.Rect> beforeRects = new java.util.ArrayList<>(), lastRects;

    private void toast(String m) { h.post(() -> android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_SHORT).show()); }

    private void walk(AccessibilityNodeInfo n, java.util.List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 40) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), out, depth + 1);
    }

    private java.util.List<AccessibilityNodeInfo> allNodes() {
        java.util.List<AccessibilityNodeInfo> l = new java.util.ArrayList<>();
        walk(getRootInActiveWindow(), l, 0);
        return l;
    }

    private static boolean isField(AccessibilityNodeInfo n) {
        return n.isEditable() || String.valueOf(n.getClassName()).contains("EditText");
    }

    private static String norm(CharSequence c) {
        if (c == null) return "";
        return c.toString().replace('\u00a0', ' ').replace('\u200b', ' ').replace('\u2019', '\'')
                .replaceAll("\\s+", " ").trim().toLowerCase();
    }

    private static boolean labelIs(AccessibilityNodeInfo n, String label, boolean exact) {
        String l = norm(label);
        for (CharSequence c : new CharSequence[]{n.getText(), n.getContentDescription()}) {
            String t = norm(c);
            if (t.isEmpty()) continue;
            if (exact ? t.equals(l) : t.contains(l)) return true;
        }
        return false;
    }

    /** Non-field nodes whose label matches. */
    private java.util.List<AccessibilityNodeInfo> byLabel(java.util.List<AccessibilityNodeInfo> all, String label, boolean exact) {
        java.util.List<AccessibilityNodeInfo> r = new java.util.ArrayList<>();
        for (AccessibilityNodeInfo n : all) if (!isField(n) && labelIs(n, label, exact)) r.add(n);
        return r;
    }

    /** The blue bottom button: "Clone Apps" before ticking, "Clone (1)" / "Clone (2)"… after. */
    private java.util.List<AccessibilityNodeInfo> cloneButtons(java.util.List<AccessibilityNodeInfo> all) {
        java.util.List<AccessibilityNodeInfo> r = new java.util.ArrayList<>();
        for (AccessibilityNodeInfo n : all) {
            if (isField(n)) continue;
            for (CharSequence c : new CharSequence[]{n.getText(), n.getContentDescription()}) {
                if (c != null && c.toString().trim().toLowerCase().matches("clone( apps| ?\\(\\d+\\))")) { r.add(n); break; }
            }
        }
        return r;
    }

    private void tapAt(float x, float y) {
        android.graphics.Path path = new android.graphics.Path();
        path.moveTo(x, y);
        dispatchGesture(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                new android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 70)).build(), null, null);
    }

    private void clickNode(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo x = n;
        while (x != null && !x.isClickable()) x = x.getParent();
        if (x != null && x.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
        android.graphics.Rect r = new android.graphics.Rect();
        n.getBoundsInScreen(r);
        tapAt(r.centerX(), r.centerY());
    }

    private static boolean hasLabelInside(AccessibilityNodeInfo n, int depth) {
        if (n == null || depth > 6) return false;
        CharSequence a = n.getText(), d = n.getContentDescription();
        if ((a != null && a.toString().trim().length() > 0) || (d != null && d.toString().trim().length() > 0
                && !d.toString().toLowerCase().contains("add") && !d.toString().contains("+"))) return true;
        for (int i = 0; i < n.getChildCount(); i++) if (hasLabelInside(n.getChild(i), depth + 1)) return true;
        return false;
    }

    /** The round "+" button at the bottom centre of Multiple App's main screen. Clone cards also sit down there,
     *  so only a small, roughly square, label-less clickable counts; the one nearest the horizontal centre wins. */
    private void tapPlus(java.util.List<AccessibilityNodeInfo> all) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        android.graphics.Rect r = new android.graphics.Rect();
        AccessibilityNodeInfo best = null;
        float bestDist = Float.MAX_VALUE;
        for (AccessibilityNodeInfo n : all) {
            if (!n.isClickable() || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (r.centerY() < dm.heightPixels * 0.70f || r.width() <= 0 || r.height() <= 0) continue;
            if (r.width() > dm.widthPixels * 0.25f || r.height() > dm.widthPixels * 0.25f) continue;
            if (Math.abs(r.width() - r.height()) > r.width() * 0.35f) continue;           // roughly round / square
            if (hasLabelInside(n, 0)) continue;                                            // clone cards carry a name
            float dist = Math.abs(r.centerX() - dm.widthPixels / 2f);
            if (dist > dm.widthPixels * 0.25f) continue;
            if (dist < bestDist) { bestDist = dist; best = n; }
        }
        if (best != null && best.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
        if (best != null) { best.getBoundsInScreen(r); tapAt(r.centerX(), r.centerY()); return; }
        tapAt(dm.widthPixels / 2f, dm.heightPixels * 0.886f);   // fallback: where the + sits on screen
    }

    /** Clone icons in the main list: matching labels that sit inside a clickable card (not the section header). */
    private java.util.List<AccessibilityNodeInfo> cloneItems(java.util.List<AccessibilityNodeInfo> all, String label) {
        java.util.List<AccessibilityNodeInfo> r = new java.util.ArrayList<>();
        for (AccessibilityNodeInfo n : byLabel(all, label, false)) {
            AccessibilityNodeInfo x = n;
            while (x != null && !x.isClickable()) x = x.getParent();
            if (x == null) continue;
            android.graphics.Rect a = new android.graphics.Rect(), b = new android.graphics.Rect();
            x.getBoundsInScreen(a);
            boolean dup = false;
            for (AccessibilityNodeInfo y : r) { y.getBoundsInScreen(b); if (a.equals(b)) { dup = true; break; } }
            if (!dup) r.add(x);                                  // "Mako" + "2" in one card -> one entry
        }
        return r;
    }

    private java.util.List<android.graphics.Rect> rectsOf(java.util.List<AccessibilityNodeInfo> l) {
        java.util.List<android.graphics.Rect> out = new java.util.ArrayList<>();
        for (AccessibilityNodeInfo n : l) { android.graphics.Rect r = new android.graphics.Rect(); n.getBoundsInScreen(r); out.add(r); }
        return out;
    }

    /**
     * In Multiple App: tap +, search the app, tick it, press "Clone Apps", then open the NEW clone
     * (the "Mako" entry that was not on the list before). Existing clones are never reused.
     */
    void cloneAndOpen(final String label, final String pkg, final Done done) {
        final int token = ++findToken;
        step = 0; tries = 0; plusTaps = 0; beforeRects = new java.util.ArrayList<>(); lastRects = null;
        deadlineAt = android.os.SystemClock.uptimeMillis() + 75_000;
        h.postDelayed(new Runnable() {
            @Override public void run() {
                if (token != findToken) return;
                if (android.os.SystemClock.uptimeMillis() > deadlineAt) { toast("Timed out at step " + step); done.run(false); return; }
                try { if (poll(label, pkg, done)) return; } catch (Exception e) { toast("Error: " + e.getMessage()); }
                h.postDelayed(this, 600);
            }
        }, 2500);
    }

    /** Takes the next email from the pool and types it into the "Work email" field. The pair stays in the pool
     *  (COPY PASS removes it later, as usual); lastEmail is set so PASTE MAIL also works. */
    private void fillEmail(java.util.List<AccessibilityNodeInfo> all, final Done done) {
        QueueStore.Pair p = OverlayService.stock(this);                         // the tool's own stock: the SAME pair on every retry
        if (p == null) { toast("Queue is empty - no email to paste"); done.run(false); return; }
        final String email = p.email;
        QueueStore.lastEmail = email;
        try {
            ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                    .setPrimaryClip(android.content.ClipData.newPlainText("email", email));
        } catch (Exception ignored) { }
        AccessibilityNodeInfo f = null;
        for (AccessibilityNodeInfo n : all) if (isField(n)) { f = n; break; }
        if (f == null) { toast("Email field not found"); done.run(false); return; }
        final AccessibilityNodeInfo field = f;
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        h.postDelayed(() -> {
            Bundle a = new Bundle();
            a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, email);
            boolean ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a)
                    || field.performAction(AccessibilityNodeInfo.ACTION_PASTE);
            toast(ok ? "Email pasted" : "Could not paste the email");
            done.run(ok);
        }, 400);
    }

    private void startSigninWait() {
        tries = 0; step = 6;
        signinBy = android.os.SystemClock.uptimeMillis() + SIGNIN_WAIT_MS;
        deadlineAt = signinBy + 2000;
    }

    /** One polling tick. Returns true when the whole flow is finished. */
    private boolean poll(String label, String pkg, Done done) {
        if (step == 6 && android.os.SystemClock.uptimeMillis() > signinBy) {
            toast("Sign-in screen did not appear within " + (SIGNIN_WAIT_MS / 1000) + " s");
            done.run(false);
            return true;
        }
        java.util.List<AccessibilityNodeInfo> all = allNodes();
        if (all.size() < 3) return false;
        AccessibilityNodeInfo rt = all.get(0);
        String cur = String.valueOf(rt.getPackageName());
        if (cur.equals(getPackageName())) return false;
        if (step < 5 && pkg != null && !cur.equals(pkg)) return false;     // wait until Multiple App is in front
        boolean onSearch = !cloneButtons(all).isEmpty();
        switch (step) {
            case 0:                                             // main screen: remember existing clones, press +
                if (onSearch) { step = 1; return false; }
                java.util.List<android.graphics.Rect> cur0 = rectsOf(cloneItems(all, label));
                if (!cur0.equals(lastRects)) { lastRects = cur0; return false; }   // wait until the list stops changing
                beforeRects = cur0;
                tapPlus(all);
                plusTaps++; tries = 0; step = 1;
                return false;
            case 1:                                             // wait for the add-apps screen, type the name
                if (!onSearch) {
                    if (++tries > 5) { tries = 0; if (plusTaps >= 3) { toast("Could not open the + screen"); done.run(false); return true; } step = 0; }
                    return false;
                }
                for (AccessibilityNodeInfo n : all) if (isField(n)) {
                    Bundle a = new Bundle();
                    a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, label.toLowerCase());
                    n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a);
                    break;
                }
                tries = 0; step = 2;
                return false;
            case 2: {                                           // tick the app in the filtered list
                java.util.List<AccessibilityNodeInfo> hit = byLabel(all, label, true);
                if (hit.isEmpty()) { if (++tries > 10) { toast(label + " not found in the list"); done.run(false); return true; } return false; }
                clickNode(hit.get(0));
                tries = 0; step = 3;
                return false;
            }
            case 3: {                                           // press Clone Apps
                java.util.List<AccessibilityNodeInfo> b = cloneButtons(all);
                if (b.isEmpty()) return false;
                clickNode(b.get(0));
                tries = 0; step = 4;
                return false;
            }
            case 4: {                                           // wait for the new clone, open it
                if (onSearch) { if (++tries == 8) step = 3; return false; }   // button press missed: press again
                java.util.List<AccessibilityNodeInfo> now = cloneItems(all, label);
                if (now.size() <= beforeRects.size()) return false;
                int pick = -1;
                android.graphics.Rect best = null, r = new android.graphics.Rect();
                for (int i = 0; i < now.size(); i++) {           // newest = last in reading order among the unseen ones
                    now.get(i).getBoundsInScreen(r);
                    if (beforeRects.contains(r)) continue;
                    if (best == null || r.top > best.top + 10 || (Math.abs(r.top - best.top) <= 10 && r.left > best.left)) {
                        best = new android.graphics.Rect(r); pick = i;
                    }
                }
                if (pick < 0) pick = now.size() - 1;
                clickNode(now.get(pick));
                toast("Opened new " + label + " clone");
                deadlineAt = android.os.SystemClock.uptimeMillis() + 45_000;
                tries = 0; step = 5;
                return false;
            }
            case 5: {                                           // Mako login screen: press "Google"
                java.util.List<AccessibilityNodeInfo> g = byLabel(all, "Google", true);
                if (!g.isEmpty()) { clickNode(g.get(0)); toast("Tapped Google"); startSigninWait(); return false; }
                if (++tries >= 15 && byLabel(all, "Multiple", false).isEmpty()) {   // screen exposes no text: tap where the button is
                    android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                    tapAt(dm.widthPixels / 2f, dm.heightPixels * 0.70f);
                    toast("Tapped Google (by position)");
                    startSigninWait();
                }
                return false;
            }
            case 6: {                                           // "Checking info…" -> wait for the work-account sign-in screen
                if (!byLabel(all, "Sign in with your work account", false).isEmpty()
                        || !byLabel(all, "Work email", false).isEmpty()) {
                    fillEmail(all, done);
                    return true;
                }
                return false;
            }
            default: return false;
        }
    }

    // ------------------------------------------------------------------ Gender screen: pick Male, press Continue

    private long lastGenderCheck, lastGenderDone, lastAgreeDone, lastServicesTap, lastRewardTap;
    private boolean genderBusy;

    private long lastGenderTap;
    private int servicesTry, genderTry;

    /** Floating tool running: handles Google terms, Google services, reward popup and Mako's Gender screen. */
    private void maybeHandleGender() {
        if (!OverlayService.running) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastGenderCheck < 400) return;                                  // throttle
        lastGenderCheck = now;
        if (resetBusy) return;                                                    // deleting the clone / restarting: nothing else runs
        if (handleGoogleError(now)) return;                                       // "Something went wrong": delete clone, start again
        handleFinish(now);                                                        // sign-in done -> pair leaves the pool
        handleStuck(now);                                                         // "Getting account info" stuck: Back + retry
        handleSignIn();                                                           // Google Sign in: COPY MAIL once
        if (handleAgree(now)) return;                                             // Google "Welcome" terms: I agree
        if (handleServices(now)) return;                                          // Google services: MORE -> ACCEPT
        if (handleReward(now)) return;                                            // Newbie Reward popup
        handleGender(now);                                                        // Gender: Male -> Continue
    }

    private boolean sawPass;
    private long clearSince;

    /** The pair stays in the tool's stock until Google's sign-in is really finished: the password screen was shown and then
     *  went away for good (a later screen such as I agree / Google services / Gender appeared, or 6 s with no sign-in screen). */
    private void handleFinish(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3) return;
        boolean pass = !byLabel(all, "Show password", false).isEmpty() && !byLabel(all, "Forgot password", false).isEmpty();
        if (pass) { sawPass = true; clearSince = 0; return; }
        if (!sawPass) return;
        boolean busy = (!byLabel(all, "Forgot email", false).isEmpty() && !byLabel(all, "Create account", false).isEmpty())
                || !byLabel(all, "Getting account info", false).isEmpty()
                || googleErrorVisible(all);                                       // error screen is NOT a finished sign-in
        if (busy) { clearSince = 0; return; }
        boolean next = !byLabel(all, "I agree", true).isEmpty() || !byLabel(all, "Google services", false).isEmpty()
                || !byLabel(all, "Newbie Reward", false).isEmpty() || !byLabel(all, "Start Random Call", false).isEmpty()
                || (!byLabel(all, "Male", true).isEmpty() && !byLabel(all, "Female", true).isEmpty());
        if (clearSince == 0) clearSince = now;
        if (next || now - clearSince > 6000) {
            sawPass = false; clearSince = 0; errBacks = 0; errRestarts = 0;     // a sign-in worked: the error-retry budget is full again
            OverlayService.finishStock();
            toast("Sign-in done - pair removed from the pool");
        }
    }

    // ------------------------------------------------------------------ Google "Something went wrong": Back + retry, then close app + new clone

    private static final int MAX_BACK_RETRIES = 3;               // Back + same mail/pass, this many times
    private static final int MAX_APP_RESTARTS = 3;               // then: close app (Recents) + Multiple App + new clone, this many times in a row

    private volatile boolean resetBusy;
    private long errSince, lastErrAct, lastErrSeen;
    private int errBacks, errRestarts;

    /** "Something went wrong - There was a problem communicating with Google servers - Try again later." */
    private boolean googleErrorVisible(java.util.List<AccessibilityNodeInfo> all) {
        return !byLabel(all, "communicating with Google servers", false).isEmpty()
                || (!byLabel(all, "Something went wrong", false).isEmpty() && !byLabel(all, "Try again later", false).isEmpty());
    }

    /** Error screen on for 1.5 s. The pair stays in the tool's stock the whole time.
     *  1-3: press Back, the sign-in screens are filled again with the SAME mail/pass.
     *  After that: close the app from Recents, open Multiple App, make a NEW clone and sign in again with the same pair. */
    private boolean handleGoogleError(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 2) return false;
        if (!googleErrorVisible(all)) {
            errSince = 0;
            if (lastErrSeen != 0 && now - lastErrSeen > 90_000) { errBacks = 0; lastErrSeen = 0; }   // it moved on: fresh budget
            return false;
        }
        lastErrSeen = now;
        if (errSince == 0) errSince = now;
        if (now - errSince < 1500) return true;                                   // could be a flash while loading
        if (now - lastErrAct < 8000) return true;                                 // give the last action time to work
        lastErrAct = now;
        errSince = 0;
        sawPass = false; clearSince = 0; passShown = false; signinShown = false;  // not finished: refill from the stock
        stuckSince = 0; stuckSeen = 0; stuckRetries = 0;
        if (errBacks < MAX_BACK_RETRIES) {
            errBacks++;
            performGlobalAction(GLOBAL_ACTION_BACK);
            toast("Google error - Back, same mail/pass again (" + errBacks + "/" + MAX_BACK_RETRIES + ")");
            return true;
        }
        if (errRestarts >= MAX_APP_RESTARTS) {
            toast("Google error again after " + MAX_APP_RESTARTS + " app restarts - stopped. Check the internet, then press PLAY.");
            return true;
        }
        errRestarts++;
        errBacks = 0;
        resetBusy = true;
        toast("Still failing - closing the app, new clone (" + errRestarts + "/" + MAX_APP_RESTARTS + ")");
        OverlayService.onGoogleError();
        return true;
    }

    /** Called by OverlayService when it could not start the restart (so the other handlers may run again). */
    void errorResetFinished() { resetBusy = false; }

    /** Opens Recents, swipes the current app's card away (that is what "minimize and remove" does), goes Home. */
    void closeAppViaRecents(final Done done) {
        final int token = ++findToken;
        performGlobalAction(GLOBAL_ACTION_RECENTS);
        h.postDelayed(() -> {
            if (token != findToken) { resetBusy = false; return; }                // STOP pressed
            final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.60f);
            p.lineTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.10f);
            final Runnable home = () -> {
                performGlobalAction(GLOBAL_ACTION_HOME);
                h.postDelayed(() -> { resetBusy = false; if (token == findToken) done.run(true); }, 1200);
            };
            boolean ok = dispatchGesture(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                    new android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, 220)).build(),
                    new GestureResultCallback() {
                        @Override public void onCompleted(android.accessibilityservice.GestureDescription d) { h.postDelayed(home, 700); }
                        @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { h.postDelayed(home, 700); }
                    }, null);
            if (!ok) home.run();
        }, 1500);
    }

    private long stuckSince, stuckSeen;
    private int stuckRetries;

    /** "Getting account info…" can hang. After 20 s press Back (the password screen returns and is filled again with the
     *  SAME pair); at most 3 retries per hang, then it stops and shows a toast. */
    private void handleStuck(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 2) return;
        boolean on = !byLabel(all, "Getting account info", false).isEmpty();
        if (!on) {
            stuckSince = 0;
            if (stuckSeen != 0 && now - stuckSeen > 60_000) { stuckRetries = 0; stuckSeen = 0; }   // moved on for good
            return;
        }
        stuckSeen = now;
        if (stuckSince == 0) { stuckSince = now; return; }
        if (now - stuckSince < 20_000) return;
        stuckSince = now;
        if (stuckRetries >= 3) { toast("Still stuck on 'Getting account info' after 3 retries - check the internet"); return; }
        stuckRetries++;
        sawPass = false;                                   // not finished: the pair stays in the tool's stock
        performGlobalAction(GLOBAL_ACTION_BACK);
        toast("Stuck loading - Back and retry (" + stuckRetries + "/3)");
    }

    private boolean signinShown, passShown;

    /** Taps the "Email or phone" box so it has input focus (PASTE MAIL needs a focused field). */
    boolean focusEmailField() {
        try {
            for (AccessibilityNodeInfo n : allWindowNodes()) {
                if (!isField(n) || !n.isVisibleToUser()) continue;
                n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                boolean clicked = n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                if (!clicked || !n.isFocused()) {                       // web fields: a node click is not always enough -> real tap too
                    android.graphics.Rect r = new android.graphics.Rect();
                    n.getBoundsInScreen(r);
                    tapAt(r.centerX(), r.centerY());
                }
                return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    /** True when the focused / only text field on screen now contains {@code text} (i.e. the paste really landed). */
    boolean fieldHasText(String text) {
        try {
            AccessibilityNodeInfo t = findInputTarget();
            if (t == null || text == null) return false;
            t.refresh();
            String got = norm(t.getText());
            if (t.isPassword()) return got.length() == norm(text).length() && !got.contains("enter your password");
            return got.contains(norm(text));
        } catch (Exception e) { return false; }
    }

    /** Google Sign in screen still showing (Forgot email? + Create account)? */
    boolean signinVisible() {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        return !byLabel(all, "Forgot email", false).isEmpty() && !byLabel(all, "Create account", false).isEmpty();
    }

    /** Google password screen (Show password / Forgot password?) showing? */
    boolean passwordVisible() {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        return !byLabel(all, "Show password", false).isEmpty() && !byLabel(all, "Forgot password", false).isEmpty();
    }

    /** Presses the NEXT button (attempt 0: node click, 1: real tap, 2: real tap again). False if no NEXT on screen. */
    boolean tapNext(int attempt) {
        try {
            java.util.List<AccessibilityNodeInfo> nx = byLabel(allWindowNodes(), "Next", true);
            if (nx.isEmpty()) return false;
            press(nx.get(0), attempt, 0);
            return true;
        } catch (Exception e) { return false; }
    }

    /** Google "Sign in" screen (Email or phone / Forgot email? / Create account): press COPY MAIL once per appearance. */
    private void handleSignIn() {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3) return;                                               // nothing readable: keep the state
        boolean onPass = !byLabel(all, "Show password", false).isEmpty()
                && !byLabel(all, "Forgot password", false).isEmpty();
        if (!onPass) passShown = false;
        else if (!passShown) {                                                    // password screen: COPY PASS, paste, NEXT once
            passShown = true;
            OverlayService.autoCopyPass();
            toast("Password screen: COPY PASS, then PASTE");
            return;
        }
        boolean on = !byLabel(all, "Forgot email", false).isEmpty()
                && !byLabel(all, "Create account", false).isEmpty();
        if (!on) { signinShown = false; return; }                                 // screen left -> ready for the next one
        if (signinShown) return;                                                  // already clicked for this screen
        signinShown = true;
        OverlayService.autoCopyMail();
        toast("Sign-in screen: COPY MAIL, then PASTE");
    }

    /** Attempt 0: click the node (or its clickable parent); 1: real tap on its centre; 2: real tap {@code up} px above it. */
    private void press(AccessibilityNodeInfo n, int attempt, int up) {
        int m = attempt % 3;
        if (m == 0) { clickNode(n); return; }
        android.graphics.Rect r = new android.graphics.Rect();
        n.getBoundsInScreen(r);
        tapAt(r.centerX(), r.centerY() - (m == 2 ? up : 0));
    }

    /** Google services screen: press MORE (scrolls down), then ACCEPT once it appears. */
    private boolean handleServices(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3) return false;
        if (byLabel(all, "Google services", false).isEmpty()) return false;
        if (byLabel(all, "Back up device data", false).isEmpty() && byLabel(all, "Accept", false).isEmpty()) return false;
        if (now - lastServicesTap < 1200) return true;
        java.util.List<AccessibilityNodeInfo> acc = byLabel(all, "Accept", true);   // exact: the button, not the sentence
        java.util.List<AccessibilityNodeInfo> more = byLabel(all, "More", true);    // exact: not "Show more"
        AccessibilityNodeInfo t = !acc.isEmpty() ? acc.get(0) : (!more.isEmpty() ? more.get(0) : null);
        if (t == null) return true;
        lastServicesTap = now;
        press(t, servicesTry++, 0);
        toast(!acc.isEmpty() ? "Tapped ACCEPT" : "Tapped MORE");
        return true;
    }

    // ---- Mako home screen: (optional) Newbie Reward popup -> tap EMPTY area -> then ALWAYS the profile icon (bottom-right)
    private boolean rewardSeen;            // popup was shown during this visit of the home screen
    private int rewardTry, profileTries;
    private long popupGoneAt, lastProfileTap;

    /** Home screen ("Start Random Call"):
     *  - "7 Days Newbie Reward" popup shown  -> tap an EMPTY spot outside the popup until it is gone, then tap the profile icon.
     *  - no popup -> no waiting, tap NOTHING else, just the profile icon at once.
     *  The profile icon is tapped once per visit of the home screen (retried only if the home screen is still there). */
    private boolean handleReward(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3) return false;
        boolean popup = !byLabel(all, "Newbie Reward", false).isEmpty();
        boolean home = !byLabel(all, "Start Random Call", false).isEmpty();
        if (profileBusy) return true;                          // scrolling the profile page: nothing else touches the screen
        if (!popup && !home && !profileScrolled && isProfileScreen(all)) {
            startProfileScroll();                              // profile page just opened -> scroll all the way down
            return true;
        }
        if (popup) {
            rewardSeen = true; popupGoneAt = 0; profileTries = 0;
            if (now - lastRewardTap < 1500) return true;
            lastRewardTap = now;
            closeRewardPopup(all, rewardTry++);
            toast("Reward popup: tapped empty area");
            return true;
        }
        if (!home) {                                           // not on the home screen (profile page, other screens): reset
            rewardSeen = false; rewardTry = 0; profileTries = 0; popupGoneAt = 0;
            return false;
        }
        // home screen, no popup on screen right now
        profileScrolled = false;                               // a new visit of the home screen -> profile page will be scrolled again
        if (rewardSeen) {                                      // popup has just closed -> tiny pause for its close animation
            if (popupGoneAt == 0) popupGoneAt = now;
            if (now - popupGoneAt < 400) return true;
        }                                                      // no popup: NO waiting, profile is tapped at once
        if (profileTries >= 3) return true;                    // tried enough; leave the screen alone
        if (now - lastProfileTap < 1500) return true;          // give the last tap time to open the profile page
        lastProfileTap = now;
        tapProfile(all, profileTries++);
        return true;
    }

    /** Taps a blank spot OUTSIDE the popup (the dimmed area above it, level with nothing clickable). That closes the popup.
     *  Every 4th try falls back to the X button in case this popup does not close on an outside tap. */
    private void closeRewardPopup(java.util.List<AccessibilityNodeInfo> all, int attempt) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        if (attempt % 4 == 3) {                                // fallback: the X at the popup's top-right corner
            java.util.List<AccessibilityNodeInfo> title = byLabel(all, "Newbie Reward", false);
            if (!title.isEmpty()) {
                android.graphics.Rect tr = new android.graphics.Rect();
                title.get(0).getBoundsInScreen(tr);
                tapAt(tr.centerX() + dm.widthPixels * 0.33f, tr.centerY() - dm.heightPixels * 0.027f);
                return;
            }
        }
        float[] ys = {0.12f, 0.09f, 0.15f};                    // blank band between the top icons and the "Start Random Call" title
        tapAt(dm.widthPixels * 0.5f, dm.heightPixels * ys[attempt % 3]);
    }

    // ---- Profile page: scroll all the way down (once per visit)

    private boolean profileScrolled, profileBusy;
    private int pSwipes, pSame;
    private String pSig = "";

    /** Mako profile page: "Sign in & Tasks", "My Settings", "Get Tokens" ... (no home-screen label, no popup). */
    private boolean isProfileScreen(java.util.List<AccessibilityNodeInfo> all) {
        return !byLabel(all, "My Settings", false).isEmpty() || !byLabel(all, "Sign in & Tasks", false).isEmpty()
                || !byLabel(all, "Get Tokens", false).isEmpty();
    }

    /** What is on screen now (every visible text + its vertical position). Unchanged after a swipe = bottom reached. */
    private String screenSig() {
        StringBuilder sb = new StringBuilder();
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : allWindowNodes()) {
            if (!n.isVisibleToUser()) continue;
            CharSequence t = n.getText();
            if (t == null || t.toString().trim().isEmpty()) continue;
            n.getBoundsInScreen(r);
            sb.append(t).append('@').append(r.top).append(';');
        }
        return sb.toString();
    }

    private void startProfileScroll() {
        profileBusy = true; pSwipes = 0; pSame = 0;
        toast("Profile opened - scrolling down");
        h.postDelayed(() -> { pSig = screenSig(); profileSwipeStep(); }, 600);   // let the page finish loading
    }

    private void profileSwipeStep() {
        try {
            if (pSwipes++ >= 15) { finishProfileScroll(); return; }
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.78f);       // start on the vertical list (not the sideways Sign-in row)
            path.lineTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.25f);
            final Runnable check = this::profileSwipeCheck;
            boolean ok = dispatchGesture(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                    new android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 350)).build(),
                    new GestureResultCallback() {
                        @Override public void onCompleted(android.accessibilityservice.GestureDescription d) { h.postDelayed(check, 600); }
                        @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { h.postDelayed(check, 600); }
                    }, null);
            if (!ok) h.postDelayed(check, 600);
        } catch (Exception e) { finishProfileScroll(); }
    }

    private void profileSwipeCheck() {
        try {
            String sig = screenSig();
            pSame = sig.equals(pSig) ? pSame + 1 : 0;                           // same twice in a row = at the very bottom
            pSig = sig;
            if (pSame >= 2) finishProfileScroll(); else profileSwipeStep();
        } catch (Exception e) { finishProfileScroll(); }
    }

    private void finishProfileScroll() {
        profileBusy = false;
        profileScrolled = true;
        toast("Profile page: scrolled to the bottom");
    }

    /** Finds the profile tab: the RIGHT-MOST item of Mako's bottom tab bar (video / heart / chat / profile).
     *  It is found by position, never by its letter or colour, so it works for every account (T, A, M ...).
     *  The gift/offer badge (higher up) and the phone's own navigation bar (lowest strip) are ignored. */
    private AccessibilityNodeInfo findProfileTab(java.util.List<AccessibilityNodeInfo> all) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        android.graphics.Rect r = new android.graphics.Rect();
        AccessibilityNodeInfo best = null;
        int bestX = -1;
        for (AccessibilityNodeInfo n : all) {
            if (!n.isClickable() || !n.isVisibleToUser()) continue;
            if ("com.android.systemui".contentEquals(String.valueOf(n.getPackageName()))) continue;
            n.getBoundsInScreen(r);
            if (r.centerY() < dm.heightPixels * 0.85f || r.centerY() > dm.heightPixels * 0.95f) continue;   // tab bar band only
            if (r.width() <= 0 || r.width() > dm.widthPixels * 0.30f) continue;
            if (r.centerX() > bestX) { bestX = r.centerX(); best = n; }
        }
        return (best != null && bestX > dm.widthPixels * 0.70f) ? best : null;                              // must really be on the right
    }

    /** Taps the profile tab: try 1 = node click, then real taps on its centre (or the usual spot if it is not in the node tree). */
    private void tapProfile(java.util.List<AccessibilityNodeInfo> all, int attempt) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        AccessibilityNodeInfo tab = findProfileTab(all);
        if (tab != null) {
            if (attempt == 0 && tab.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { toast("Tapped profile"); return; }
            android.graphics.Rect r = new android.graphics.Rect();
            tab.getBoundsInScreen(r);
            tapAt(r.centerX(), r.centerY());
        } else {
            tapAt(dm.widthPixels * 0.87f, dm.heightPixels * 0.91f);   // where the profile icon sits
        }
        toast("Tapped profile");
    }

    /** Mako "Gender" screen: Male/Female are shown first (no Continue yet); after Male is picked Continue appears. */
    private boolean handleGender(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3) return false;
        java.util.List<AccessibilityNodeInfo> male = byLabel(all, "Male", true);     // exact: never matches "Female"
        java.util.List<AccessibilityNodeInfo> female = byLabel(all, "Female", true);
        if (male.isEmpty() || female.isEmpty()) return false;
        if (byLabel(all, "Gender", true).isEmpty() && byLabel(all, "Gender cannot be changed", false).isEmpty()) return false;
        if (now - lastGenderTap < 1500) return true;
        lastGenderTap = now;
        java.util.List<AccessibilityNodeInfo> cont = byLabel(all, "Continue", true);
        if (!cont.isEmpty()) {
            press(cont.get(0), genderTry++, 0);
            toast("Gender screen: Continue");
        } else {
            press(male.get(0), genderTry++, 110);                      // 3rd try taps the avatar above the label
            toast("Gender screen: Male selected");
        }
        return true;
    }

    /** Nodes of every app window except our own (the active-window root alone can miss the terms screen). */
    private java.util.List<AccessibilityNodeInfo> allWindowNodes() {
        java.util.List<AccessibilityNodeInfo> l = new java.util.ArrayList<>();
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || getPackageName().equals(String.valueOf(r.getPackageName()))) continue;
                walk(r, l, 0);
            }
        } catch (Exception ignored) { }
        if (l.isEmpty()) {
            AccessibilityNodeInfo r = getRootInActiveWindow();
            if (r != null && !getPackageName().equals(String.valueOf(r.getPackageName()))) walk(r, l, 0);
        }
        return l;
    }

    private long agreeBusyUntil;

    /** A small window (e.g. Mako's floating bubble) that sits on top of {@code target}; its screen rect, or null. */
    private android.graphics.Rect findBlocker(android.graphics.Rect target) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        long screenArea = (long) dm.widthPixels * dm.heightPixels;
        android.graphics.Rect wb = new android.graphics.Rect(), best = null;
        long bestArea = Long.MAX_VALUE;
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                if (w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r != null && getPackageName().equals(String.valueOf(r.getPackageName()))) continue;   // our own tool
                w.getBoundsInScreen(wb);
                if (wb.width() <= 0 || wb.height() <= 0) continue;
                if (wb.width() > dm.widthPixels * 0.6f || (long) wb.width() * wb.height() > screenArea * 0.25f) continue;   // real app windows / bars are big
                if (!android.graphics.Rect.intersects(wb, target)) continue;
                long area = (long) wb.width() * wb.height();
                if (area < bestArea) { bestArea = area; best = new android.graphics.Rect(wb); }
            }
        } catch (Exception ignored) { }
        return best;
    }

    /** Press-and-hold the blocker, then drag it straight up the screen, and run {@code after} when the drag is over. */
    private void dragAway(android.graphics.Rect b, final Runnable after) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        final float sx = b.centerX(), sy = b.centerY(), ty = dm.heightPixels * 0.18f;
        final android.graphics.Path hold = new android.graphics.Path(), move = new android.graphics.Path();
        hold.moveTo(sx, sy);
        move.moveTo(sx, sy);
        move.lineTo(sx, ty);
        final android.accessibilityservice.GestureDescription.StrokeDescription s1 =
                new android.accessibilityservice.GestureDescription.StrokeDescription(hold, 0, 600, true);   // press and hold
        boolean ok = dispatchGesture(new android.accessibilityservice.GestureDescription.Builder().addStroke(s1).build(),
                new GestureResultCallback() {
                    @Override public void onCompleted(android.accessibilityservice.GestureDescription d) {
                        android.accessibilityservice.GestureDescription.StrokeDescription s2 = s1.continueStroke(move, 0, 700, false);   // ...then drag up
                        boolean ok2 = dispatchGesture(new android.accessibilityservice.GestureDescription.Builder().addStroke(s2).build(),
                                new GestureResultCallback() {
                                    @Override public void onCompleted(android.accessibilityservice.GestureDescription d2) { h.postDelayed(after, 300); }
                                    @Override public void onCancelled(android.accessibilityservice.GestureDescription d2) { h.postDelayed(after, 300); }
                                }, null);
                        if (!ok2) after.run();
                    }
                    @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { after.run(); }
                }, null);
        if (!ok) after.run();
    }

    private void pressAgree() {
        try {
            java.util.List<AccessibilityNodeInfo> a1 = byLabel(allWindowNodes(), "I agree", true);
            if (a1.isEmpty()) return;
            clickNode(a1.get(0));
            toast("Tapped I agree");
            h.postDelayed(() -> {
                try {
                    java.util.List<AccessibilityNodeInfo> a2 = byLabel(allWindowNodes(), "I agree", true);
                    if (a2.isEmpty()) return;                              // gone: the click worked
                    android.graphics.Rect r = new android.graphics.Rect();
                    a2.get(0).getBoundsInScreen(r);
                    if (r.width() > 0) tapAt(r.centerX(), r.centerY());   // still there: real tap on the button
                } catch (Exception ignored) { }
            }, 1200);
        } catch (Exception ignored) { }
    }

    /** Google "Welcome" terms screen: slide our tool up, drag Mako's floating bubble off the button, then tap "I agree". */
    private boolean handleAgree(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 2) return false;
        java.util.List<AccessibilityNodeInfo> agree = byLabel(all, "I agree", true);
        if (agree.isEmpty()) return false;
        if (byLabel(all, "Terms of Service", false).isEmpty() && byLabel(all, "Privacy Policy", false).isEmpty()) return false;
        if (now < agreeBusyUntil) return true;
        final android.graphics.Rect ar = new android.graphics.Rect();
        agree.get(0).getBoundsInScreen(ar);
        final long wait = OverlayService.dragToTop() ? 500 : 0;
        agreeBusyUntil = now + wait + 4000;                                   // one sequence at a time; if it failed, it runs again
        h.postDelayed(() -> {
            try {
                final android.graphics.Rect blocker = findBlocker(ar);
                if (blocker == null) { pressAgree(); return; }
                toast("Dragging the floating bubble away");
                dragAway(blocker, this::pressAgree);
            } catch (Exception e) { pressAgree(); }
        }, wait);
        return true;
    }

    /** Re-checks the screen every ~0.9 s so a screen that loads late is never missed (events alone can be throttled away). */
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            try { maybeHandleGender(); } catch (Exception ignored) { }
            h.postDelayed(this, 900);
        }
    };

    @Override protected void onServiceConnected() { instance = this; h.removeCallbacks(ticker); h.post(ticker); }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        int type = e.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            maybeHandleGender();
            return;
        }
        AccessibilityNodeInfo src = e.getSource();
        if (src != null && src.isEditable() && !getPackageName().equals(String.valueOf(src.getPackageName()))) {
            lastEditable = src;   // remember the last field the user focused
        }
    }

    @Override public void onInterrupt() { }

    @Override public boolean onUnbind(android.content.Intent i) { h.removeCallbacks(ticker); instance = null; lastEditable = null; return super.onUnbind(i); }

    @Override public void onDestroy() { h.removeCallbacks(ticker); instance = null; super.onDestroy(); }

    /**
     * Pastes {@code text} into the currently focused editable field. The caller must already
     * have put {@code text} on the system clipboard so ACTION_PASTE inserts the right value;
     * if the field refuses paste, this falls back to setting the text directly.
     */
    int pasteIntoFocused(String text) {
        AccessibilityNodeInfo target = findInputTarget();
        if (target == null) return NO_FIELD;

        // SET_TEXT first: it works in Chrome/WebView pages (Google sign-in) where ACTION_PASTE often returns false.
        if (text != null) {
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return OK;
        }
        if (target.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return OK;
        return FAILED;
    }

    /** Finds the field to type into: focused input in ANY app window, then the last field the user focused,
     *  then the only visible text field on screen. (The old code only looked at the active window, which is
     *  often not the one holding the focus, so PASTE MAIL did nothing.) */
    private AccessibilityNodeInfo findInputTarget() {
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || getPackageName().equals(String.valueOf(r.getPackageName()))) continue;
                AccessibilityNodeInfo f = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (f != null && isField(f)) return f;
            }
        } catch (Exception ignored) { }
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        java.util.List<AccessibilityNodeInfo> visible = new java.util.ArrayList<>();
        for (AccessibilityNodeInfo n : all) {
            if (!isField(n) || !n.isVisibleToUser()) continue;
            if (n.isFocused()) return n;
            visible.add(n);
        }
        try {
            if (lastEditable != null && lastEditable.refresh() && lastEditable.isVisibleToUser()) return lastEditable;
        } catch (Exception ignored) { }
        return visible.size() == 1 ? visible.get(0) : null;
    }
}
