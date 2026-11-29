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

    private static boolean labelIs(AccessibilityNodeInfo n, String label, boolean exact) {
        String l = label.toLowerCase();
        for (CharSequence c : new CharSequence[]{n.getText(), n.getContentDescription()}) {
            if (c == null) continue;
            String t = c.toString().trim().toLowerCase();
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

    /** The round "+" button at the bottom centre of Multiple App's main screen. */
    private void tapPlus(java.util.List<AccessibilityNodeInfo> all) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : all) {
            if (!n.isClickable() || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (r.centerY() > dm.heightPixels * 0.75f && Math.abs(r.centerX() - dm.widthPixels / 2f) < dm.widthPixels * 0.2f
                    && r.width() < dm.widthPixels * 0.35f) { n.performAction(AccessibilityNodeInfo.ACTION_CLICK); return; }
        }
        tapAt(dm.widthPixels / 2f, dm.heightPixels * 0.89f);   // fallback: where the + sits on screen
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
        QueueStore.Pair p = QueueStore.get(this).peek();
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

    /** Floating tool running: on Google's "Welcome" terms screen tap "I agree"; on Mako's "Gender" screen tap Male, then Continue. */
    private void maybeHandleGender() {
        if (genderBusy || !OverlayService.running) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastGenderCheck < 700) return;                                  // throttle
        lastGenderCheck = now;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || getPackageName().equals(String.valueOf(root.getPackageName()))) return;
        java.util.List<AccessibilityNodeInfo> all = new java.util.ArrayList<>();
        walk(root, all, 0);
        if (all.size() < 3) return;
        // Google "Welcome" terms screen (any time it shows up): press "I agree"
        java.util.List<AccessibilityNodeInfo> agree = byLabel(all, "I agree", true);
        if (!agree.isEmpty() && !byLabel(all, "Terms of Service", false).isEmpty()) {
            if (now - lastAgreeDone >= 3000) {
                lastAgreeDone = now;
                clickNode(agree.get(0));
                toast("Tapped I agree");
            }
            return;
        }
        // Google services screen: press MORE (scrolls down), then ACCEPT once it appears
        if (!byLabel(all, "Google services", false).isEmpty()
                && (!byLabel(all, "Back up device data", false).isEmpty() || !byLabel(all, "Tap \u201cAccept\u201d", false).isEmpty()
                    || !byLabel(all, "Tap \"Accept\"", false).isEmpty())) {
            java.util.List<AccessibilityNodeInfo> acc = byLabel(all, "Accept", true);   // exact: the button, not the sentence
            java.util.List<AccessibilityNodeInfo> more = byLabel(all, "More", true);    // exact: not "Show more"
            if (now - lastServicesTap >= 1200) {
                if (!acc.isEmpty()) { lastServicesTap = now; clickNode(acc.get(0)); toast("Tapped ACCEPT"); return; }
                if (!more.isEmpty()) { lastServicesTap = now; clickNode(more.get(0)); toast("Tapped MORE"); return; }
            }
            return;
        }
        // "7 Days Newbie Reward" popup: tap an empty area to close it (nothing is claimed), then open the profile tab
        if (!byLabel(all, "Newbie Reward", false).isEmpty()) {
            if (now - lastRewardTap >= 5000) {
                lastRewardTap = now;
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                tapAt(dm.widthPixels * 0.5f, dm.heightPixels * 0.12f);     // dimmed area above the popup
                toast("Closed reward popup");
                h.postDelayed(this::openProfileTab, 1000);
            }
            return;
        }
        if (byLabel(all, "Gender cannot be changed", false).isEmpty()) return;   // not the Gender screen
        if (now - lastGenderDone < 6000) return;                                  // don't repeat right away
        java.util.List<AccessibilityNodeInfo> male = byLabel(all, "Male", true);  // exact: never matches "Female"
        if (male.isEmpty()) return;
        genderBusy = true;
        clickNode(male.get(0));
        toast("Gender screen: Male selected");
        final int[] n = {0};
        h.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    java.util.List<AccessibilityNodeInfo> a2 = allNodes();
                    java.util.List<AccessibilityNodeInfo> c = byLabel(a2, "Continue", true);
                    if (!c.isEmpty()) {
                        clickNode(c.get(0));
                    } else if (++n[0] < 6) {
                        h.postDelayed(this, 500);
                        return;
                    }
                } catch (Exception ignored) { }
                lastGenderDone = android.os.SystemClock.uptimeMillis();
                genderBusy = false;
            }
        }, 600);
    }

    /** Taps the round profile icon (bottom-right of Mako's tab bar), but only if the reward popup is gone. */
    private void openProfileTab() {
        try {
            java.util.List<AccessibilityNodeInfo> all = allNodes();
            if (!byLabel(all, "Newbie Reward", false).isEmpty()) return;      // popup still open: try again on the next event
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            android.graphics.Rect r = new android.graphics.Rect();
            for (AccessibilityNodeInfo n : all) {
                if (!n.isClickable() || !n.isVisibleToUser()) continue;
                n.getBoundsInScreen(r);
                if (r.centerY() > dm.heightPixels * 0.85f && r.centerX() > dm.widthPixels * 0.78f) {
                    if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { toast("Opened profile"); return; }
                }
            }
            tapAt(dm.widthPixels * 0.87f, dm.heightPixels * 0.91f);            // fallback: where the profile icon sits
            toast("Tapped profile");
        } catch (Exception ignored) { }
    }

    @Override protected void onServiceConnected() { instance = this; }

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

    @Override public boolean onUnbind(android.content.Intent i) { instance = null; lastEditable = null; return super.onUnbind(i); }

    @Override public void onDestroy() { instance = null; super.onDestroy(); }

    /**
     * Pastes {@code text} into the currently focused editable field. The caller must already
     * have put {@code text} on the system clipboard so ACTION_PASTE inserts the right value;
     * if the field refuses paste, this falls back to setting the text directly.
     */
    int pasteIntoFocused(String text) {
        AccessibilityNodeInfo target = null;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            AccessibilityNodeInfo f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (f != null && f.isEditable()) target = f;
        }
        if (target == null && lastEditable != null && lastEditable.refresh() && lastEditable.isVisibleToUser()) {
            target = lastEditable;
        }
        if (target == null) return NO_FIELD;

        if (target.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return OK;
        if (text != null) {
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return OK;
        }
        return FAILED;
    }
}
