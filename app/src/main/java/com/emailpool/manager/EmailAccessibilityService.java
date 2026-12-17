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

    /** Package of the app in front right now ("" if unknown). */
    String frontPkg() { return activePkg(); }

    /** Goes to the home screen, then looks for an icon/label with this text and taps it. */
    void openAppByLabel(final String label, final Done done) {
        final int token = ++findToken;
        nav(GLOBAL_ACTION_HOME);
        final int[] tries = {0};
        postS(new Runnable() {
            @Override public void run() {
                if (token != findToken) return;
                if (tapLabel(label)) { done.run(true); return; }
                if (++tries[0] >= 8) { done.run(false); return; }
                postS(this, 600);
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
    private long deadlineAt, signinBy, signinHard, lastGoogleTap;
    private long loginSince, step5Since;                    // real-time clocks (NOT scaled by the speed): Google is re-tapped only if the tap clearly did nothing
    private int googleTaps;
    private static long signinWait() { return Cfg.i("signin_s") * 1000L; }   // wait for the sign-in screen after tapping Google
    private java.util.List<android.graphics.Rect> beforeRects = new java.util.ArrayList<>(), lastRects;

    /** Delayed post, scaled by the Settings page speed (higher speed = shorter wait). */
    /** Bumped by every user STOP: every delayed step that was queued BEFORE the STOP is dropped (so STOP really ends Recents / Force stop / clone loops at once). */
    private volatile int stopGen;

    private long navAt;
    /** Back / Home / Recents: every navigation press keeps at least 300 ms from the one before (in the same order), so a very high speed can never
     *  push Back twice or Home -> Recents too fast (that is what leaves the app or opens the wrong one). A STOP drops the ones still waiting. */
    private void nav(final int action) {
        final long now = android.os.SystemClock.uptimeMillis();
        final long at = Math.max(now, navAt + 300);
        navAt = at;
        if (at <= now) { doNav(action); return; }
        final int g = stopGen;
        h.postDelayed(() -> { if (g == stopGen) doNav(action); }, at - now);
    }

    /** The real press. BACK is refused when it would throw the app out: the account is signed in (mission not finished) and the app is on its
     *  ROOT Home screen with no sheet / popup / Bind dialog in front (Back there = Android Home = app left before the code is bound). */
    private void doNav(int action) {
        if (action == GLOBAL_ACTION_BACK && backWouldLeaveApp()) {
            toast("Back skipped: it would leave the app before the mission is finished");
            return;
        }
        performGlobalAction(action);
    }

    /** uptime ms when the Gender screen was last on screen (0 = never). */
    private long lastGenderSeenAt;

    /** Tigo / Niko, up to 30 s after the Gender screen: the app is on (or going to) its ROOT Home page. A Back there = app thrown out. */
    private boolean afterGenderWindow() {
        String t = Cfg.targetApp();
        if (!("Tigo".equalsIgnoreCase(t) || "Niko".equalsIgnoreCase(t))) return false;
        return lastGenderSeenAt != 0 && android.os.SystemClock.uptimeMillis() - lastGenderSeenAt < 30_000L;
    }

    /** uptime ms when the Bind dialog / its code box was last seen on screen. */
    private volatile long bindDialogAt;
    private boolean bindDialogSeenRecently() { return android.os.SystemClock.uptimeMillis() - bindDialogAt < 2500L; }

    private boolean backWouldLeaveApp() {
        try {
            if (bdayHomeWaitUntil != 0 && android.os.SystemClock.uptimeMillis() < bdayHomeWaitUntil && !resetBusy && !inClose) return true;   // v3.14: waiting for Home after Birthday: NO Back
            if (afterGenderWindow() && !resetBusy && !inClose) {                       // screen unreadable / loading counts as "root page" too: no Back
                java.util.List<AccessibilityNodeInfo> g = allWindowNodes();
                boolean sheetG = g.size() >= 3 && (strayVisible(g) || bindFieldVisible(g) || filterSheetOpen(g) || shown(g, "Cannot be bound") || shown(g, "Sensitive Content"));
                return !sheetG;
            }
            if (!pastLogin || resetBusy || inClose) return false;                        // only while a signed-in account is being worked on (lastCloneNo is NOT checked: it is 0 after RESUME / manual start and used to switch this guard off)
            java.util.List<AccessibilityNodeInfo> wn = allWindowNodes();
            // v3.12: a screen that cannot be read right now (keyboard opening, dialog animating) = Back REFUSED (it used to be allowed = app thrown out during Bind)
            if (wn.size() < 3) return !(profileBusy && bindDialogSeenRecently());
            boolean sheet = strayVisible(wn) || bindFieldVisible(wn) || filterSheetOpen(wn) || shown(wn, "Cannot be bound") || shown(wn, "Sensitive Content");
            if (sheet) return false;                                                    // a sheet / dialog is open: Back closes it, the app stays
            // v3.11: mission not finished + signed in = Back is allowed ONLY when a sheet / popup / Bind dialog is in front (checked above).
            // Anywhere else (Home, profile page, unknown / loading screen, any app) it is skipped, so a stray Back can never throw the app out.
            return true;
        } catch (Exception e) { return false; }
    }

    private void postS(final Runnable r, long d) {
        final int g = stopGen;
        long wait = Cfg.ms(d);
        long afterNav = navAt + 500 - android.os.SystemClock.uptimeMillis();   // Back / Home / Recents was just pressed: the new screen needs ~0.5 s before anything reads it
        if (afterNav > wait) wait = afterNav;
        h.postDelayed(() -> { if (g == stopGen) r.run(); }, wait);
    }

    /** STOP pressed by the user (button or Volume Down hold): end everything that is queued or running right now. */
    void userStop() {
        stopGen++;
        closeToken++;
        inClose = false;
        resetBusy = false;
        cancelFind();
    }

    private android.widget.Toast lastToast;
    private String lastToastText = "";
    private long lastToastAt;
    /** Newest toast replaces the old one at once. Toasts that follow each other within 1.5 s are stacked (last 3 lines), so "what was tried" and "where the tap went" are both readable. */
    /** Which Settings switch a message belongs to: tap positions / diagnostics / problems / normal steps. */
    private static String toastGroup(String m) {
        if (m.startsWith("TAP at") || m.startsWith("NODE CLICK") || m.startsWith("PROFILE tap") || m.startsWith("Birthday arrow") || m.startsWith("BIRTHDAY screen")
                || m.startsWith("Home not readable") || m.startsWith("Tapped profile")) return "m_tap";
        if (m.startsWith("UNKNOWN SCREEN") || m.startsWith("ERROR in") || m.startsWith("Picture check") || m.startsWith("Screenshot not")) return "m_diag";
        String l = m.toLowerCase();
        if (l.contains("error") || l.contains("fail") || l.contains("not found") || l.contains("timed out") || l.contains("could not") || l.contains("did not")
                || l.contains("stuck") || l.contains("still failing") || l.contains("blocked") || l.contains("stopped") || l.contains("not confirmed") || l.contains("not readable")) return "m_problem";
        return "t_toast";
    }

    private void toast(String m) {
        if (!Cfg.on("m_all") || !Cfg.on(toastGroup(m))) return;
        final long nowT = android.os.SystemClock.uptimeMillis();
        String full = m;
        if (nowT - lastToastAt < 1500L && !lastToastText.isEmpty()) {
            String[] ls = (lastToastText + "\n" + m).split("\n");
            StringBuilder sb = new StringBuilder();
            for (int i = Math.max(0, ls.length - 3); i < ls.length; i++) sb.append(sb.length() > 0 ? "\n" : "").append(ls[i]);
            full = sb.toString();
        }
        lastToastText = full; lastToastAt = nowT;
        final String shown = full;
        h.post(() -> {
            try { if (lastToast != null) lastToast.cancel(); } catch (Exception ignored) { }
            lastToast = android.widget.Toast.makeText(this, shown, android.widget.Toast.LENGTH_LONG);
            lastToast.show();
        });
    }

    /** "x,y px = a% , b%" of the REAL screen: shown in the toast of every tap, so a wrong position can be seen and fixed. */
    private String posTxt(float x, float y) {
        android.util.DisplayMetrics d = realDm();
        return Math.round(x) + "," + Math.round(y) + "px = " + Math.round(x * 1000f / d.widthPixels) / 10f + "% , " + Math.round(y * 1000f / d.heightPixels) / 10f + "%  [screen " + d.widthPixels + "x" + d.heightPixels + "]";
    }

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

    /** true only when a node with this text is REALLY on screen (visible + has a size). Apps (Tigo) keep hidden / off-screen nodes such as the Filter
     *  sheet's "Video Resolution": byLabel() alone sees them too, and that made the tool press Back on the Home screen = the app was thrown out. */
    private boolean shown(java.util.List<AccessibilityNodeInfo> all, String label) {
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : byLabel(all, label, false)) {
            if (!n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (r.width() > 0 && r.height() > 0) return true;
        }
        return false;
    }

    /** The Filter bottom sheet is REALLY open: its title "Video Resolution" AND at least one more of its texts ("Country" / "Confirm") are visible, inside the screen.
     *  One label alone is not enough: Tigo keeps a "Video Resolution" node on its Home screen that is flagged visible, and Back on Home throws the app out. */
    private boolean filterSheetOpen(java.util.List<AccessibilityNodeInfo> all) {
        if (!shown(all, "Video Resolution")) return false;
        return shown(all, "Country") || shown(all, "Confirm");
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

    /** Every automatic tap / swipe goes through here: while the gesture runs the floating tool stays VISIBLE but lets touches pass through to the app below,
     *  so a tap that lands where the tool is drawn hits the app (not a tool button). The tool is touchable again right after. */
    private final java.util.WeakHashMap<android.accessibilityservice.GestureDescription.StrokeDescription, android.graphics.Path> strokePaths = new java.util.WeakHashMap<>();

    private android.accessibilityservice.GestureDescription.StrokeDescription strokeOf(android.graphics.Path p, long start, long dur) {
        android.accessibilityservice.GestureDescription.StrokeDescription st = new android.accessibilityservice.GestureDescription.StrokeDescription(p, start, dur);
        strokePaths.put(st, new android.graphics.Path(p));
        return st;
    }

    private android.accessibilityservice.GestureDescription.StrokeDescription strokeOf(android.graphics.Path p, long start, long dur, boolean willContinue) {
        android.accessibilityservice.GestureDescription.StrokeDescription st = new android.accessibilityservice.GestureDescription.StrokeDescription(p, start, dur, willContinue);
        strokePaths.put(st, new android.graphics.Path(p));
        return st;
    }

    private android.accessibilityservice.GestureDescription.StrokeDescription contStroke(android.accessibilityservice.GestureDescription.StrokeDescription prev,
                                                                                         android.graphics.Path p, long start, long dur, boolean willContinue) {
        android.accessibilityservice.GestureDescription.StrokeDescription st = prev.continueStroke(p, start, dur, willContinue);
        strokePaths.put(st, new android.graphics.Path(p));
        return st;
    }

    /** true when the gesture passes over the floating STOP button (or its path is unknown): only then the tool is made touch-through.
     *  Every other gesture leaves the tool touchable, so STOP works at EVERY moment of a run. */
    private boolean gestureHitsTool(android.accessibilityservice.GestureDescription g) {
        try {
            android.graphics.Rect r = OverlayService.toolRect();
            if (r == null) return false;                                   // tool not on screen: nothing to protect
            int pad = Math.round(getResources().getDisplayMetrics().density * 14f);
            r.inset(-pad, -pad);
            float[] pos = new float[2];
            for (int i = 0; i < g.getStrokeCount(); i++) {
                android.graphics.Path p = strokePaths.get(g.getStroke(i));
                if (p == null) return true;                                // unknown path: be safe (old behaviour)
                android.graphics.PathMeasure pm = new android.graphics.PathMeasure(p, false);
                do {
                    float len = pm.getLength();
                    for (float d = 0; d <= len + 1f; d += 15f) {
                        pm.getPosTan(Math.min(d, len), pos, null);
                        if (r.contains(Math.round(pos[0]), Math.round(pos[1]))) return true;
                    }
                } while (pm.nextContour());
            }
            return false;
        } catch (Exception e) { return true; }
    }

    /** Gesture that belongs to the close itself (Recents flick, App info scroll). */
    private boolean dispatchC(android.accessibilityservice.GestureDescription g, GestureResultCallback cb, android.os.Handler hh) {
        closeGesture = true;
        try { return dispatchG(g, cb, hh); } finally { closeGesture = false; }
    }

    private boolean dispatchG(final android.accessibilityservice.GestureDescription g, final GestureResultCallback cb, final android.os.Handler h) {
        if (inClose && !closeGesture) return true;                           // a close is running: every other tap / swipe is dropped
        if (!gestureHitsTool(g)) {                                         // does not touch the STOP button: dispatch at once, the tool stays touchable
            return dispatchGesture(g, cb, h);
        }
        long end = 0;
        try {
            for (int i = 0; i < g.getStrokeCount(); i++) {
                android.accessibilityservice.GestureDescription.StrokeDescription st = g.getStroke(i);
                end = Math.max(end, st.getStartTime() + st.getDuration());
            }
        } catch (Exception ignored) { }
        boolean ready = OverlayService.passThrough(end + 900);      // true when the tool was already touch-through (continuing a gesture: no delay)
        if (ready) return dispatchGesture(g, cb, h);
        final int gen2 = stopGen;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            if (gen2 != stopGen) return;                             // STOP pressed meanwhile
            try { dispatchGesture(g, cb, h); } catch (Exception ignored) { }
        }, OverlayService.instance == null ? 0L : 100L);             // let the window flag take effect first
        return true;
    }

    /** While a signed-in mission is unfinished, a tap is never allowed to land on the phone's own navigation bar (Back / Home / Recents buttons). */
    private float safeY(float y) {
        try {
            if (pastLogin && !resetBusy && !inClose) {
                float H = realDm().heightPixels;
                return Math.min(y, navBarTop(H) - H * 0.012f);
            }
        } catch (Exception ignored) { }
        return y;
    }

    private void tapAt(float x, float y) {
        y = safeY(y);
        toast("TAP at " + posTxt(x, y));
        android.graphics.Path path = new android.graphics.Path();
        path.moveTo(x, y);
        dispatchG(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                strokeOf(path, 0, Cfg.i("tap_ms"))).build(), null, null);
    }

    private int cloneClickTry;
    private long openWaitSince;
    /** Opens a clone card of the Multiple App list. 1st / 3rd try: node click; 2nd / 4th: a REAL touch on the card (the node click can be accepted without opening anything). */
    private void openCard(AccessibilityNodeInfo card) {
        if (cloneClickTry++ % 2 == 1) { clickNode(card); return; }          // 1st try: a REAL touch on the card (list cards often ignore node clicks); next try: node click
        android.graphics.Rect r = new android.graphics.Rect();
        card.getBoundsInScreen(r);
        if (r.width() > 0) tapAt(r.centerX(), r.centerY()); else clickNode(card);
    }

    private void clickNode(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo x = n;
        while (x != null && !x.isClickable()) x = x.getParent();
        if (x != null && x.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            android.graphics.Rect cr = new android.graphics.Rect();
            x.getBoundsInScreen(cr);
            toast("NODE CLICK on item centred at " + posTxt(cr.centerX(), cr.centerY()));
            return;
        }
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
            // Multiple App: + is at the bottom centre. Clone Master: green round + at the bottom RIGHT.
            float anchorX = masterMode ? dm.widthPixels * 0.86f : dm.widthPixels / 2f;
            float dist = Math.abs(r.centerX() - anchorX);
            if (dist > dm.widthPixels * 0.25f) continue;
            if (dist < bestDist) { bestDist = dist; best = n; }
        }
        if (best != null && best.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
        if (best != null) { best.getBoundsInScreen(r); tapAt(r.centerX(), r.centerY()); return; }
        if (masterMode) { tapAt(dm.widthPixels * Cfg.pct("master_plus_x"), dm.heightPixels * Cfg.pct("master_plus_y")); return; }   // Clone Master: + floats at the bottom right
        tapAt(dm.widthPixels * Cfg.pct("plus_x"), dm.heightPixels * Cfg.pct("plus_y"));   // fallback: where the + sits on screen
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
        // an app card is small (about a quarter of the screen width): a clickable that spans the screen is a row / section, not the clone
        java.util.List<AccessibilityNodeInfo> small = new java.util.ArrayList<>();
        android.util.DisplayMetrics dmc = getResources().getDisplayMetrics();
        android.graphics.Rect q = new android.graphics.Rect();
        for (AccessibilityNodeInfo y : r) { y.getBoundsInScreen(q); if (q.width() > 0 && q.width() <= dmc.widthPixels * 0.45f && q.height() <= dmc.heightPixels * 0.30f) small.add(y); }
        return small.isEmpty() ? r : small;
    }

    private java.util.List<android.graphics.Rect> rectsOf(java.util.List<AccessibilityNodeInfo> l) {
        java.util.List<android.graphics.Rect> out = new java.util.ArrayList<>();
        for (AccessibilityNodeInfo n : l) { android.graphics.Rect r = new android.graphics.Rect(); n.getBoundsInScreen(r); out.add(r); }
        return out;
    }

    // ---- long clone lists: the newest clone is far below the screen, so scroll to the bottom and pick the highest number

    private String cSig;
    private int cSame, cSwipes, maxBefore, rescans, scanMax;
    private int scanPlay;                                  // highest "Google Play Store" clone number seen while scrolling = how many clones exist
    private final java.util.Set<Integer> beforeNums = new java.util.HashSet<>();   // clone numbers that were on the list before the new clone was made
    private boolean scrollUp;          // clone-list scan direction: false = down, true = up (the app may be anywhere in the list)

    private void resetListScroll() { cSig = null; cSame = 0; cSwipes = 0; }

    /** true when something on screen can scroll (a real list); false on plain pages like "Go to install". */
    private boolean hasScrollable(java.util.List<AccessibilityNodeInfo> all) {
        for (AccessibilityNodeInfo n : all) if (n.isScrollable() && n.isVisibleToUser()) return true;
        return false;
    }

    /** Called once per poll tick: scrolls the clone list one step further down. Returns true when the bottom is reached. */
    private boolean scrollListTick(java.util.List<AccessibilityNodeInfo> all) {
        String sig = (masterMode && !all.isEmpty()) ? masterSig(all, String.valueOf(all.get(0).getPackageName())) : screenSig();
        cSame = (cSig != null && sig.equals(cSig)) ? cSame + 1 : 0;
        cSig = sig;
        if (cSame >= 2 || cSwipes >= (masterMode ? 15 : 30)) return true;                 // same screen twice in a row = bottom
        cSwipes++;
        boolean done = false;
        AccessibilityNodeInfo best = null;
        int bestArea = 0;
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : all) {
            if (!n.isScrollable() || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            int area = r.width() * r.height();
            if (area > bestArea) { bestArea = area; best = n; }
        }
        if (best != null) done = best.performAction(scrollUp ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        if (!done) {                                                   // no scroll action: real swipe up
            try {
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                android.graphics.Path path = new android.graphics.Path();
                path.moveTo(dm.widthPixels * 0.5f, dm.heightPixels * Cfg.pct(scrollUp ? "list_to" : "list_from"));
                path.lineTo(dm.widthPixels * 0.5f, dm.heightPixels * Cfg.pct(scrollUp ? "list_from" : "list_to"));
                dispatchG(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                        strokeOf(path, 0, Cfg.swipe(300))).build(), null, null);
            } catch (Exception ignored) { }
        }
        return false;
    }

    private void collectText(AccessibilityNodeInfo n, StringBuilder sb, int depth) {
        if (n == null || depth > 6) return;
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) t = n.getContentDescription();
        if (t != null && t.length() > 0) sb.append(t).append(' ');
        for (int i = 0; i < n.getChildCount(); i++) collectText(n.getChild(i), sb, depth + 1);
    }

    /** "Mako" -> 1, "Mako 14" (name + number in one card) -> 14. */
    private int cloneNumber(AccessibilityNodeInfo card) {
        StringBuilder sb = new StringBuilder();
        collectText(card, sb, 0);
        String t = norm(sb);
        String lb = norm(Cfg.targetApp());
        // The FIRST clone has NO number at all ("Tigo") = clone 1. Only a number that comes right AFTER the app name
        // ("Tigo 2", "Tigo (2)", "Tigo2") counts; any other digits in the card text must never be read as the clone number.
        if (!lb.isEmpty()) {
            int i = t.indexOf(lb);
            if (i >= 0) {
                String rest = t.substring(i + lb.length());
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*\\(?\\s*(\\d{1,4})\\s*\\)?(?:\\s|$)").matcher(rest);
                return m.find() ? Integer.parseInt(m.group(1)) : 1;
            }
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,4})\\s*$").matcher(t);
        return m.find() ? Integer.parseInt(m.group(1)) : 1;
    }

    /** Highest number among the "Google Play Store" cards on screen (first card has no number = 1). */
    private int maxPlayStoreNumber(java.util.List<AccessibilityNodeInfo> all) {
        int max = 0;
        for (AccessibilityNodeInfo c : cloneItems(all, "Google Play Store")) max = Math.max(max, cloneNumber(c));
        return max;
    }

    private int maxCloneNumber(java.util.List<AccessibilityNodeInfo> all, String label) {
        int max = 0;
        for (AccessibilityNodeInfo c : cloneItems(all, label)) max = Math.max(max, cloneNumber(c));
        return max;
    }

    /**
     * In Multiple App: tap +, search the app, tick it, press "Clone Apps", then open the NEW clone
     * (the "Mako" entry that was not on the list before). Existing clones are never reused.
     */
    void cloneAndOpen(final String label, final String pkg, final Done done) { masterMode = Cfg.cloneMaster(); runClone(label, pkg, done, 0); }

    /** Sign-in failed: open the SAME clone again (the one made for this account) instead of making a new one. */
    void reopenClone(final String label, final String pkg, final Done done) { masterMode = Cfg.cloneMaster(); runClone(label, pkg, done, lastCloneNo); }

    // ---- Clone Master helpers
    /** Clone Master's own "add apps" screen (the app list with "Import from file" on top). */
    private boolean masterAddScreen(java.util.List<AccessibilityNodeInfo> all, String cur) {
        for (AccessibilityNodeInfo n : all) if (cur.equals(String.valueOf(n.getPackageName())) && labelIs(n, "Import from file", false)) return true;
        return false;
    }

    /** Highest number among the small digit-only badges (clone number flag) of Clone Master's cards; 0 = none exposed. */
    private int masterBadgeMax(java.util.List<AccessibilityNodeInfo> all, String cur) {
        int max = 0;
        for (AccessibilityNodeInfo n : all) {
            if (!cur.equals(String.valueOf(n.getPackageName())) || !n.isVisibleToUser()) continue;
            CharSequence t = n.getText();
            if (t == null) continue;
            String x = t.toString().trim();
            if (x.matches("\\d{1,3}")) max = Math.max(max, Integer.parseInt(x));
        }
        return max;
    }

    /** Text + position of everything Clone Master draws (the status bar clock is ignored). */
    private String masterSig(java.util.List<AccessibilityNodeInfo> all, String cur) {
        StringBuilder sb = new StringBuilder();
        android.graphics.Rect r = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : all) {
            if (!cur.equals(String.valueOf(n.getPackageName())) || !n.isVisibleToUser()) continue;
            CharSequence t = n.getText();
            if (t == null || t.toString().trim().isEmpty()) continue;
            n.getBoundsInScreen(r);
            sb.append(t).append('@').append(r.top).append(';');
        }
        return sb.toString();
    }

    /** The magnifier at the top right of the add-apps screen. */
    private void tapSearchIcon(java.util.List<AccessibilityNodeInfo> all, String cur) {
        for (AccessibilityNodeInfo n : all) {
            if (!cur.equals(String.valueOf(n.getPackageName()))) continue;
            CharSequence d = n.getContentDescription();
            if (d != null && d.toString().toLowerCase().contains("search")) { clickNode(n); return; }
        }
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        tapAt(dm.widthPixels * 0.85f, dm.heightPixels * 0.063f);
    }

    /** Clone Master: the lowest visible "Mako" icon (the list is already scrolled to the bottom = newest clone). */
    private AccessibilityNodeInfo masterLowestIcon(java.util.List<AccessibilityNodeInfo> all, String cur, String label) {
        AccessibilityNodeInfo hit = null; android.graphics.Rect hr = new android.graphics.Rect(), br = new android.graphics.Rect();
        for (AccessibilityNodeInfo n : byLabel(all, label, true)) {
            if (!cur.equals(String.valueOf(n.getPackageName())) || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(br);
            if (br.isEmpty()) continue;
            if (hit == null || br.top > hr.top + 10 || (Math.abs(br.top - hr.top) <= 10 && br.left < hr.left)) { hit = n; hr.set(br); }
        }
        return hit;
    }

    /** The label icon that sits in the card whose number badge is exactly 'no' (first icon below that badge). */
    private AccessibilityNodeInfo masterIconForBadge(java.util.List<AccessibilityNodeInfo> all, String cur, String label, int no) {
        android.graphics.Rect br = new android.graphics.Rect(), ir = new android.graphics.Rect();
        int badgeTop = -1;
        for (AccessibilityNodeInfo n : all) {
            if (!cur.equals(String.valueOf(n.getPackageName())) || !n.isVisibleToUser() || n.getText() == null) continue;
            if (n.getText().toString().trim().equals(String.valueOf(no))) { n.getBoundsInScreen(br); badgeTop = br.top; break; }
        }
        if (badgeTop < 0 && no <= 1) {                       // the first clone has NO badge: it is the icon above the first badge (or the only / top icon when there is no badge at all)
            int firstBadge = Integer.MAX_VALUE;
            for (AccessibilityNodeInfo n : all) {
                if (!cur.equals(String.valueOf(n.getPackageName())) || !n.isVisibleToUser() || n.getText() == null) continue;
                if (n.getText().toString().trim().matches("\\d{1,3}")) { n.getBoundsInScreen(br); firstBadge = Math.min(firstBadge, br.top); }
            }
            AccessibilityNodeInfo top = null; int tTop = Integer.MAX_VALUE, tLeft = Integer.MAX_VALUE;
            for (AccessibilityNodeInfo n : byLabel(all, label, true)) {
                if (!cur.equals(String.valueOf(n.getPackageName())) || !n.isVisibleToUser()) continue;
                n.getBoundsInScreen(ir);
                if (ir.isEmpty() || ir.top >= firstBadge - 5) continue;
                if (ir.top < tTop - 10 || (Math.abs(ir.top - tTop) <= 10 && ir.left < tLeft)) { top = n; tTop = ir.top; tLeft = ir.left; }
            }
            return top;
        }
        if (badgeTop < 0) return null;
        int nextBadgeTop = Integer.MAX_VALUE;
        for (AccessibilityNodeInfo n : all) {
            if (!cur.equals(String.valueOf(n.getPackageName())) || !n.isVisibleToUser() || n.getText() == null) continue;
            if (n.getText().toString().trim().matches("\\d{1,3}")) { n.getBoundsInScreen(br); if (br.top > badgeTop + 20 && br.top < nextBadgeTop) nextBadgeTop = br.top; }
        }
        AccessibilityNodeInfo hit = null; int hitTop = Integer.MAX_VALUE, hitLeft = Integer.MAX_VALUE;
        for (AccessibilityNodeInfo n : byLabel(all, label, true)) {
            if (!cur.equals(String.valueOf(n.getPackageName())) || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(ir);
            if (ir.isEmpty() || ir.top < badgeTop - 5 || ir.top >= nextBadgeTop) continue;
            if (ir.top < hitTop - 10 || (Math.abs(ir.top - hitTop) <= 10 && ir.left < hitLeft)) { hit = n; hitTop = ir.top; hitLeft = ir.left; }
        }
        return hit;
    }

    private String beforeSig;

    /** true = Clone Master mode: after opening Clone Master the green + (bottom right) is tapped, then the same add / search / clone flow runs. */
    private boolean masterMode;

    /** Number of the clone made / opened for the current account (0 = none yet). */
    volatile int lastCloneNo;
    private int reuseNo;

    private void runClone(final String label, final String pkg, final Done done, final int reuse) { runClone(label, pkg, done, reuse, 0); }

    private int cloneLoopToken, beyondTicks;
    private boolean cloneLoopOn;
    private long idleGoogleAt;
    /** The clone / open loop (runClone) is running right now. */
    private boolean cloneLoopActive() { return cloneLoopOn && cloneLoopToken == findToken; }

    /** The user skipped steps: the Mako login screen is in front but no clone loop runs -> carry on from here (tap Google, then the handlers do the rest). */
    private void handleMakoLoginIdle(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3) return;
        if (byLabel(all, "More options", false).isEmpty() || byLabel(all, "Google", true).isEmpty() || googleDialogVisible()) return;
        if (cloneAppPkg == null || cloneAppPkg.equals(activePkg())) return;                 // never inside the clone app's own screens
        if (now - idleGoogleAt < 8000L) return;
        idleGoogleAt = now;
        masterMode = Cfg.cloneMaster();
        toast("Mako login screen found - continuing with Google");
        runClone(Cfg.targetApp(), cloneAppPkg, ok -> { }, lastCloneNo, 5);
    }

    private void runClone(final String label, final String pkg, final Done done0, final int reuse, final int startStep) {
        if (pkg != null) cloneAppPkg = pkg;
        scanMax = 0; scanPlay = 0; scrollUp = false; beforeNums.clear();
        final int token = ++findToken;
        cloneLoopToken = token; cloneLoopOn = true; beyondTicks = 0;
        final Done done = ok -> { if (token == cloneLoopToken) cloneLoopOn = false; done0.run(ok); };
        reuseNo = reuse;
        if (reuse == 0) lastCloneNo = 0;
        pastLogin = false; bindRetryToken++; agreedOnce = false; forceStopNext = false;
        awaySince = 0; relaunches = 0;
        cloneClickTry = 0; openWaitSince = 0; googleTaps = 0; lastGoogleTap = 0; step = startStep; step5Since = 0; tries = 0; plusTaps = 0; beforeRects = new java.util.ArrayList<>(); lastRects = null;
        resetListScroll(); maxBefore = 0; rescans = 0;
        deadlineAt = android.os.SystemClock.uptimeMillis() + 150_000;
        postS(new Runnable() {
            @Override public void run() {
                if (token != findToken) return;
                try {                                                       // a later screen is already in front (the user did a step by hand): do not look for the old one, continue from this screen
                    // ONLY when the front app is clearly NOT the clone app itself (its own list / add screens must never count) and the same screen is seen 3 ticks in a row.
                    String ap = activePkg();
                    if (step < 6 && cloneAppPkg != null && !ap.isEmpty() && !cloneAppPkg.equals(ap) && !"com.android.systemui".equals(ap) && knownScreen(allWindowNodes())) {
                        if (++beyondTicks >= 2) { beyondTicks = 0; toast("Screen is already further on - continuing from here"); done.run(true); return; }   // v3.20: 2 looks (was 3)
                    } else beyondTicks = 0;
                } catch (Exception ignored) { }
                if (step != 6 && android.os.SystemClock.uptimeMillis() > deadlineAt) {
                    // Google was already tapped (or Google's / Mako's login screens are on screen): this is NOT a failed clone - hand over to the screen
                    // handlers instead of closing the app. Only a timeout while still inside Multiple App (clone / open steps) is a real failure.
                    if (step >= 5 && (googleTaps > 0 || progressScreenVisible() || googleDialogVisible())) { toast("Google step slow - handing over to the screen handlers"); done.run(true); return; }
                    toast("Timed out at step " + step); done.run(false); return;
                }
                // step 6 (Google tapped, Google's own screens are loading / I agree / Google services ...) has its own limits inside poll()
                // (signinBy / signinHard = up to 10 min, then it HANDS OVER). A late tick (slow node scan on Google's heavy screens, gesture in progress)
                // must never turn that wait into a failure: a failure closes the app and Force stops it before I agree / MORE are even pressed.
                try { relaunchIfAway(pkg); } catch (Exception ignored) { }
                try { if (poll(label, pkg, done)) return; } catch (Exception e) { toast("Error: " + e.getMessage()); }
                postS(this, 600);
            }
        }, 2500);
    }

    private long awaySince;
    private int relaunches;
    private static final int MAX_RELAUNCHES = 6;

    /** Steps 0-4 need the clone app (Multiple App / Clone Master) in front. Before, the loop only WAITED for it (up to the 150 s timeout) when the
     *  launch was dropped or the app was thrown out to Home. Now: not in front for 5 s (real time) -> launch it again; every 3rd try goes Home and
     *  taps its icon instead. Never while a close runs or while a later screen (Google / Mako login ...) is already in front. */
    private void relaunchIfAway(String pkg) {
        if (step >= 5 || pkg == null || inClose) { awaySince = 0; return; }
        String cur = activePkg();
        if (cur.isEmpty() || pkg.equals(cur)) { awaySince = 0; return; }
        long now = android.os.SystemClock.uptimeMillis();
        if (awaySince == 0) { awaySince = now; return; }
        if (now - awaySince < 5000L || relaunches >= MAX_RELAUNCHES) return;
        if (knownScreen(allWindowNodes()) || progressScreenVisible() || googleDialogVisible()) return;
        awaySince = now;
        relaunches++;
        deadlineAt = Math.max(deadlineAt, now + 30_000L);                          // a relaunch always gets time to show up before the timeout
        final String lbl = Cfg.cloneApp();
        if (relaunches % 3 == 0) {
            toast(lbl + " not in front - tapping its icon (" + relaunches + "/" + MAX_RELAUNCHES + ")");
            nav(GLOBAL_ACTION_HOME);
            final int g = stopGen, tok = findToken;
            h.postDelayed(() -> { if (g == stopGen && tok == findToken) tapLabel(lbl); }, 1200);
            return;
        }
        android.content.Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) return;
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
        toast(lbl + " not in front - opening it again (" + relaunches + "/" + MAX_RELAUNCHES + ")");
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
        postS(() -> {
            Bundle a = new Bundle();
            a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, email);
            boolean ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a)
                    || field.performAction(AccessibilityNodeInfo.ACTION_PASTE);
            toast(ok ? "Email pasted" : "Could not paste the email");
            done.run(ok);
        }, 400);
    }

    private void startSigninWait() {
        tries = 0; step = 6; lastGoogleTap = android.os.SystemClock.uptimeMillis(); loginSince = 0; step5Since = 0;
        signinBy = android.os.SystemClock.uptimeMillis() + signinWait();
        signinHard = android.os.SystemClock.uptimeMillis() + 600_000;      // Google may be slow ("Checking info" / "Getting account info"): wait up to 10 minutes
        deadlineAt = signinBy + 2000;
    }

    /** One polling tick. Returns true when the whole flow is finished. */
    private boolean poll(String label, String pkg, Done done) {
        if (step == 6 && android.os.SystemClock.uptimeMillis() > signinBy) {
            long t = android.os.SystemClock.uptimeMillis();
            java.util.List<AccessibilityNodeInfo> a2 = allNodes();
            boolean loading = !byLabel(a2, "Checking info", false).isEmpty() || !byLabel(a2, "Getting account info", false).isEmpty();
            boolean mako = !byLabel(a2, "More options", false).isEmpty() && !byLabel(a2, "Google", true).isEmpty();
            if (mako && googleTaps < 8) { signinBy = t + 2000; deadlineAt = signinBy + 2000; return false; }   // login screen still there: the re-tap above keeps trying
            if ((loading || !mako) && t < signinHard) { signinBy = t + 5000; deadlineAt = signinBy + 2000; return false; } // Google is only slow ("Checking info"): keep waiting, no message
            done.run(true);                                  // hand over: the screen handlers (sign-in, stuck, finish ...) carry on by themselves
            return true;
        }
        java.util.List<AccessibilityNodeInfo> all = allNodes();
        if (all.size() < 3) return false;
        AccessibilityNodeInfo rt = all.get(0);
        String cur = String.valueOf(rt.getPackageName());
        if (cur.equals(getPackageName())) return false;
        // v3.20 SCREEN FIRST: the step counter never decides what to do - the screen in front does. Whatever interface is already showing is handled at once,
        // the steps before it are skipped (they used to be walked one after the other, each waiting for its own screen).
        if (step < 6) {
            if (signinNow() || passQuick()) { toast("Sign-in screen already in front - skipping the earlier steps"); done.run(true); return true; }
            if (step < 5 && !byLabel(all, "More options", false).isEmpty() && !byLabel(all, "Google", true).isEmpty() && !googleDialogVisible()) {
                tries = 0; step5Since = 0; step = 5;                        // Mako login screen is in front: press Google now
            }
        }
        if (step < 5 && pkg != null && !cur.equals(pkg)) return false;     // wait until Multiple App is in front
        boolean onSearch = !cloneButtons(all).isEmpty() || (masterMode && masterAddScreen(all, cur));
        switch (step) {
            case 0:                                             // main screen: remember existing clones, press +
                if (reuseNo > 0) { resetListScroll(); rescans = 0; tries = 0; step = 4; return false; }   // same clone again: no +, no new clone
                if (onSearch) { step = 1; return false; }
                if (masterMode) {                                // Clone Master: whatever page opened (list, "Go to install", ad ...), tap the + at once
                    if (hasScrollable(all) && !masterAddScreen(all, cur)) { if (!scrollListTick(all)) return false; }   // real list: go to the bottom so the highest clone number is known; plain page: no wait
                } else {                                         // scroll to the bottom first, remembering the highest clone number seen on the way (the list may be longer than the screen)
                    scanMax = Math.max(scanMax, maxCloneNumber(all, label));
                    for (AccessibilityNodeInfo c0 : cloneItems(all, label)) beforeNums.add(cloneNumber(c0));   // first clone = no number = 1, then 2, 3, 4 ...
                    if (OverlayService.wantReadyCount()) scanPlay = Math.max(scanPlay, maxPlayStoreNumber(all));
                    if (hasScrollable(all) && !scrollListTick(all)) return false;   // short list (fits on the screen): + is tapped at once, no scrolling
                }
                if (!masterMode) for (AccessibilityNodeInfo c0 : cloneItems(all, label)) beforeNums.add(cloneNumber(c0));
                maxBefore = masterMode ? masterBadgeMax(all, cur) : Math.max(scanMax, maxCloneNumber(all, label));
                if (!masterMode && OverlayService.wantReadyCount()) {          // READY + REPEAT: as many Play Store clones as exist = as many accounts to do
                    scanPlay = Math.max(scanPlay, maxPlayStoreNumber(all));
                    if (scanPlay > 0 && OverlayService.setReadyTotal(scanPlay, maxBefore)) { done.run(true); return true; }   // counting starts after the clones that already exist; nothing left = stop
                }
                scanMax = 0; scanPlay = 0; scrollUp = false;
                if (masterMode) beforeSig = masterSig(all, cur);
                resetListScroll(); rescans = 0;
                tapPlus(all);
                plusTaps++; tries = 0; step = 1;
                return false;
            case 1:                                             // wait for the add-apps screen, type the name
                if (!onSearch) {
                    if (++tries > 5) { tries = 0; if (plusTaps >= (masterMode ? 8 : 3)) { toast("Could not open the + screen"); done.run(false); return true; } step = 0; }
                    return false;
                }
                if (masterMode) {                                // Clone Master: tap the magnifier, then type the name into the search box
                    AccessibilityNodeInfo f = null;
                    for (AccessibilityNodeInfo n : all) if (isField(n)) { f = n; break; }
                    if (f == null) {
                        if (tries % 4 == 0) tapSearchIcon(all, cur);
                        if (++tries > 24) { toast("Search box not found in Clone Master"); done.run(false); return true; }
                        return false;
                    }
                    Bundle a = new Bundle();
                    a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, label);
                    f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a);
                    tries = 0; step = 2;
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
                if (masterMode) {                                // ignore the keyboard's "Mako" suggestion and anything outside Clone Master
                    android.graphics.Rect hb = new android.graphics.Rect();
                    java.util.Iterator<AccessibilityNodeInfo> it = hit.iterator();
                    while (it.hasNext()) {
                        AccessibilityNodeInfo h = it.next(); h.getBoundsInScreen(hb);
                        if (!cur.equals(String.valueOf(h.getPackageName())) || !h.isVisibleToUser() || hb.top < getResources().getDisplayMetrics().heightPixels * 0.12f) it.remove();
                    }
                }
                if (hit.isEmpty()) {
                    if (tries >= 2 && hasScrollable(all) && scrollListTick(all)) { scrollUp = !scrollUp; resetListScroll(); }   // not on screen: look further down, then back up
                    if (++tries > 30) { toast(label + " not found in the list"); done.run(false); return true; }
                    return false;
                }
                scrollUp = false; resetListScroll();
                clickNode(hit.get(0));
                tries = 0; step = 3;
                return false;
            }
            case 3: {                                           // press Clone Apps
                java.util.List<AccessibilityNodeInfo> b = cloneButtons(all);
                if (masterMode && b.isEmpty()) {                 // Clone Master: ticking Mako may clone at once (back on the main list) or show a confirm button
                    for (AccessibilityNodeInfo n : all) {
                        if (isField(n) || !cur.equals(String.valueOf(n.getPackageName()))) continue;
                        String t = norm(n.getText());
                        if (t.equals("ok") || t.equals("confirm") || t.equals("clone") || t.equals("start") || t.equals("create") || t.equals("add")
                                || t.equals("yes") || t.equals("continue") || t.equals("clone now") || t.equals("add clone")
                                || (t.startsWith("clone") && !t.equals("clone master") && t.length() < 16)) b.add(n);
                    }
                    if (b.isEmpty()) {
                        if (!masterAddScreen(all, cur)) { tries = 0; step = 4; return false; }   // left the add screen: the clone is being made
                        if (tries % 5 == 4 && tries < 14) { java.util.List<AccessibilityNodeInfo> again = byLabel(all, label, true); again.removeIf(h -> !cur.equals(String.valueOf(h.getPackageName()))); if (!again.isEmpty()) { clickNode(again.get(0)); } }   // the tap did not register: tap the Mako row again
                        if (++tries > 15) { toast("Clone button not found after ticking " + label + " | " + masterSig(all, cur)); done.run(false); return true; }
                        return false;
                    }
                }
                if (b.isEmpty()) return false;
                clickNode(b.get(0));
                tries = 0; step = 4;
                return false;
            }
            case 4: {                                           // wait for the new clone, scroll down to it, open it
                if (masterMode) {                                // Clone Master: newest clone = lowest Mako icon once the list is at the bottom
                    if (onSearch) { if (++tries == 8) { tries = 0; step = 3; } return false; }
                    if (!scrollListTick(all)) return false;
                    int badge = masterBadgeMax(all, cur);
                    if (reuseNo == 0) {                          // a NEW clone must appear first (existing clones are never reused)
                        boolean fresh = badge > maxBefore || (badge == 0 && maxBefore == 0 && !masterSig(all, cur).equals(beforeSig));
                        if (!fresh) {
                            if (++rescans > 25) { toast("New " + label + " clone not found"); done.run(false); return true; }
                            resetListScroll();
                            return false;
                        }
                    }
                    int want = reuseNo > 0 ? reuseNo : badge;     // the clone made for this account (reopen = the same number)
                    AccessibilityNodeInfo icon = want > 0 ? masterIconForBadge(all, cur, label, want) : null;
                    if (icon == null && (reuseNo == 0 || badge == 0)) icon = masterLowestIcon(all, cur, label);   // number not exposed: newest = lowest
                    if (icon == null && reuseNo > 0 && badge > 0 && !scrollUp) { scrollUp = true; resetListScroll(); return false; }   // the wanted clone is above: scroll up to it
                    if (icon == null) {
                        if (++rescans > 25) { toast(label + " clone not found"); done.run(false); return true; }
                        resetListScroll();
                        return false;
                    }
                    android.graphics.Rect br = new android.graphics.Rect(), hr = new android.graphics.Rect();
                    icon.getBoundsInScreen(hr);
                    AccessibilityNodeInfo x = icon; while (x != null && !x.isClickable()) x = x.getParent();
                    boolean small = false;
                    android.util.DisplayMetrics dm0 = getResources().getDisplayMetrics();
                    if (x != null) { x.getBoundsInScreen(br); small = br.width() > 0 && br.width() < dm0.widthPixels * 0.40f; }
                    if (!(small && x.performAction(AccessibilityNodeInfo.ACTION_CLICK))) tapAt(hr.centerX(), hr.centerY());
                    lastCloneNo = Math.max(1, want);
                    toast("Opened " + label + " clone " + want + " in Clone Master");
                    deadlineAt = android.os.SystemClock.uptimeMillis() + 45_000;
                    tries = 0; step = 5;
                    return false;
                }
                if (reuseNo > 0) {                               // re-open the SAME clone (found by its number while scrolling the list)
                    AccessibilityNodeInfo hit = null;
                    for (AccessibilityNodeInfo c : cloneItems(all, label)) if (cloneNumber(c) == reuseNo) { hit = c; break; }
                    if (hit == null) {
                        if (!scrollListTick(all)) return false;       // not on screen yet: keep scrolling
                        if (!scrollUp) { scrollUp = true; resetListScroll(); return false; }   // bottom reached: look upwards too
                        scrollUp = false;
                        int mx = maxCloneNumber(all, label);          // bottom reached and not seen: the newest clone is the one we made
                        int top = Integer.MIN_VALUE; android.graphics.Rect rr = new android.graphics.Rect();
                        for (AccessibilityNodeInfo c : cloneItems(all, label)) { if (cloneNumber(c) != mx) continue; c.getBoundsInScreen(rr); if (rr.top >= top) { top = rr.top; hit = c; } }
                        if (hit == null) { if (++rescans > 25) { toast(label + " clone not found"); done.run(false); return true; } resetListScroll(); return false; }
                        reuseNo = mx; lastCloneNo = mx;
                    }
                    openCard(hit);
                    toast("Opened the SAME " + label + (reuseNo <= 1 ? " clone again (first one, name only)" : " clone again " + reuseNo));
                    deadlineAt = android.os.SystemClock.uptimeMillis() + 45_000;
                    tries = 0; step = 5;
                    return false;
                }
                if (onSearch) { if (++tries == 8) step = 3; return false; }   // button press missed: press again
                AccessibilityNodeInfo pickNode = null;
                int maxNow = maxBefore;
                int bestNo = -1;
                for (AccessibilityNodeInfo c : cloneItems(all, label)) {      // the new clone = a card whose number was NOT in the list before (first clone: just the name = 1, then 2, 3, 4 ...)
                    int cn = cloneNumber(c);
                    if ((cn > maxBefore || !beforeNums.contains(cn)) && cn > bestNo) { bestNo = cn; pickNode = c; }
                }
                if (pickNode != null) maxNow = bestNo;
                if (pickNode == null) {                                       // not on screen: scroll down to the bottom, then back up to the top, then look again
                    if (!scrollListTick(all)) return false;
                    if (!scrollUp) { scrollUp = true; resetListScroll(); return false; }
                    scrollUp = false;
                    if (++rescans > 25) { toast("New " + label + " clone not found"); done.run(false); return true; }   // still being created: look again
                    resetListScroll();
                    return false;
                }
                scrollUp = false;
                openCard(pickNode);
                lastCloneNo = maxNow;
                toast("Opened new " + label + (maxNow <= 1 ? " clone (first one, name only)" : " clone " + maxNow));
                deadlineAt = android.os.SystemClock.uptimeMillis() + 45_000;
                tries = 0; step = 5;
                return false;
            }
            case 5: {                                           // Mako login screen: press "Google"
                if (googleDialogVisible()) { step5Since = 0; loginSince = 0; return false; }   // Google's own chooser / sign-in is on top: NEVER tap by position
                java.util.List<AccessibilityNodeInfo> g = byLabel(all, "Google", true);
                boolean loginScreen = !byLabel(all, "More options", false).isEmpty()
                        || !byLabel(all, "Terms Of Service", false).isEmpty();
                if (!g.isEmpty()) {
                    AccessibilityNodeInfo gn = g.get(0);
                    android.graphics.Rect gr = new android.graphics.Rect();
                    gn.getBoundsInScreen(gr);
                    // 1st try: node click; next tries alternate with a REAL touch on the button (Mako ignores some node clicks)
                    if (googleTaps % 2 == 0 || gr.width() <= 0) clickNode(gn); else tapAt(gr.centerX(), gr.centerY());
                    googleTaps++;
                    toast("Tapped Google");
                    startSigninWait();
                    return false;
                }
                if (cur.equals(pkg) && !loginScreen && !byLabel(all, "Multiple", false).isEmpty()) {          // still on the Multiple App list: the tap on the clone did not open it -> open the SAME clone again (touch / node click alternate)
                    long nw = android.os.SystemClock.uptimeMillis();
                    if (openWaitSince == 0) openWaitSince = nw;
                    if (nw - openWaitSince > 2500 && lastCloneNo > 0) {
                        openWaitSince = 0; reuseNo = lastCloneNo; rescans = 0; tries = 0; resetListScroll(); scrollUp = false; step = 4;
                        toast("Clone did not open - tapping it again");
                    }
                    return false;
                }
                openWaitSince = 0;
                tries++;
                // screen is the Mako login but exposes no "Google" text: tap by position after 3 ticks (otherwise after 15)
                long nowT = android.os.SystemClock.uptimeMillis();
                if (step5Since == 0) step5Since = nowT;
                boolean byPos = loginScreen ? nowT - step5Since >= 1200 : (nowT - step5Since >= 12000 && byLabel(all, "Multiple", false).isEmpty());
                if (byPos) {
                    android.util.DisplayMetrics dm = realDm();
                    float gy = dm.heightPixels * Cfg.pct("google_y");
                    if ("Niko".equalsIgnoreCase(Cfg.targetApp())) {                  // Niko: the Google button sits ~9.7 % of the screen above "More options"
                        for (AccessibilityNodeInfo mo : byLabel(all, "More options", false)) {
                            android.graphics.Rect mr = new android.graphics.Rect();
                            mo.getBoundsInScreen(mr);
                            if (mr.width() > 0) { gy = mr.centerY() - dm.heightPixels * 0.097f; break; }
                        }
                    }
                    tapAt(dm.widthPixels * Cfg.pct("google_x"), gy);
                    googleTaps++; step5Since = 0;
                    toast("Tapped Google (by position)");
                    startSigninWait();
                }
                return false;
            }
            case 6: {                                           // "Checking info…" -> wait for the work-account sign-in screen
                if (!byLabel(all, "Sign in with your work account", false).isEmpty()
                        || !byLabel(all, "Work email", false).isEmpty()) {
                    done.run(true);                              // handleSignIn() now pastes the mail (verified) and presses NEXT
                    return true;
                }
                // Tap once, then CHECK: the tap worked as soon as the Mako login screen is gone (loading / Google page / sign-in).
                // Only if the login screen stays on screen, without a break, for 5 s after the tap, the tap did nothing -> tap again (max 8).
                long nowL = android.os.SystemClock.uptimeMillis();
                boolean loginOn = !byLabel(all, "More options", false).isEmpty() && !byLabel(all, "Google", true).isEmpty();
                if (!loginOn || googleDialogVisible()) { loginSince = 0; return false; }                         // tap worked: never tap again
                if (loginSince == 0) loginSince = Math.max(nowL, lastGoogleTap);
                if (nowL - loginSince > 2200 && googleTaps < 8) { loginSince = 0; step5Since = 0; tries = 0; step = 5; }   // v3.16: was 5 s (Mako often ignores the first tap; every missed tap cost 5 real seconds)
                return false;
            }
            default: return false;
        }
    }

    // ------------------------------------------------------------------ Gender screen: pick Male, press Continue

    private long lastGenderCheck, lastGenderDone, lastAgreeDone, lastServicesTap, lastRewardTap;
    private boolean genderBusy;

    private long lastGenderTap;
    private int servicesTry, genderTry, servicesBlind;

    /** Floating tool running: handles Google terms, Google services, reward popup and Mako's Gender screen. */
    private void maybeHandleGender() {
        if (!OverlayService.running || !OverlayService.autoOn) return;   // only after PLAY, and never after STOP
        long now = android.os.SystemClock.uptimeMillis();
        if (inCheck || now - lastGenderCheck < Math.max(50L, Cfg.ms(120L))) return;   // v3.20: 50 ms floor (was 20): the full scans must not starve the paste chain on the main thread                      // throttle (every action has its own repeat gate, so a new screen is handled at once)
        inCheck = true;
        try { runScreenChecks(now); }
        catch (Throwable ex) {                                                  // a crash in a handler used to be invisible: say it
            if (now - lastErrToast > 4000L) { lastErrToast = now; toast("ERROR in screen check: " + ex + " @ " + (ex.getStackTrace().length > 0 ? ex.getStackTrace()[0].getMethodName() + ":" + ex.getStackTrace()[0].getLineNumber() : "")); }
        }
        finally { inCheck = false; lastGenderCheck = android.os.SystemClock.uptimeMillis(); }   // throttle counts from the END of a pass
    }

    private boolean inCheck;
    private long lastErrToast;

    private void runScreenChecks(long now) {
        if (resetBusy) return;                                                    // deleting the clone / restarting: nothing else runs
        handleSignIn();                                                           // v3.20: mail / password box FIRST (fast detection) - whatever else is on screen waits for the next pass
        if (OverlayService.autoChainAlive()) return;                              // the box fill is running: the heavy full scans below would only slow its retries down
        final boolean agreeBusy = Cfg.on("t_agree") && handleAgree(now);                                   // v3.20: "I agree" right after the box, BEFORE the full screen scan below (fast path: node click at once)
        java.util.List<AccessibilityNodeInfo> wn = allWindowNodes();
        if (bdayHomeWaitUntil != 0 && (homeVisible(wn) || isProfileScreen(wn))) { bdayHomeWaitUntil = 0; bdayPresses = 0; }   // Home / profile is here: the wait is over
        if (!pastLogin) {                                                           // Mako home / profile on screen = signed in: from now on the app is NEVER closed before the code is bound
            boolean homeNow = false;
            homeNow = homeVisible(wn);
            if (homeNow || isProfileScreen(wn)) pastLogin = true;
        }
        if (pastLogin && (bindFieldVisible(wn) || !byLabel(wn, "Cannot be bound", false).isEmpty())) bindDialogAt = now;
        if (pastLogin && guardLeftApp(now)) return;                                 // signed in but the app went away (Home in front) before the bind: open the same clone again
        if (loadingVisible(wn) || !byLabel(wn, "Google services", false).isEmpty()) OverlayService.loadingAlive();   // incl. the spinner on "Google services"      // slow loading is NOT a failure: never restart the account because of it
        if (!cloneLoopActive() && !pastLogin) handleMakoLoginIdle(now);                                    // Mako login in front and no clone step running (user skipped steps): tap Google from here
        if (!pastLogin && Cfg.on("t_error") && handleGoogleError(now)) return;                                       // "Something went wrong": delete clone, start again
        if (!pastLogin && Cfg.on("t_error") && handleAdminBlock(now)) return;                                        // org blocks this account: drop the email, try a new one
        handleFinish(now);                                                        // sign-in done -> pair leaves the pool
        if (Cfg.on("t_stuck")) handleStuck(now);                                                         // "Getting account info" stuck: Back + retry
        if (agreeBusy) return;                                                                          // Google "Welcome" terms: I agree (already handled above)
        if (Cfg.on("t_services") && handleServices(now)) return;                                          // Google services: MORE -> ACCEPT
        if (Cfg.on("t_agree") && handleChooseAccount(now)) return;                                     // "Choose an account" (happens sometimes): tap the pending email's row
        if (Cfg.on("t_props") && handleStraySheet(now)) return;                   // "My Props" (or another unwanted) sheet in front: Back once
        if (handleReward(now)) return;                                            // Newbie Reward popup
        if (Cfg.on("t_gender") && handleBirthday(now)) return;                                              // Birthday (Tigo / Niko): 2000-01-01 -> Confirm
        if (Cfg.on("t_gender")) handleGender(now);                                                        // Gender: Male -> Continue
        birthdayByPicture(now);                                                   // Birthday screen the tool cannot READ: recognised by its PICTURE, arrow pressed
        blindHome(wn, now);                                                       // Home screen the tool cannot READ: after the sign-in, tap the profile icon anyway
        screenDump(wn, now);                                                      // nothing above knew this screen: say what the tool can read here
    }

    /** True when some window other than the launcher / System UI / this tool shows real content (>= 3 nodes): the target app is still on screen. */
    private boolean realAppWindowVisible() {
        try {
            int cnt = 0;
            for (AccessibilityNodeInfo n : allWindowNodes()) {
                String pk = String.valueOf(n.getPackageName());
                if (isRecentsPkg(pk) || pk.toLowerCase().startsWith("com.android.systemui")) continue;
                if (++cnt >= 3) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    /** v3.15: true when the TOP application window belongs to the app (not the launcher / Recents), even if it is a splash or loading screen that gives no readable nodes.
     *  The "active window" can be the launcher for a moment while Tigo loads its Home after Birthday, which used to look like "app thrown out" and closed the app. */
    private boolean appWindowOnTop() {
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws == null) return false;
            for (android.view.accessibility.AccessibilityWindowInfo w : ws) {                  // top-most first
                if (w.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo r = w.getRoot();
                String pk = r == null ? "" : String.valueOf(r.getPackageName());
                if (pk.equals(getPackageName())) continue;                                      // our own tool
                return pk.isEmpty() || !isRecentsPkg(pk);
            }
        } catch (Exception ignored) { }
        return false;
    }

    private long leaveSince, lastLeaveReopen;
    private int leaveReopens;

    /** Signed in, code not bound yet, and the launcher (Home) has been in front for 1.5 s = the app was thrown out (crash / stray Back / gesture).
     *  The SAME clone is opened again (at most 12 times per account, 8 s apart). Nothing is closed and no new clone is made. */
    private boolean guardLeftApp(long now) {
        String ap = activePkg();
        boolean home = !ap.isEmpty() && !ap.equals(getPackageName()) && !ap.toLowerCase().startsWith("com.android.systemui") && isRecentsPkg(ap);
        if (home && (profileBusy || bindDialogSeenRecently() || realAppWindowVisible() || appWindowOnTop())) home = false;   // v3.15: a loading / splash screen with no readable nodes is NOT "the app was left"   // v3.12: Bind running or a real app screen (Mako / dialog / keyboard) is up = the app was NOT left
        if (!home || lastCloneNo <= 0 || inClose) { leaveSince = 0; return false; }
        if (leaveSince == 0) { leaveSince = now; return false; }
        final boolean ag = afterGenderWindow();
        final boolean bw = bdayHomeWaitUntil != 0 && now < bdayHomeWaitUntil;     // v3.14: just after Birthday -> Confirm: give the app time to show Home
        if (now - leaveSince < (bw ? 8000L : ag ? 600L : 1500L) || now - lastLeaveReopen < (bw ? 15_000L : ag ? 2_500L : 8_000L) || leaveReopens >= Cfg.i("leave_retries")) return false;
        leaveSince = 0; lastLeaveReopen = now; leaveReopens++;
        toast("The app was left before the mission was finished - closing it in Recents and opening the same clone again (" + leaveReopens + "/" + Cfg.i("leave_retries") + ")");
        OverlayService.reopenAfterLeave();
        return true;
    }

    private long unclaimedSince, lastUnclaimed, lastBlindTap;
    private int blindTries;

    /** The sign-in is done (Gender / Birthday / Home was seen: pastLogin) but the screen in front is not understood for 4 s (Home that gives no readable texts):
     *  tap the profile icon by its position, a different spot each try, until the profile page shows (then the normal scroll -> Bind chain takes over). */
    private void blindHome(java.util.List<AccessibilityNodeInfo> wn, long now) {
        if (now - lastUnclaimed > 3000L) { unclaimedSince = now; blindTries = 0; }
        lastUnclaimed = now;
        if (!pastLogin || profileBusy || profileScrolled || !Cfg.on("t_profile")) return;
        if (now - unclaimedSince < 4000L) return;                                   // give the normal handlers 4 s first
        if (now - lastPicTap < 4000L) return;                                       // the Birthday arrow was just pressed: wait for the next screen
        if (progressScreenVisible() && !(bdayHomeWaitUntil != 0 && now < bdayHomeWaitUntil && now - bdayConfirmedAt > 4000L)) return;   // stale Birthday / Gender nodes must not block the profile tap
        if (now - lastBlindTap < Cfg.msSafe(1300L)) return;
        lastBlindTap = now;
        toast("Home not readable - tapping the profile icon by position (blind try " + (blindTries + 1) + ")");
        profileTapAt = now;
        tapProfile(wn, blindTries++);
    }

    // ------------------------------------------------------------------ Birthday screen recognised by its PICTURE (works even when the app gives no readable texts)
    private long lastShotAt, lastPicTap, lastShotFail;
    private volatile boolean shotBusy;
    private int picTaps;

    /** Takes a screenshot (Android 11+) and looks for the Birthday screen: a full-width GREY highlight band across the wheels (upper middle) AND the wide
     *  pink-purple arrow pill in the lower part. When both are there, the pill is tapped exactly where it was SEEN. Runs at any time, only while no other handler knows the screen. */
    private void birthdayByPicture(long now) {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        if (shotBusy || now - lastShotAt < 1500L) return;
        lastShotAt = now; shotBusy = true;
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult res) {
                    try {
                        android.graphics.Bitmap hw = android.graphics.Bitmap.wrapHardwareBuffer(res.getHardwareBuffer(), res.getColorSpace());
                        if (hw != null) {
                            android.graphics.Bitmap bm = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                            hw.recycle();
                            if (bm != null) { analysePicture(bm); bm.recycle(); }
                        }
                        try { res.getHardwareBuffer().close(); } catch (Exception ignored) { }
                    } catch (Throwable e) { toast("Picture check error: " + e); }
                    finally { shotBusy = false; }
                }
                @Override public void onFailure(int code) {
                    shotBusy = false;
                    long t = android.os.SystemClock.uptimeMillis();
                    if (t - lastShotFail > 20000L) { lastShotFail = t; toast("Screenshot not possible (code " + code + ") - switch the Accessibility service OFF and ON once"); }
                }
            });
        } catch (Throwable e) { shotBusy = false; }
    }

    private static boolean pinkPx(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        return r > 150 && g < 115 && b > 80 && r - g > 70;
    }

    private static boolean greyPx(int c) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        int lum = (r + g + b) / 3;
        return lum > 42 && lum < 120 && Math.abs(r - g) < 30 && Math.abs(g - b) < 30;
    }

    private void analysePicture(android.graphics.Bitmap bm) {
        final int w = bm.getWidth(), h = bm.getHeight();
        // 1) the grey highlight band across the wheels: look at the far-left strip (the band runs edge to edge)
        int runStart = -1, bestRun = 0, bestStart = -1;
        for (int y = (int) (h * 0.28f); y < (int) (h * 0.52f); y += 2) {
            int hit = 0;
            for (int x = 2; x <= 14; x += 4) if (greyPx(bm.getPixel(Math.min(w - 1, x), y))) hit++;
            if (hit >= 3) { if (runStart < 0) runStart = y; int len = y - runStart; if (len > bestRun) { bestRun = len; bestStart = runStart; } }
            else runStart = -1;
        }
        boolean band = bestRun >= h * 0.03f && bestRun <= h * 0.10f;
        // 2) the wide pink-purple arrow pill in the lower part
        int y1 = -1, y2 = -1, minX = w, maxX = 0;
        for (int y = (int) (h * 0.72f); y < (int) (h * 0.93f); y += Math.max(2, h / 400)) {
            int cnt = 0, lo = w, hi = 0;
            for (int x = 0; x < w; x += Math.max(2, w / 120)) if (pinkPx(bm.getPixel(x, y))) { cnt++; lo = Math.min(lo, x); hi = Math.max(hi, x); }
            if (cnt >= 120 * 0.38f) { if (y1 < 0) y1 = y; y2 = y; minX = Math.min(minX, lo); maxX = Math.max(maxX, hi); }
        }
        boolean pill = y1 >= 0 && (y2 - y1) >= h * 0.03f && (y2 - y1) <= h * 0.10f && (maxX - minX) >= w * 0.45f;
        if (!(band && pill)) return;                                            // not the Birthday screen (the Gender screen has the pill but no grey band)
        final float cx = (minX + maxX) / 2f, cy = (y1 + y2) / 2f;
        final long now = android.os.SystemClock.uptimeMillis();
        if (now - lastPicTap < 1400L) return;
        lastPicTap = now;
        final int k = picTaps++;
        final float jx = cx + ((k % 3) - 1) * w * 0.03f, jy = cy + (((k / 3) % 3) - 1) * h * 0.008f;     // each try a little different, still inside the pill
        pastLogin = true;
        toast("BIRTHDAY screen recognised by picture - arrow seen at " + Math.round(cx) + "," + Math.round(cy) + "px (try " + (k + 1) + ")");
        android.graphics.Path path = new android.graphics.Path();
        path.moveTo(jx, safeY(jy));
        dispatchG(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                strokeOf(path, 0, Cfg.i("tap_ms") + (k % 3) * 70)).build(), null, null);
        toast("TAP at " + posTxt(jx, jy));
    }

    private long lastDump;
    /** Shown when NO handler recognised the screen (every 6 s): package, number of readable items, and their texts - so a screen that the tool cannot read is easy to see and fix. */
    private void screenDump(java.util.List<AccessibilityNodeInfo> wn, long now) {
        if (now - lastDump < 6000L || now - lastPicTap < 5000L) return;
        try {
            if (progressScreenVisible() || errorOrBlockVisibleQuick(wn)) return;
            lastDump = now;
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            android.graphics.Rect r = new android.graphics.Rect();
            String appPkg = "-"; int appItems = 0;
            for (AccessibilityNodeInfo n : wn) {
                if (!n.isVisibleToUser()) continue;
                String np = String.valueOf(n.getPackageName());
                if (np.startsWith("com.android.systemui") || np.startsWith("com.vivo") || np.contains("launcher") || np.startsWith("android")) continue;   // phone's own bars: not the app
                appItems++; if (appPkg.equals("-")) appPkg = np;
                String t = n.getText() != null ? n.getText().toString().trim() : "";
                if (t.isEmpty() && n.getContentDescription() != null) t = "(d)" + n.getContentDescription().toString().trim();
                if (t.isEmpty()) continue;
                if (shown++ >= 10) break;
                n.getBoundsInScreen(r);
                sb.append(t.length() > 16 ? t.substring(0, 16) : t).append('@').append(Math.round(r.centerY() * 100f / realDm().heightPixels)).append("% ");
            }
            toast("UNKNOWN SCREEN  app=" + appPkg + "  app items=" + appItems + " (all windows " + wn.size() + ")  texts: " + (sb.length() == 0 ? "NONE readable in the app" : sb.toString()));
        } catch (Exception ignored) { }
    }

    private boolean errorOrBlockVisibleQuick(java.util.List<AccessibilityNodeInfo> wn) {
        try { return googleErrorVisible(wn) || adminBlockVisible(wn); } catch (Exception e) { return false; }
    }

    /** Google's account chooser / work sign-in screens are on top of (or instead of) the Mako login: the "Google" button must not be tapped then. */
    private boolean googleDialogVisible() {
        try {
            java.util.List<AccessibilityNodeInfo> a = allWindowNodes();
            return !byLabel(a, "Choose an account", false).isEmpty() || !byLabel(a, "Add another account", false).isEmpty()
                    || !byLabel(a, "Work email", false).isEmpty() || !byLabel(a, "Sign in with your work account", false).isEmpty();
        } catch (Exception e) { return false; }
    }

    /** true while a screen the handlers are working through is on screen (Google services, I agree, Gender, Newbie Reward, Mako home / profile,
     *  "Checking info"). Used so the app is NEVER closed from Recents while the sign-in is clearly still moving forward. */
    boolean progressScreenVisible() {
        try {
            java.util.List<AccessibilityNodeInfo> a = allWindowNodes();
            if (a.size() < 3) return false;
            return !byLabel(a, "Google services", false).isEmpty() || !byLabel(a, "I agree", true).isEmpty()
                    || loadingVisible(a) || !byLabel(a, "Newbie Reward", false).isEmpty()
                    || homeVisible(a) || isProfileScreen(a)
                    || (!byLabel(a, "Male", true).isEmpty() && !byLabel(a, "Female", true).isEmpty())
                    || birthdayVisible(a);
        } catch (Exception e) { return false; }
    }

    /** Google's slow-loading screens: "Checking info" and "Getting account info". The tool just waits on them. */
    private boolean loadingVisible(java.util.List<AccessibilityNodeInfo> all) {
        return !byLabel(all, "Checking info", false).isEmpty() || !byLabel(all, "Getting account info", false).isEmpty();
    }

    private boolean sawPass;
    private long clearSince;
    /** After the password screen is gone, wait this long (real time) for a next screen before calling the sign-in finished.
     *  "Checking info" can last 20-60 s and its text is not always readable, so 6 s was far too short. */
    private static final long FINISH_GRACE_MS = 60_000L;

    /** STOP pressed: forget half-finished state so the next PLAY starts clean. */
    void resetAuto() {
        OverlayService.restoreAfterDrag();
        sawPass = false; clearSince = 0; errBacks = 0; errRestarts = 0; nextRetries = 0;
        genderBusy = false; genderStage = 0;
        leaveSince = 0; lastLeaveReopen = 0; leaveReopens = 0;
        lastCloneNo = 0; pastLogin = false; bindRetryToken++; profileBusy = false; bindRetries = 0;   // STOP / mission over: forget the bind retry too
        profileScrolled = false; profileTries = 0; profileRound = 0; profileTapAt = 0; lastProfileTap = 0; lastHomeSeen = 0;      // nothing of the finished account may leak into the next one
        rewardSeen = false; rewardTry = 0; popupGoneAt = 0; strayBacks = 0; alreadyBoundAt = 0; confirmMiss = 0;
        genderMaleTaps = 0; genderBlind = 0; genderTry = 0; servicesTry = 0; servicesBlind = 0;
        bdayConfirmedAt = 0; bdayHomeWaitUntil = 0; bdayPresses = 0; bdayProfileTries = 0; bdayDoneThisAccount = false;
    }

    /** The pair stays in the tool's stock until Google's sign-in is really finished: the password screen was shown and then
     *  went away for good (a later screen such as I agree / Google services / Gender appeared, or 6 s with no sign-in screen). */
    private void handleFinish(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3) return;
        boolean pass = passQuick();                                              // v3.20: same wider password-screen test as the box fill
        if (pass) { sawPass = true; clearSince = 0; return; }
        if (!sawPass) return;
        boolean busy = (!byLabel(all, "Forgot email", false).isEmpty() && !byLabel(all, "Create account", false).isEmpty())
                || loadingVisible(all)
                || googleErrorVisible(all);                                       // error screen is NOT a finished sign-in
        if (busy) { clearSince = 0; return; }
        boolean next = !byLabel(all, "I agree", true).isEmpty() || !byLabel(all, "Google services", false).isEmpty()
                || !byLabel(all, "Newbie Reward", false).isEmpty() || homeVisible(all)
                || (!byLabel(all, "Male", true).isEmpty() && !byLabel(all, "Female", true).isEmpty())
                || birthdayVisible(all);
        if (clearSince == 0) clearSince = now;
        if (next || now - clearSince > FINISH_GRACE_MS) {
            sawPass = false; clearSince = 0; errBacks = 0; errRestarts = 0;     // a sign-in worked: the error-retry budget is full again
            OverlayService.finishStock();
            toast("Sign-in done - pair removed from the pool");
        }
    }

    // ------------------------------------------------------------------ Google "Something went wrong": Back + retry, then close app + new clone

    private static int maxBack() { return Cfg.i("back_retries"); }       // Back + same mail/pass, this many times
    private static int maxRestarts() { return Cfg.i("app_restarts"); }   // then: close app + new clone, this many times in a row

    private volatile boolean resetBusy;
    private long errSince, lastErrAct, lastErrSeen;
    private int errBacks, errRestarts;

    /** "Something went wrong - There was a problem communicating with Google servers - Try again later." */
    private boolean googleErrorVisible(java.util.List<AccessibilityNodeInfo> all) {
        return !byLabel(all, "communicating with Google servers", false).isEmpty()
                || (!byLabel(all, "Something went wrong", false).isEmpty() && !byLabel(all, "Try again later", false).isEmpty())
                || retryNextVisible(all);
    }

    /** Variant "Something went wrong - Sorry, something went wrong there. Try again." with a NEXT button: pressing NEXT retries the same mail. */
    private boolean retryNextVisible(java.util.List<AccessibilityNodeInfo> all) {
        if (byLabel(all, "Something went wrong", false).isEmpty()) return false;
        for (AccessibilityNodeInfo n : byLabel(all, "Next", true)) if (n.isVisibleToUser()) return true;
        return false;
    }

    private int nextRetries;

    /** Error screen on for 1.5 s. The pair stays in the tool's stock the whole time.
     *  1-3: press Back, the sign-in screens are filled again with the SAME mail/pass.
     *  After that: close the app from Recents, open Multiple App, make a NEW clone and sign in again with the same pair. */
    private boolean handleGoogleError(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 2) return false;
        if (!googleErrorVisible(all)) {
            errSince = 0;
            if (lastErrSeen != 0 && now - lastErrSeen > 90_000) { errBacks = 0; nextRetries = 0; lastErrSeen = 0; }   // it moved on: fresh budget
            return false;
        }
        lastErrSeen = now;
        if (retryNextVisible(all) && nextRetries < 8) {                                    // "Sorry, something went wrong there. Try again." + NEXT: press NEXT, same mail/pass again
            if (errSince == 0) errSince = now;
            if (now - errSince < 1500L) return true;                                       // short pause, then NEXT
            if (now - lastErrAct < 3000L) return true;
            lastErrAct = now; errSince = 0;
            sawPass = false; clearSince = 0; passShown = false; signinShown = false;      // refill the SAME mail/pass from the stock
            stuckSince = 0; stuckSeen = 0; stuckRetries = 0;
            tapNext(nextRetries % 3);
            nextRetries++;
            toast("Google error - pressed NEXT, same mail again (" + nextRetries + "/8)");
            return true;
        }
        if (errSince == 0) errSince = now;
        if (now - errSince < 15_000L) return true;                                         // must stay on screen 15 s (real time): could be a flash / slow net
        if (now - lastErrAct < 25_000L) return true;                                       // give the last action plenty of time to work
        lastErrAct = now;
        errSince = 0;
        sawPass = false; clearSince = 0; passShown = false; signinShown = false;  // not finished: refill from the stock
        stuckSince = 0; stuckSeen = 0; stuckRetries = 0;
        if (agreedOnce && !pastLogin) { errBacks = maxBack(); forceStopNext = true; }     // error after I agree: no Back retries - Force stop, same clone
        if (errBacks < maxBack()) {
            errBacks++;
            nav(GLOBAL_ACTION_BACK);
            toast("Google error - Back, same mail/pass again (" + errBacks + "/" + maxBack() + ")");
            return true;
        }
        if (errRestarts >= maxRestarts()) {
            toast("Google error again after " + maxRestarts() + " app restarts - stopped. Check the internet, then press PLAY.");
            return true;
        }
        errRestarts++;
        errBacks = 0;
        resetBusy = true;
        toast("Still failing - closing the app, new clone (" + errRestarts + "/" + maxRestarts() + ")");
        OverlayService.onGoogleError();
        return true;
    }

    /** Stops every screen handler and forgets the half-finished sign-in state before the app is closed and the same clone is reopened. */
    void beginReset() {
        resetBusy = true;
        sawPass = false; clearSince = 0; passShown = false; signinShown = false;
        stuckSince = 0; stuckSeen = 0; stuckRetries = 0; errSince = 0;
    }

    /** Called by OverlayService when it could not start the restart (so the other handlers may run again). */
    void errorResetFinished() { resetBusy = false; }

    private long adminSince, lastAdminAct;

    /** Google's "Couldn't sign you in / Your sign-in settings don't meet your organization's 2-Step Verification policy"
     *  screen. Unlike "Something went wrong", retrying with the SAME email never helps - the org has blocked it - so
     *  this email is dropped from the pool for good and a brand-new account is started with the next one. */
    private boolean adminBlockVisible(java.util.List<AccessibilityNodeInfo> all) {
        return !byLabel(all, "Couldn't sign you in", false).isEmpty()
                && (!byLabel(all, "2-Step Verification", false).isEmpty() || !byLabel(all, "Contact your admin", false).isEmpty());
    }

    private int adminTries;
    private boolean adminDropped;

    /** Org-policy block: this mail is dead. Drop it, press TRY AGAIN (back to Google's sign-in screen) and the next mail is entered there
     *  (handleSignIn: COPY MAIL / PASTE / NEXT). No app restart. If TRY AGAIN does not get us off this screen after 3 presses,
     *  fall back to closing the app and opening the SAME clone with the next mail. */
    private boolean handleAdminBlock(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 2) return false;
        if (!adminBlockVisible(all)) { adminSince = 0; adminTries = 0; adminDropped = false; return false; }
        if (adminSince == 0) { adminSince = now; return true; }                   // could be a flash while loading
        if (now - adminSince < Cfg.msLoad(1500L)) return true;
        if (now - lastAdminAct < Cfg.msLoad(4000L)) return true;                       // give the last action time to work
        lastAdminAct = now;
        sawPass = false; clearSince = 0; passShown = false; signinShown = false;
        stuckSince = 0; stuckSeen = 0; stuckRetries = 0;
        errBacks = 0; errSince = 0; lastErrSeen = 0;                               // this is not the "Something went wrong" budget
        if (!adminDropped) {
            adminDropped = true;
            toast("Blocked by the organization's policy - this email is skipped");
            if (!OverlayService.dropBlockedMail()) return true;                    // pool empty: tool stopped
        }
        if (adminTries < 3) {
            for (AccessibilityNodeInfo n : byLabel(all, "Try again", true)) {
                if (!n.isVisibleToUser()) continue;
                press(n, adminTries, 0);                                           // node click, then real taps
                adminTries++;
                toast("Tapped TRY AGAIN - next email");
                return true;
            }
            adminTries++;                                                          // button not readable: count the try, fall back soon
            return true;
        }
        resetBusy = true;                                                          // TRY AGAIN did not work: close the app, same clone, next mail
        adminSince = 0; adminTries = 0;
        OverlayService.onAdminBlocked();
        return true;
    }

    /** Opens Recents, FINDS the card of "Multiple App" / "Mako" (by its title) and swipes exactly that card away, then goes Home.
     *  It never swipes a blind spot: if the card is not on screen it scrolls Recents to look for it, and if it is really not
     *  there (already closed) it closes nothing and just goes Home - so the card of any other app is never removed. */
    // ------------------------------------------------------------------ RESUME: carry on from whatever screen is in front

    static final int RESUME_HANDLERS = 0,     // a known Google / Mako screen is in front: the screen handlers just carry on from here
                     RESUME_CLONE_APP = 1,    // Multiple App / Clone Master is in front: the caller continues the clone flow
                     RESUME_STARTED = 2,      // the Mako login screen is in front: the Google step was started here ({@code cb} reports the result)
                     RESUME_UNKNOWN = 3;      // nothing known on screen: the caller opens the clone app like PLAY does (nothing is closed)

    /** Screens that one of the handlers (sign-in, agree, services, gender, reward, profile, bind, errors ...) knows how to work on. */
    private boolean knownScreen(java.util.List<AccessibilityNodeInfo> all) {
        return progressScreenVisible() || googleDialogVisible() || googleErrorVisible(all) || adminBlockVisible(all) || strayVisible(all)
                || shown(all, "Video Resolution") || !byLabel(all, "Email or phone", false).isEmpty()
                || !byLabel(all, "Show password", false).isEmpty() || !byLabel(all, "Forgot password", false).isEmpty()
                || !byLabel(all, "Create account", false).isEmpty();
    }

    /** RESUME button: forgets every half-finished step (but NOT the clone number, the pair in stock or the pool), looks at the screen that is
     *  in front RIGHT NOW and carries on from there. Nothing is closed or restarted. Works on any of the interfaces (clone app list / add screen,
     *  Mako login, Google sign-in, I agree, Google services, Gender, reward popup, home, profile, Bind dialog ...). */
    int resumeFromScreen(final String label, final String pkg, final Done cb) {
        if (pkg != null) cloneAppPkg = pkg;
        cancelClose();                                         // a close that was running ends
        cancelFind();                                          // an old clone / open loop ends
        resetBusy = false; errSince = 0; errBacks = 0; errRestarts = 0; lastErrSeen = 0; lastErrAct = 0;
        adminSince = 0; adminTries = 0; adminDropped = false;
        stuckSince = 0; stuckSeen = 0; stuckRetries = 0;
        sawPass = false; clearSince = 0; passShown = false; signinShown = false;
        genderBusy = false; genderStage = 0; profileBusy = false; profileScrolled = false; alreadyBoundAt = 0; confirmMiss = 0;
        rewardSeen = false; rewardTry = 0; profileTries = 0; profileRound = 0; popupGoneAt = 0; lastProfileTap = 0; profileTapAt = 0; lastHomeSeen = 0; strayBacks = 0;
        bindRetryToken++;
        pastLogin = false;                                     // the screen checks work it out again from what is on screen

        java.util.List<AccessibilityNodeInfo> act = allNodes();
        String cur = act.isEmpty() ? "" : String.valueOf(act.get(0).getPackageName());
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();

        // 1) the Bind dialog is open: put the Mother code in (if it is not there yet) and press Confirm
        boolean bindDialog = !byLabel(all, "Cannot be bound", false).isEmpty()
                || (bindFieldVisible(all) && (!byLabel(all, "Confirm", true).isEmpty() || !byLabel(all, "Bind", true).isEmpty()));
        if (bindDialog) {
            pastLogin = true; profileScrolled = true; profileBusy = true;
            toast("Resume: Bind dialog is open - continuing");
            final String code = Codes.mother(this);
            if (!code.isEmpty() && fieldHasText(code)) tapBindConfirm(0); else fillBindCode(0);
            return RESUME_HANDLERS;
        }
        // 2) Mako login screen (Google button): continue with the Google tap
        boolean makoLogin = !byLabel(all, "More options", false).isEmpty() && !byLabel(all, "Google", true).isEmpty() && !googleDialogVisible();
        if (makoLogin) {
            masterMode = Cfg.cloneMaster();
            toast("Resume: Mako login screen - continuing with Google");
            runClone(label, pkg, cb, lastCloneNo, 5);
            return RESUME_STARTED;
        }
        // 3) any other Google / Mako screen the handlers know (checked BEFORE the clone app: the Mako clone runs inside it)
        if (knownScreen(all)) {
            toast("Resume: continuing from this screen");
            return RESUME_HANDLERS;
        }
        // 4) the clone app itself (list / add screen)
        if (pkg != null && cur.equals(pkg)) return RESUME_CLONE_APP;
        return RESUME_UNKNOWN;
    }

    private volatile int closeToken;
    private volatile boolean inClose;          // a close (Recents / Force stop) is running
    private volatile boolean closeGesture;     // the gesture being dispatched belongs to the close itself
    private String closeModeNow = Cfg.CLOSE_BOTH;

    boolean isClosing() { return inClose; }

    /** STOP pressed: a close that is still running must end (it would otherwise go on pressing buttons). */
    void cancelClose() { closeToken++; inClose = false; resetBusy = false; OverlayService.hideForClose(false); }

    /** Closes Multiple App / Clone Master the way the Settings page says (Close method):
     *  recents = swipe its card away (never Force stop), force = Force stop until the button is greyed out, both = Recents first, Force stop if Recents fails.
     *  Always ends: a hard 2-minute limit calls {@code done0} even if a screen never appeared, so the tool can never hang here. */
    void closeAppViaRecents(final Done done0) {
        OverlayService.hideForClose(true);
        final int token = ++closeToken;
        inClose = true; resetBusy = true;                                         // while Recents / Force stop are worked NO other handler may tap, click or swipe (they hit the Recents screen and opened other apps)
        cancelFind(); bindRetryToken++;
        final boolean[] fin = {false};
        final Done done = ok -> { if (fin[0]) return; fin[0] = true; inClose = false; resetBusy = false; OverlayService.hideForClose(false); done0.run(ok); };
        h.postDelayed(() -> {                                                     // safety net (real time): never stay stuck in the close
            if (fin[0] || token != closeToken) return;
            closeToken++;
            resetBusy = false;
            toast("Closing took too long - going on");
            nav(GLOBAL_ACTION_HOME);
            done.run(true);
        }, 120_000L);
        closeModeNow = Cfg.closeMode();
        recentsLastX = -1; recentsLastY = -1; recentsSame = 0; recentsReopen = 0; forceTried = false; blindDone = false;
        try { preClosePkg = activePkg(); } catch (Exception e) { preClosePkg = ""; }   // the app that was in front = the newest Recents card
        nav(GLOBAL_ACTION_HOME);                                  // 1) Home first (leave the app that was running)
        final boolean forceFirst = Cfg.CLOSE_FORCE.equals(closeModeNow) || (forceStopNext && Cfg.CLOSE_BOTH.equals(closeModeNow));
        forceStopNext = false;
        postS(() -> {
            if (token != closeToken) { resetBusy = false; OverlayService.hideForClose(false); return; }
            if (forceFirst) {                                                      // Force stop straight away (App info > Force stop > OK), no Recents
                forceTried = true;
                toast("Force stop - " + Cfg.cloneApp());
                forceStopSure(() -> recentsGoHome(token, done));
                return;
            }
            if (Cfg.CLOSE_KILL.equals(closeModeNow)) { killClose(token, done); return; }   // Close method "Kill": no Recents, no App info, no taps at all
            nav(GLOBAL_ACTION_RECENTS);                           // 2) then open Recents
            if (Cfg.CLOSE_ALL.equals(closeModeNow)) { postS(() -> closeAllStep(token, 0, done), 1000); return; }   // Close all (Email Pool's own card must be LOCKED)
            postS(() -> recentsStep(token, 0, 0, 0, done), 750);                  // 3) remove every Multiple App / Clone Master / Mako card
        }, 450);
    }

    private String preClosePkg = "";
    private boolean blindDone;

    /** The Recents card title can not be read on many phones. Then the NEWEST card (the app that was in front just before Home) is flicked UP, once.
     *  Only when that app was really the clone app / one of its clones (never this tool, the launcher, System UI or Settings). */
    private boolean blindFlickAllowed() {
        String p = preClosePkg == null ? "" : preClosePkg;
        if (p.isEmpty() || p.equals(getPackageName()) || isRecentsPkg(p)) return false;
        String l = p.toLowerCase();
        if (l.equals("android") || l.startsWith("com.android.settings") || l.contains("packageinstaller") || l.contains("permissioncontroller")) return false;
        return true;
    }

    /** Screen rect of the app's live window inside Recents (null = the app's window is not visible there). */
    private android.graphics.Rect appWindowInRecents() {
        scanAt = 0;
        android.graphics.Rect best = null; long ba = 0;
        for (AccessibilityNodeInfo n : allWindowNodes()) {
            if (!preClosePkg.equals(String.valueOf(n.getPackageName()))) continue;
            android.graphics.Rect r = new android.graphics.Rect();
            n.getBoundsInScreen(r);
            long a = (long) r.width() * r.height();
            if (a > ba) { ba = a; best = r; }
        }
        return best;
    }

    /** Title unreadable: flick the newest card UP, then LOOK whether the app's window is gone from Recents. Not gone = try the next way
     *  (fast flick, slower drag, finger-like hold + drag, dismiss action), at the end Force stop (Close method Both). Every way goes UP only. */
    private void blindFlick(final int token, final int attempt, final Done done) {
        if (token != closeToken) { resetBusy = false; OverlayService.hideForClose(false); return; }
        final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        final android.graphics.Rect win = appWindowInRecents();
        if (attempt > 0 && win == null) { recentsGoHome(token, done); return; }          // gone: the card was removed
        if (attempt >= 5) { toast("Recents: card would not go - " + attempt + " ways tried"); recentsFallback(token, done); return; }
        android.graphics.Rect card = new android.graphics.Rect((int) (dm.widthPixels * 0.17f), (int) (dm.heightPixels * 0.17f), (int) (dm.widthPixels * 0.86f), (int) (dm.heightPixels * 0.75f));
        if (win != null && win.width() > dm.widthPixels * 0.3f && win.width() < dm.widthPixels * 0.9f && win.height() < dm.heightPixels * 0.9f
                && win.centerX() > dm.widthPixels * 0.15f && win.centerX() < dm.widthPixels * 0.85f) card = new android.graphics.Rect(win);
        final float x = card.centerX() + (attempt % 2 == 1 ? card.width() * 0.12f : 0f);
        final float sy = card.top + card.height() * 0.65f;
        final float ey = Math.max(1f, dm.heightPixels * 0.005f);
        final Runnable next = () -> blindFlick(token, attempt + 1, done);
        if (attempt == 0) {                                                           // way 1: like a person
            humanDragUp(card, x, card.top + card.height() * 0.55f, dm, next);
            return;
        }
        if (attempt == 3) {                                                           // way 4: press, hold, drag up like a real finger
            slowDragUp(card, x, sy, dm, next);
            return;
        }
        if (attempt == 4) {                                                           // way 5: ask the window to dismiss itself
            for (AccessibilityNodeInfo n : allWindowNodes()) {
                if (!preClosePkg.equals(String.valueOf(n.getPackageName()))) continue;
                if (dismissViaNode(n)) break;
            }
            postS(next, 900);
            return;
        }
        android.graphics.Path bp = new android.graphics.Path();
        bp.moveTo(x, sy); bp.lineTo(x, ey);
        final long dur = attempt == 0 ? 130 : attempt == 1 ? 260 : 420;
        toast("Recents: flick UP " + (attempt + 1) + "/5 at " + posTxt(x, sy) + ", " + pushTxt(sy, ey, dm));
        boolean ok = dispatchC(new android.accessibilityservice.GestureDescription.Builder().addStroke(strokeOf(bp, 0, dur)).build(),
                new GestureResultCallback() {
                    @Override public void onCompleted(android.accessibilityservice.GestureDescription d) { postS(next, 900); }
                    @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { postS(next, 900); }
                }, null);
        if (!ok) postS(next, 900);
    }

    /** Close method "Kill": the app is already in the background (Home was pressed), so Android's killBackgroundProcesses ends it.
     *  Nothing on the screen is touched. Repeated 3 times because a clone app may restart its own process for a moment. */
    private void killClose(final int token, final Done done) {
        final java.util.LinkedHashSet<String> pkgs = new java.util.LinkedHashSet<>();
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            android.content.Intent q = new android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER);
            for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
                if (getPackageName().equals(ri.activityInfo.packageName)) continue;
                if (String.valueOf(ri.loadLabel(pm)).trim().equalsIgnoreCase(Cfg.cloneApp())) { pkgs.add(ri.activityInfo.packageName); break; }
            }
        } catch (Exception ignored) { }
        if (cloneAppPkg != null && !cloneAppPkg.equals(getPackageName())) pkgs.add(cloneAppPkg);
        if (blindFlickAllowed()) pkgs.add(preClosePkg);                           // the app that was in front just before Home (never this tool / launcher / System UI / Settings)
        if (pkgs.isEmpty()) { toast("Kill: " + Cfg.cloneApp() + " not found"); recentsGoHome(token, done); return; }
        final android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        final int[] round = {0};
        postS(new Runnable() {
            @Override public void run() {
                if (token != closeToken) { resetBusy = false; OverlayService.hideForClose(false); return; }
                for (String p : pkgs) { try { am.killBackgroundProcesses(p); } catch (Exception ignored) { } }
                if (round[0] == 0) toast("Kill: " + pkgs + " closed in the background");
                if (++round[0] >= 3) { recentsGoHome(token, done); return; }
                postS(this, 1200);
            }
        }, 1000);                                                                 // let the app reach the background first
    }

    /** Close method "Close all": presses the "Close all" / "Clear all" button of Recents. Email Pool's own card must be LOCKED in Recents
     *  (lock icon on the card), otherwise Android closes this tool too. Checks that the app's window is gone; if not, tries again, then
     *  falls back to flicking the card up. */
    private void closeAllStep(final int token, final int tries, final Done done) {
        if (token != closeToken) { resetBusy = false; OverlayService.hideForClose(false); return; }
        final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        if (!recentsOpen()) {                                                     // Recents is gone (nothing left to close, or it never opened)
            if (tries == 0) { nav(GLOBAL_ACTION_HOME); postS(() -> { nav(GLOBAL_ACTION_RECENTS); postS(() -> closeAllStep(token, 1, done), 1200); }, 700); return; }
            recentsGoHome(token, done);
            return;
        }
        if (tries > 0 && appWindowInRecents() == null) { recentsGoHome(token, done); return; }   // the app is gone from Recents
        if (tries >= 4) { toast("Close all did not remove the app - flicking the card up"); blindFlick(token, 0, done); return; }
        AccessibilityNodeInfo btn = null;
        scanAt = 0;
        for (AccessibilityNodeInfo n : allWindowNodes()) {
            if (!isRecentsPkg(String.valueOf(n.getPackageName())) || isField(n)) continue;
            String id = n.getViewIdResourceName();
            if (labelIs(n, "Close all", true) || labelIs(n, "Clear all", true) || labelIs(n, "Close all apps", true) || labelIs(n, "Clear all apps", true)
                    || (id != null && (id.endsWith("clear_all") || id.endsWith("clear_all_button")))) { btn = n; break; }
        }
        final Runnable again = () -> closeAllStep(token, tries + 1, done);
        if (btn != null) {
            toast("Recents: pressing Close all (" + (tries + 1) + ")");
            clickNode(btn);
            postS(again, 1300);
            return;
        }
        // button not readable: tap where it sits on most phones (bottom centre, just above the navigation bar)
        float x = dm.widthPixels * 0.5f, y = dm.heightPixels * (tries % 2 == 0 ? 0.89f : 0.84f);
        toast("Recents: Close all not readable - tapping " + posTxt(x, y));
        android.graphics.Path p = new android.graphics.Path();
        p.moveTo(x, y);
        boolean ok = dispatchC(new android.accessibilityservice.GestureDescription.Builder().addStroke(strokeOf(p, 0, Cfg.i("tap_ms"))).build(),
                new GestureResultCallback() {
                    @Override public void onCompleted(android.accessibilityservice.GestureDescription d) { postS(again, 1300); }
                    @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { postS(again, 1300); }
                }, null);
        if (!ok) postS(again, 1300);
    }

    private float recentsLastX = -1, recentsLastY = -1;
    private int recentsSame, recentsReopen;
    private boolean forceTried;

    /** Recents could not be cleaned (card not found / not removable / Recents would not open): Force stop is the fallback in EVERY such case. */
    private void recentsFallback(final int token, final Done done) {
        if (forceTried) { recentsGoHome(token, done); return; }
        if (!Cfg.CLOSE_BOTH.equals(closeModeNow)) {                               // "Recents" only: the user does not want Force stop
            toast("Recents could not close the app (Close method = Recents)");
            recentsGoHome(token, done);
            return;
        }
        forceTried = true;
        toast("Recents did not work - using Force stop");
        forceStopSure(() -> recentsGoHome(token, done));
    }
    private AccessibilityNodeInfo recentNode;

    /** Asks the card (or one of its parents) to dismiss itself - works on phones where the swipe gesture is ignored. */
    private boolean dismissViaNode(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo x = n;
        for (int i = 0; x != null && i < 8; i++, x = x.getParent()) {
            try { if (x.performAction(AccessibilityNodeInfo.ACTION_DISMISS)) return true; } catch (Exception ignored) { }
        }
        return false;
    }

    /** Real time (NOT scaled by the speed) between Home after a close and the next launch: a card swiped from Recents / a killed app needs
     *  this long to really die, a launch sent while it is still dying is silently dropped by many phones (Vivo, Oppo ...). */
    private static final long AFTER_CLOSE_MS = 1800L;

    private void recentsGoHome(final int token, final Done done) {
        nav(GLOBAL_ACTION_HOME);
        final int g = stopGen;
        h.postDelayed(() -> {
            if (g != stopGen) return;                                             // STOP pressed meanwhile
            resetBusy = false;
            if (token == closeToken) done.run(true); else OverlayService.hideForClose(false);
        }, AFTER_CLOSE_MS);
    }

    /** One step of the Recents clean-up: find the card -> swipe it; not visible -> scroll / wait; give up -> Home. */
    private void recentsStep(final int token, final int looks, final int scrolls, final int closed, final Done done) {
        if (token != closeToken) { resetBusy = false; OverlayService.hideForClose(false); return; }   // STOP pressed
        scanAt = 0;                                                               // force a fresh scan of the Recents screen
        final android.graphics.Rect card = findRecentCard();
        final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        if (card != null) {
            if (closed >= 15) { recentsGoHome(token, done); return; }             // safety: never loop forever
            float x = Math.max(dm.widthPixels * 0.1f, Math.min(card.centerX(), dm.widthPixels * 0.9f));
            float y = Math.max(dm.heightPixels * 0.2f, Math.min(card.centerY(), dm.heightPixels * 0.8f));
            // same card still at the same place as the last try = the last swipe did not remove it: try another way
            if (Math.abs(x - recentsLastX) < 25 && Math.abs(y - recentsLastY) < 25) recentsSame++; else recentsSame = 0;
            recentsLastX = x; recentsLastY = y;
            if (recentsSame >= 6) {
                recentsFallback(token, done);
                return;
            }
            final Runnable again = () -> recentsStep(token, 0, 0, closed + 1, done);   // next card (Multiple App + several Mako clones)
            if (recentsSame == 1) {                                               // way 2: ask the card to dismiss itself
                if (recentNode != null && dismissViaNode(recentNode)) { postS(again, 450); return; }
            }
            if (recentsSame == 4) {                                               // way 5 (last resort): Force Stop "Multiple App"
                // Never "Close all": that would also kill this tool. Force stop only touches Multiple App (+ its Mako clones).
                recentsFallback(token, done);
                return;
            }
            if (recentsSame == 3) {                                               // way 4: slow real "finger drag" (press, move, hold, release)
                slowDragUp(card, x, y, dm, again);
                return;
            }
            if (recentsSame == 0) { humanDragUp(card, x, y, dm, again); return; }   // way 1: like a person - press the card, hold, push it up
            android.graphics.Path p = new android.graphics.Path();
            long dur; 
            if (recentsSame == 2) {                                               // way 3: short fast flick from the upper part of the card
                float sy = Math.max(card.top + 10f, Math.min(y, card.top + card.height() * 0.3f));
                p.moveTo(x, sy); p.lineTo(x, Math.max(1f, dm.heightPixels * 0.005f)); dur = 100;
                toast("Recents: short flick at " + posTxt(x, sy) + ", " + pushTxt(sy, Math.max(1f, dm.heightPixels * 0.005f), dm));
            } else {                                                              // way 1: FAST flick up from inside the card (lower half, to the top edge): launchers dismiss on speed, not on distance
                float fy = Math.max(dm.heightPixels * 0.40f, Math.min(y + card.height() * 0.15f, dm.heightPixels * 0.72f));
                if (card.height() < dm.heightPixels * 0.1f) fy = Math.max(dm.heightPixels * 0.40f, Math.min(y + dm.heightPixels * 0.15f, dm.heightPixels * 0.72f));   // only a small aim point known: go well below the title
                p.moveTo(x, fy); p.lineTo(x, Math.max(1f, dm.heightPixels * 0.005f)); dur = 110;
                toast("Recents: flick on the card at " + posTxt(x, fy) + ", " + pushTxt(fy, Math.max(1f, dm.heightPixels * 0.005f), dm));
            }
            boolean ok = dispatchC(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                    strokeOf(p, 0, dur)).build(),
                    new GestureResultCallback() {
                        @Override public void onCompleted(android.accessibilityservice.GestureDescription d) { postS(again, 450); }
                        @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { postS(again, 450); }
                    }, null);
            if (!ok) recentsFallback(token, done);
            return;
        }
        if (!recentsOpen()) {                                                     // Recents is NOT on screen: never swipe / scroll blindly, open it again
            if (recentsReopen++ < 2) {
                nav(GLOBAL_ACTION_HOME);
                postS(() -> { nav(GLOBAL_ACTION_RECENTS); postS(() -> recentsStep(token, 0, scrolls, closed, done), 1500); }, 800);
                return;
            }
            recentsFallback(token, done);
            return;
        }
        if (looks < (closed > 0 ? 1 : 3)) {                                       // Recents may still be animating in: look again (after a card was removed one quick look is enough)
            postS(() -> recentsStep(token, looks + 1, scrolls, closed, done), 300);
            return;
        }
        if (!blindDone && closed == 0 && blindFlickAllowed()) {
            blindDone = true;
            toast("Recents: card title not readable - flicking the newest card UP");
            blindFlick(token, 0, done);
            return;
        }
        if (scrolls < 3) {                                                        // card not on screen: scroll the Recents list by its own scroll action (NEVER a sideways finger drag: on this kind of phone a sideways drag on a card is wrong, cards leave UPWARD only)
            boolean did = false;
            for (AccessibilityNodeInfo n : allWindowNodes()) {
                if (!isRecentsPkg(String.valueOf(n.getPackageName())) || !n.isScrollable()) continue;
                try { did = n.performAction(scrolls < 2 ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) || did; } catch (Exception ignored) { }
                if (did) break;
            }
            postS(() -> recentsStep(token, 2, scrolls + 1, closed, done), 600);
            return;
        }
        // Card never found (launcher hides the title / already closed): Force stop is harmless (greyed out when not running) and makes sure the app is really closed.
        if (closed == 0) { recentsFallback(token, done); return; }
        recentsGoHome(token, done);
    }

    /** Force stop and make 100 % sure: up to 3 rounds. A round = App info > Force stop > OK, then the page is checked again:
     *  the Force stop button must be greyed out (= the app is no longer running). Only then {@code after} runs. */
    private void forceStopSure(final Runnable after) { forceStopRound(1, after); }

    private void forceStopRound(final int round, final Runnable after) {
        forceStopOnce(sure -> {
            if (sure) { toast(Cfg.cloneApp() + " stopped (checked)"); after.run(); return; }
            if (round >= 3) { toast("Force stop could not be confirmed - going on"); after.run(); return; }
            toast("Force stop not confirmed - again (" + (round + 1) + "/3)");
            nav(GLOBAL_ACTION_HOME);
            postS(() -> forceStopRound(round + 1, after), 800);
        });
    }

    /** One try: opens Settings > App info of "Multiple App" / "Clone Master" (the chosen clone app) and presses Force stop + OK.
     *  The Mako clones live inside that app, so they stop too. This tool and every other app stay untouched.
     *  result = true when the Force stop button is greyed out afterwards (or already was), false when it could not be confirmed. */
    private void forceStopOnce(final Done result) {
        String pkg = null;
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            android.content.Intent q = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_LAUNCHER);
            for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
                if (getPackageName().equals(ri.activityInfo.packageName)) continue;
                String l = String.valueOf(ri.loadLabel(pm)).trim();
                if (l.equalsIgnoreCase(Cfg.cloneApp())) { pkg = ri.activityInfo.packageName; break; }
            }
        } catch (Exception ignored) { }
        if (pkg == null) { toast(Cfg.cloneApp() + " not found for Force stop"); result.run(true); return; }   // not installed = nothing is running
        try {
            startActivity(new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + pkg)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) { toast("Could not open App info"); result.run(false); return; }
        final int[] n = {0}, phase = {0}, presses = {0};      // phase 0 = find the button, 1 = confirm dialog, 2 = check afterwards
        postS(new Runnable() {
            @Override public void run() {
                try {
                    java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
                    if (phase[0] == 1) {                                               // confirm dialog: OK / Force stop
                        for (AccessibilityNodeInfo x : all) {                          // 1st choice: the dialog's own positive button
                            String id = x.getViewIdResourceName();
                            if (id != null && id.endsWith(":id/button1")) { clickNode(x); phase[0] = 2; n[0] = 0; postS(this, 1000); return; }
                        }
                        for (AccessibilityNodeInfo x : all) {
                            if (isField(x)) continue;
                            if ((labelIs(x, "OK", true) || labelIs(x, "Force stop", true) || labelIs(x, "Stop", true)) && x.isClickable()) {
                                clickNode(x); phase[0] = 2; n[0] = 0; postS(this, 1000); return;
                            }
                        }
                        if (n[0] >= 4) { phase[0] = 2; n[0] = 0; }                     // no dialog seen: look at the button again
                    } else {
                        AccessibilityNodeInfo btn = null;
                        for (AccessibilityNodeInfo x : all) {
                            if (isField(x)) continue;
                            // exact label only: "Force stop?" / "may misbehave" texts must not count as the button
                            if (labelIs(x, "Force stop", true) || labelIs(x, "Force close", true) || labelIs(x, "Force stop app", true)) { btn = x; break; }
                        }
                        if (btn != null) {
                            AccessibilityNodeInfo b = btn;                             // the clickable button that holds the label
                            while (b != null && !b.isClickable()) b = b.getParent();
                            if (b == null) b = btn;
                            if (!btn.isEnabled() || !b.isEnabled()) { result.run(true); return; }   // greyed out = the app is NOT running = really stopped
                            if (phase[0] == 2 && n[0] < 3) { n[0]++; postS(this, 700); return; }   // give the page a moment to grey the button out
                            if (presses[0] >= 3) { result.run(false); return; }
                            clickNode(btn); presses[0]++; phase[0] = 1; n[0] = 0;
                            postS(this, 700);
                            return;
                        }
                        // button is below the fold on small screens: scroll the App info page
                        if (n[0] % 3 == 2) {
                            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                            android.graphics.Path p = new android.graphics.Path();
                            p.moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.75f);
                            p.lineTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.3f);
                            dispatchC(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                                    strokeOf(p, 0, Cfg.swipe(300))).build(), null, null);
                        }
                    }
                } catch (Exception ignored) { }
                if (++n[0] >= 14) { toast("Force stop button not found"); result.run(false); return; }
                postS(this, 700);
            }
        }, 1200);
    }

    /** Clears the data of the chosen clone app (Settings > Clone app): App info > Storage > Clear data > OK.
     *  Wipes every clone / login inside it. {@code result} = true when the confirm button was pressed, false when a step could not be found. */
    void clearAppData(final Done result) {
        String pkg = null;
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            android.content.Intent q = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_LAUNCHER);
            for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
                if (getPackageName().equals(ri.activityInfo.packageName)) continue;
                if (String.valueOf(ri.loadLabel(pm)).trim().equalsIgnoreCase(Cfg.cloneApp())) { pkg = ri.activityInfo.packageName; break; }
            }
        } catch (Exception ignored) { }
        if (pkg == null) { toast(Cfg.cloneApp() + " not found - cannot clear data"); result.run(false); return; }
        try {
            startActivity(new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + pkg)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) { toast("Could not open App info"); result.run(false); return; }
        final int[] n = {0}, clears = {0};
        final boolean[] clicked = {false};                  // true once "Clear data" was pressed: now a confirm dialog is expected
        postS(new Runnable() {
            @Override public void run() {
                try {
                    java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
                    if (clicked[0]) {                                                  // confirm dialog: OK / Delete
                        AccessibilityNodeInfo ok = null;
                        for (AccessibilityNodeInfo x : all) {
                            String id = x.getViewIdResourceName();
                            if (id != null && id.endsWith(":id/button1")) { ok = x; break; }
                        }
                        if (ok == null) for (AccessibilityNodeInfo x : all) {
                            if (isField(x) || !x.isClickable()) continue;
                            if (labelIs(x, "OK", true) || labelIs(x, "Delete", true) || labelIs(x, "Clear", true)) { ok = x; break; }
                        }
                        if (ok != null) { clickNode(ok); toast(Cfg.cloneApp() + " data cleared"); postS(() -> result.run(true), 900); return; }
                        if (n[0] >= 6) { clicked[0] = false; n[0] = 0; }               // no dialog seen: look for the button again
                    } else {
                        AccessibilityNodeInfo clear = null, storage = null;
                        for (AccessibilityNodeInfo x : all) {
                            if (isField(x)) continue;
                            if (clear == null && (labelIs(x, "Clear data", true) || labelIs(x, "Clear storage", true) || labelIs(x, "Clear all data", true))) clear = x;
                            if (storage == null && (labelIs(x, "Storage", true) || labelIs(x, "Storage & cache", true) || labelIs(x, "Storage usage", true) || labelIs(x, "Storage and cache", true))) storage = x;
                        }
                        if (clear != null) {
                            AccessibilityNodeInfo b = clear;
                            while (b != null && !b.isClickable()) b = b.getParent();
                            if (b == null) b = clear;
                            if (!b.isEnabled()) { toast("Nothing to clear"); result.run(true); return; }   // greyed out = already empty
                            if (clears[0] >= 3) { toast("Clear data not confirmed"); result.run(false); return; }
                            clickNode(clear); clears[0]++; clicked[0] = true; n[0] = 0;
                            postS(this, 800);
                            return;
                        }
                        if (storage != null && n[0] % 4 == 0) {                        // App info page: open Storage (retry now and then)
                            AccessibilityNodeInfo b = storage;
                            while (b != null && !b.isClickable()) b = b.getParent();
                            clickNode(b != null ? b : storage);
                        } else if (storage == null && n[0] % 3 == 2) {                 // Storage row below the fold: scroll the page
                            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                            android.graphics.Path p = new android.graphics.Path();
                            p.moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.75f);
                            p.lineTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.3f);
                            dispatchG(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                                    strokeOf(p, 0, Cfg.swipe(300))).build(), null, null);
                        }
                    }
                } catch (Exception ignored) { }
                if (++n[0] >= 24) { toast("Clear data button not found"); result.run(false); return; }
                postS(this, 700);
            }
        }, 1200);
    }

    /** Two-part drag with a short hold, like a real finger: some ROMs ignore a one-shot straight swipe. */
    private void slowDragUp(android.graphics.Rect card, float x, float y, android.util.DisplayMetrics dm, final Runnable after) {
        final float sy = Math.max(card.top + 20f, Math.min(y, card.top + card.height() * 0.6f));
        final float mid = Math.max(1f, sy - dm.heightPixels * 0.25f), end = Math.max(1f, dm.heightPixels * 0.005f);
        toast("Recents: slow drag at " + posTxt(x, sy) + ", " + pushTxt(sy, end, dm));
        android.graphics.Path p1 = new android.graphics.Path(), p2 = new android.graphics.Path();
        p1.moveTo(x, sy); p1.lineTo(x, mid);
        p2.moveTo(x, mid); p2.lineTo(x, end);
        android.accessibilityservice.GestureDescription.StrokeDescription s1 =
                strokeOf(p1, 0, 350, true);
        final android.accessibilityservice.GestureDescription.StrokeDescription s2 = contStroke(s1, p2, 0, 150, false);
        boolean ok = dispatchC(new android.accessibilityservice.GestureDescription.Builder().addStroke(s1).build(),
                new GestureResultCallback() {
                    @Override public void onCompleted(android.accessibilityservice.GestureDescription d) {
                        boolean ok2 = dispatchC(new android.accessibilityservice.GestureDescription.Builder().addStroke(s2).build(),
                                new GestureResultCallback() {
                                    @Override public void onCompleted(android.accessibilityservice.GestureDescription d2) { postS(after, 500); }
                                    @Override public void onCancelled(android.accessibilityservice.GestureDescription d2) { postS(after, 500); }
                                }, null);
                        if (!ok2) postS(after, 500);
                    }
                    @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { postS(after, 500); }
                }, null);
        if (!ok) postS(after, 500);
    }

    /** Removes a Recents card the way a person does: finger down on the card body (not the title), a short hold, a calm push up that speeds up,
     *  release. Only this one card is touched. The pauses are real time (not scaled by the speed): the launcher needs them to take it as a drag. */
    private void humanDragUp(android.graphics.Rect card, float x0, float y0, android.util.DisplayMetrics dm, final Runnable after) {
        final float H = dm.heightPixels;
        final float x = Math.max(dm.widthPixels * 0.12f, Math.min(x0, dm.widthPixels * 0.88f));
        final float y = Math.max(H * 0.30f, Math.min(card.isEmpty() ? y0 : card.top + card.height() * 0.70f, H * 0.80f));   // on the lower part of the card body (longer way up)
        final float yMid = Math.max(H * 0.06f, y - H * 0.25f), yEnd = Math.max(1f, H * 0.005f);                              // push ALL the way up to the top edge
        final float drift = (y > H * 0.5f ? 1 : -1) * dm.widthPixels * 0.015f;                         // a finger never goes perfectly straight
        android.graphics.Path p0 = new android.graphics.Path(), p1 = new android.graphics.Path(), p2 = new android.graphics.Path();
        p0.moveTo(x, y); p0.lineTo(x, y - 2f);                                                           // press + hold
        p1.moveTo(x, y - 2f); p1.lineTo(x + drift * 0.5f, yMid);                                         // calm push
        p2.moveTo(x + drift * 0.5f, yMid); p2.lineTo(x + drift, yEnd);                                   // speeds up, release
        final android.accessibilityservice.GestureDescription.StrokeDescription s0 = strokeOf(p0, 0, 160, true);
        final android.accessibilityservice.GestureDescription.StrokeDescription s1 = contStroke(s0, p1, 0, 260, true);
        final android.accessibilityservice.GestureDescription.StrokeDescription s2 = contStroke(s1, p2, 0, 150, false);
        toast("Recents: pressing the card at " + posTxt(x, y) + ", " + pushTxt(y, yEnd, dm));
        final GestureResultCallback end = new GestureResultCallback() {
            @Override public void onCompleted(android.accessibilityservice.GestureDescription d) { postS(after, 450); }
            @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { postS(after, 450); }
        };
        boolean ok = dispatchC(new android.accessibilityservice.GestureDescription.Builder().addStroke(s0).build(), new GestureResultCallback() {
            @Override public void onCompleted(android.accessibilityservice.GestureDescription d) {
                boolean ok1 = dispatchC(new android.accessibilityservice.GestureDescription.Builder().addStroke(s1).build(), new GestureResultCallback() {
                    @Override public void onCompleted(android.accessibilityservice.GestureDescription d1) {
                        if (!dispatchC(new android.accessibilityservice.GestureDescription.Builder().addStroke(s2).build(), end, null)) postS(after, 450);
                    }
                    @Override public void onCancelled(android.accessibilityservice.GestureDescription d1) { postS(after, 450); }
                }, null);
                if (!ok1) postS(after, 450);
            }
            @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { postS(after, 450); }
        }, null);
        if (!ok) postS(after, 450);
    }

    /** Toast text: how far the finger really pushes the card up (px and % of the screen height). */
    private String pushTxt(float y0, float y1, android.util.DisplayMetrics dm) {
        float d = Math.abs(y0 - y1);
        return "pushing UP " + Math.round(d) + " px = " + Math.round(d * 1000f / dm.heightPixels) / 10f + "% of the screen (from y=" + Math.round(y0) + " to y=" + Math.round(y1) + ")";
    }

    private String homePkg;

    /** Packages that draw the Recents screen: the home launcher and System UI (never the clone apps or this tool). */
    private boolean isRecentsPkg(String pkg) {
        if (pkg == null || pkg.equals(getPackageName())) return false;
        if (homePkg == null) {
            try {
                android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(
                        new android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME),
                        android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
                homePkg = ri != null && ri.activityInfo != null ? ri.activityInfo.packageName : "";
            } catch (Exception e) { homePkg = ""; }
        }
        String l = pkg.toLowerCase();
        return pkg.equals(homePkg) || l.startsWith("com.android.systemui") || l.contains("launcher") || l.contains("quickstep") || l.contains("recents");
    }

    /** true when a Recents-drawing window is on screen (so a swipe cannot land inside a running app). */
    private boolean recentsOpen() {
        for (AccessibilityNodeInfo n : allWindowNodes()) if (isRecentsPkg(String.valueOf(n.getPackageName()))) return true;
        return false;
    }

    /** The card title is exactly the app name (some launchers append ", 2 minutes ago"). */
    private static boolean recentTitle(AccessibilityNodeInfo n, String label) {
        String l = norm(label);
        for (CharSequence c : new CharSequence[]{n.getText(), n.getContentDescription()}) {
            String t = norm(c);
            if (t.isEmpty()) continue;
            if (t.equals(l) || t.startsWith(l + ",")) return true;
        }
        return false;
    }

    /** The Recents card (screen rect) of "Multiple App" / "Mako", or null. Prefers the card nearest the screen centre. */
    private android.graphics.Rect findRecentCard() {
        try {
            final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            final long screenArea = (long) dm.widthPixels * dm.heightPixels;
            android.graphics.Rect best = null;
            recentNode = null;
            boolean bestMine = false;
            float bestDist = Float.MAX_VALUE;
            for (AccessibilityNodeInfo n : allWindowNodes()) {
                if (isField(n)) continue;
                if (!isRecentsPkg(String.valueOf(n.getPackageName()))) continue;             // never the app itself / Clone Master / any other window
                final boolean mine = recentTitle(n, Cfg.cloneApp());                      // the "Multiple App" / "Clone Master" card itself
                if (!(mine || recentTitle(n, "Multiple App") || recentTitle(n, "Clone Master") || recentTitle(n, "Mako") || recentTitle(n, "Tigo") || recentTitle(n, "Niko"))) continue;
                android.graphics.Rect r = new android.graphics.Rect();
                n.getBoundsInScreen(r);
                if (r.isEmpty() || r.centerX() < 0 || r.centerX() > dm.widthPixels
                        || r.centerY() < 0 || r.centerY() > dm.heightPixels) continue;      // off screen
                // the title is only a small label: climb to the whole card (but never the full-screen container)
                android.graphics.Rect card = new android.graphics.Rect(r);
                AccessibilityNodeInfo x = n.getParent();
                for (int i = 0; x != null && i < 6; i++, x = x.getParent()) {
                    android.graphics.Rect pr = new android.graphics.Rect();
                    x.getBoundsInScreen(pr);
                    long area = (long) pr.width() * pr.height();
                    if (area > screenArea * 0.85 || pr.width() > dm.widthPixels * 0.95) break;
                    card.set(pr);
                }
                if (card.height() < dm.heightPixels * 0.15) {                         // no card container exposed: aim below the title
                    int cy = Math.min(dm.heightPixels - 5, r.bottom + (int) (dm.heightPixels * 0.15f));
                    card = new android.graphics.Rect(r.centerX() - 5, cy - 5, r.centerX() + 5, cy + 5);
                }
                float dist = Math.abs(card.centerX() - dm.widthPixels / 2f);
                if (mine && !bestMine) { bestMine = true; bestDist = dist; best = card; recentNode = n; continue; }   // Multiple App's own card always wins
                if (bestMine && !mine) continue;
                if (dist < bestDist) { bestDist = dist; best = card; recentNode = n; }
            }
            return best;
        } catch (Exception e) { return null; }
    }

    private long stuckSince, stuckSeen;
    private int stuckRetries;

    /** "Getting account info…" can hang. After the stuck wait (4 min) press Back (the password screen returns and is filled again with the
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
        if (now - stuckSince < Cfg.i("stuck_s") * 1000L) return;
        stuckSince = now;
        if (stuckRetries >= 3) {                           // 3 Backs did not help: close the app and open the SAME clone again, same mail
            stuckSince = 0; stuckSeen = 0; stuckRetries = 0; sawPass = false;
            beginReset();
            toast("Still stuck on 'Getting account info' - closing the app, same clone again");
            OverlayService.onGoogleError();
            return;
        }
        stuckRetries++;
        sawPass = false;                                   // not finished: the pair stays in the tool's stock
        nav(GLOBAL_ACTION_BACK);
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
                boolean focusedNow = false;
                try { n.refresh(); focusedNow = n.isFocused(); } catch (Exception ignored) { }   // v3.19: look at the LIVE node (the old snapshot always said "not focused" -> a slow real tap every time)
                if (!clicked || !focusedNow) {                          // web fields: a node click is not always enough -> real tap too
                    android.graphics.Rect r = new android.graphics.Rect();
                    n.getBoundsInScreen(r);
                    tapAt(r.centerX(), r.centerY());
                }
                return true;
            }
            for (AccessibilityNodeInfo n : byLabel(allWindowNodes(), "enter the invitation code", false)) {   // not flagged as a field: tap the hint text itself
                if (!n.isVisibleToUser()) continue;
                android.graphics.Rect r = new android.graphics.Rect();
                n.getBoundsInScreen(r);
                if (r.width() > 0) { tapAt(r.centerX(), r.centerY()); return true; }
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

    /** True when a visible text box already has input focus (keyboard ready) - the paste can go in right now. */
    boolean fieldFocused() {
        try {                                                   // v3.19: LIVE check (no 60 ms scan cache): the paste goes out the moment the box really has the cursor
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || getPackageName().equals(String.valueOf(r.getPackageName()))) continue;
                AccessibilityNodeInfo f = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (f != null && isField(f)) return true;
            }
        } catch (Exception ignored) { }
        try {
            for (AccessibilityNodeInfo n : allWindowNodes()) if (isField(n) && n.isVisibleToUser() && n.isFocused()) return true;
        } catch (Exception ignored) { }
        return false;
    }

    /** Checks {@code cond} again and again (every ~40 ms, scaled by the speed slider LIVE) and runs {@code done} the moment it is true -
     *  or after {@code maxMs} (also scaled) at the latest. {@code done} gets true when the condition was met. STOP drops it. */
    private void pollUntil(final java.util.function.BooleanSupplier cond, final long maxMs, final java.util.function.Consumer<Boolean> done) {
        final int g = stopGen;
        final long t0 = android.os.SystemClock.uptimeMillis();
        h.post(new Runnable() {
            @Override public void run() {
                if (g != stopGen) return;
                boolean ok = false;
                try { ok = cond.getAsBoolean(); } catch (Exception ignored) { }
                if (ok || android.os.SystemClock.uptimeMillis() - t0 >= Cfg.ms(maxMs)) { done.accept(ok); return; }
                h.postDelayed(this, Math.max(10L, Cfg.ms(40L)));
            }
        });
    }

    /** True only when the focused / only text field holds EXACTLY {@code text} (nothing before / after it). Used by Bind so a wrong or half code is never confirmed. */
    boolean fieldIsExactly(String text) {
        try {
            AccessibilityNodeInfo t = findInputTarget();
            if (t == null || text == null) return false;
            t.refresh();
            return norm(t.getText()).equals(norm(text));
        } catch (Exception e) { return false; }
    }

    /** v3.20: FAST "is this text on screen?" - every app window searches for the text ITSELF (one call per window) instead of this tool walking the whole
     *  tree node by node (that walk is slow on Google's web pages and ran every 60 ms, so the box was seen late). Only VISIBLE hits count. */
    private boolean quickShown(String... texts) {
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                if (w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || getPackageName().equals(String.valueOf(r.getPackageName()))) continue;
                for (String t : texts) {
                    java.util.List<AccessibilityNodeInfo> hits = r.findAccessibilityNodeInfosByText(t);
                    if (hits == null) continue;
                    for (AccessibilityNodeInfo n : hits) if (n.isVisibleToUser()) return true;
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    /** v3.20: the VISIBLE, non-field node whose label is exactly {@code label}, found by the window itself (no tree walk); null if none. */
    private AccessibilityNodeInfo quickNode(String label) {
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                if (w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || getPackageName().equals(String.valueOf(r.getPackageName()))) continue;
                java.util.List<AccessibilityNodeInfo> hits = r.findAccessibilityNodeInfosByText(label);
                if (hits == null) continue;
                for (AccessibilityNodeInfo n : hits) if (!isField(n) && n.isVisibleToUser() && labelIs(n, label, true)) return n;
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** Fast sign-in screen test (no tree walk): "Sign in with your work account" / "Work email", or Google's "Forgot email" + "Create account". */
    private boolean signinQuick() {
        return quickShown("Sign in with your work account", "Work email") || (quickShown("Forgot email") && quickShown("Create account"));
    }

    private long lastFullPass; private boolean lastFullPassRes;

    /** Password screen: ANY of "Show password" / "Forgot password" / "Enter your password" is on screen (v3.20: was both of the first two, so a screen that shows only one
     *  was not recognised and the MAIL was pasted into the password box), or a visible password-type box exists (full scan, at most every 150 ms). */
    private boolean passQuick() {
        if (quickShown("Show password", "Forgot password", "Enter your password")) return true;
        long t = android.os.SystemClock.uptimeMillis();
        if (t - lastFullPass < 150) return lastFullPassRes;
        lastFullPass = t;
        boolean r = false;
        try { for (AccessibilityNodeInfo n : allWindowNodes()) if (isField(n) && n.isVisibleToUser() && n.isPassword()) { r = true; break; } } catch (Exception ignored) { }
        lastFullPassRes = r;
        return r;
    }

    /** true when the screen in front is NOT the one this paste chain is for (mail chain on the password screen, or password chain on the sign-in screen). */
    boolean wrongScreenFor(boolean pass) {
        boolean onPass = passQuick();
        return pass ? (!onPass && signinNow()) : onPass;
    }

    private long lastFullSignin; private boolean lastFullSigninRes;

    /** Quick test first; if it finds nothing, the full tree test runs at most every 150 ms (labels that only live in a field's hint are found there). */
    private boolean signinNow() {
        if (signinQuick()) return true;
        long t = android.os.SystemClock.uptimeMillis();
        if (t - lastFullSignin < 150) return lastFullSigninRes;
        lastFullSignin = t;
        lastFullSigninRes = isSigninScreen(allWindowNodes());
        return lastFullSigninRes;
    }

    /** Google Sign in screen still showing (Forgot email? + Create account)? */
    boolean signinVisible() {
        return signinNow();
    }

    /** Google "Email or phone" screen (Forgot email? + Create account) OR the "Sign in with your work account" / Work email screen
     *  OR (v3.20) any visible text box that is labelled "Work email" / "Email or phone" (the label is not always a separate node). */
    private boolean isSigninScreen(java.util.List<AccessibilityNodeInfo> all) {
        if (!byLabel(all, "Forgot email", false).isEmpty() && !byLabel(all, "Create account", false).isEmpty()) return true;
        if (!byLabel(all, "Sign in with your work account", false).isEmpty()) return true;
        if (!byLabel(all, "Work email", false).isEmpty()) {
            for (AccessibilityNodeInfo n : all) if (isField(n) && n.isVisibleToUser() && !n.isPassword()) return true;
        }
        for (AccessibilityNodeInfo n : all) {
            if (!isField(n) || !n.isVisibleToUser() || n.isPassword()) continue;
            String hint = "";
            try { CharSequence hc = n.getHintText(); hint = norm(hc); } catch (Throwable ignored) { }
            if (labelIs(n, "work email", false) || labelIs(n, "email or phone", false) || hint.contains("work email") || hint.contains("email or phone")) return true;
        }
        if (!pastLogin) {                                                          // labels unreadable: a plain text box inside a Google / Chrome / WebView window, before the account is signed in = the mail box
            for (AccessibilityNodeInfo n : all) {
                if (!isField(n) || !n.isVisibleToUser() || n.isPassword()) continue;
                String pk = String.valueOf(n.getPackageName()).toLowerCase();
                if (pk.contains("google") || pk.contains("gms") || pk.contains("chrome") || pk.contains("webview")) return true;
            }
        }
        return false;
    }

    /** Google password screen (Show password / Forgot password?) showing? */
    boolean passwordVisible() {
        if (passQuick()) return true;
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

    private long signinAt, passAt, signinGoneSince, passGoneSince;

    /** Google "Sign in" screen (Email or phone / Work email) and password screen: the box is filled the MOMENT it is seen (fast detection, no tree walk).
     *  v3.20: if the fill chain died (it gave up / a step was dropped) while the screen is still there and the box is still empty, it is started again
     *  after 1.5 s - before, the screen was marked "done" after the first start and nothing ever tried again. */
    private void handleSignIn() {
        long now = android.os.SystemClock.uptimeMillis();
        boolean onPass = passQuick();
        if (onPass) {
            passGoneSince = 0;
            if (!OverlayService.readyMode && Cfg.on("t_password")) {
                if (!passShown) {
                    passShown = true; passAt = now;
                    OverlayService.autoCopyPass();
                    toast("Password screen: COPY PASS, then PASTE");
                } else if (now - passAt > 1500L && !OverlayService.autoChainAlive()) {
                    passAt = now;
                    OverlayService.autoCopyPass();
                    toast("Password box not filled - filling again");
                }
            }
            return;
        }
        if (passShown) { if (passGoneSince == 0) passGoneSince = now; if (now - passGoneSince > 300L) passShown = false; }
        if (OverlayService.readyMode) return;                                     // READY: the mail / password are never taken from the pool
        boolean on = signinNow();
        if (!on) {                                                                // screen left (or is unreadable for a moment): ready for the next one
            if (signinGoneSince == 0) signinGoneSince = now;
            if (now - signinGoneSince > 300L) signinShown = false;
            return;
        }
        signinGoneSince = 0;
        if (!Cfg.on("t_signin")) return;
        if (!signinShown) {
            signinShown = true; signinAt = now;
            OverlayService.autoCopyMail();
            toast("Sign-in screen: COPY MAIL, then PASTE");
        } else if (now - signinAt > 1500L && !OverlayService.autoChainAlive()) {
            signinAt = now;
            OverlayService.autoCopyMail();
            toast("Email box not filled - filling again");
        }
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
        if (now - lastServicesTap < 450L) return true;                              // v3.18: MORE -> ACCEPT gap 1.2 s -> 0.45 s
        java.util.List<AccessibilityNodeInfo> acc = byLabel(all, "Accept", true);   // exact: the button, not the sentence
        java.util.List<AccessibilityNodeInfo> more = byLabel(all, "More", true);    // exact: not "Show more"
        AccessibilityNodeInfo t = !acc.isEmpty() ? acc.get(0) : (!more.isEmpty() ? more.get(0) : null);
        lastServicesTap = now;
        if (t == null) {                                                           // labels not readable: tap the bottom-right button (MORE / ACCEPT share the spot) by position
            if (++servicesBlind >= 3) {
                android.util.DisplayMetrics dm = realDm();
                tapAt(dm.widthPixels * 0.80f, dm.heightPixels * 0.86f);
                toast("Google services: tapped ACCEPT by position");
            }
            return true;
        }
        servicesBlind = 0;
        press(t, servicesTry++, 0);
        toast(!acc.isEmpty() ? "Tapped ACCEPT" : "Tapped MORE");
        return true;
    }

    // ---- Mako home screen: (optional) Newbie Reward popup -> tap EMPTY area -> then ALWAYS the profile icon (bottom-right)
    private boolean rewardSeen;            // popup was shown during this visit of the home screen
    private int rewardTry, profileTries, profileRound;
    private long popupGoneAt, lastProfileTap, lastFilterBack, profileTapAt, lastHomeSeen;
    private int filterBacks;

    /** Package of the clone app (Multiple App / Clone Master): its own screens are never the app's home screen. */
    private volatile String cloneAppPkg;

    private String activePkg() {
        try { java.util.List<AccessibilityNodeInfo> a = allNodes(); return a.isEmpty() ? "" : String.valueOf(a.get(0).getPackageName()); }
        catch (Exception e) { return ""; }
    }

    /** At least 3 small items spread over the bottom tab-bar band (left part AND right part of the screen). */
    private boolean tabBarVisible(java.util.List<AccessibilityNodeInfo> all) {
        android.util.DisplayMetrics dm = realDm();
        android.graphics.Rect r = new android.graphics.Rect();
        int cnt = 0, minX = Integer.MAX_VALUE, maxX = -1;
        for (AccessibilityNodeInfo n : all) {
            if (!n.isVisibleToUser()) continue;
            if ("com.android.systemui".contentEquals(String.valueOf(n.getPackageName()))) continue;
            n.getBoundsInScreen(r);
            if (r.centerY() < dm.heightPixels * 0.84f || r.centerY() > dm.heightPixels * 0.975f) continue;
            if (r.width() <= 0 || r.width() > dm.widthPixels * 0.30f || r.height() <= 0 || r.height() > dm.heightPixels * 0.12f) continue;
            cnt++; minX = Math.min(minX, r.centerX()); maxX = Math.max(maxX, r.centerX());
        }
        return cnt >= 3 && minX < dm.widthPixels * 0.35f && maxX > dm.widthPixels * 0.65f;
    }

    /** The home screen of the app: Mako ("Start Random Call"), Tigo ("Start" + "Free"), Niko ("Start" with a camera icon). The Start button must be in the
     *  lower part of the screen and the screen must not be the clone app's own (Multiple App / Clone Master), so no other screen is mistaken for Home. */
    private boolean homeVisible(java.util.List<AccessibilityNodeInfo> all) {
        for (AccessibilityNodeInfo n : byLabel(all, "Start Random Call", false)) if (n.isVisibleToUser()) return true;
        String cp = cloneAppPkg;
        // The cloned app (Tigo / Niko) runs INSIDE the clone app's package (com.multipleapp.clonespace), so the package alone cannot tell them apart.
        // The clone app's OWN screens (its list / Clone buttons) are the ones to ignore.
        if (cp != null && cp.equals(activePkg())
                && (!byLabel(all, "Multiple", false).isEmpty() || !byLabel(all, "Clone", false).isEmpty() || !byLabel(all, "Add App", false).isEmpty())) return false;
        android.util.DisplayMetrics dm = realDm();
        android.graphics.Rect r = new android.graphics.Rect();
        boolean start = false, startFree = false;
        for (String l : new String[]{"Start", "Start Free"}) for (AccessibilityNodeInfo n : byLabel(all, l, true)) {
            if (!n.isVisibleToUser()) continue;
            n.getBoundsInScreen(r);
            if (r.centerY() > dm.heightPixels * 0.55f && r.centerY() < dm.heightPixels * 0.92f) { start = true; if (l.equals("Start Free")) startFree = true; }
        }
        if (!start) return false;
        if (startFree) return true;
        for (AccessibilityNodeInfo n : byLabel(all, "Free", true)) if (n.isVisibleToUser()) return true;
        if (tabBarVisible(all)) return true;
        if ("Tigo".equalsIgnoreCase(Cfg.targetApp()) && bdayDoneThisAccount) return true;   // v3.14: Tigo after Birthday -> Confirm: "Start" in the lower part is enough (Free / tab bar are not always readable)
        return "Niko".equalsIgnoreCase(Cfg.targetApp());                       // Niko: "Start" alone
    }

    /** Home screen ("Start Random Call" on Mako, "Start / Free" on Tigo / Niko):
     *  - "7 Days Newbie Reward" popup shown  -> tap an EMPTY spot outside the popup until it is gone, then tap the profile icon.
     *  - no popup -> no waiting, tap NOTHING else, just the profile icon at once.
     *  The profile icon is tapped once per visit of the home screen (retried only if the home screen is still there). */
    private boolean handleReward(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3) return false;
        boolean popup = false;                                 // only a VISIBLE popup counts (a stale hidden node must not cause taps)
        for (AccessibilityNodeInfo pn : byLabel(all, "Newbie Reward", false)) if (pn.isVisibleToUser()) { popup = true; break; }
        if (popup && !Cfg.on("t_reward")) return true;         // reward-popup closing switched OFF in Settings: touch nothing
        if (popup && rewardTry >= 6) popup = false;            // closing taps did not help: stop tapping, go on to the profile tab
        boolean home = false;                                  // only a VISIBLE home label counts: a stale node while the profile page opens must not cause another tap
        home = homeVisible(all);
        if (home) lastHomeSeen = now;
        if (!home && !popup && !profileBusy && !profileScrolled && profileTapAt == 0 && lastHomeSeen != 0 && now - lastHomeSeen < 15000L && tabBarVisible(all))
            profileTapAt = lastHomeSeen;                       // the profile page was opened BY HAND (home gone, tab bar still there): count the wait from the last home screen
        if (profileBusy) {                                     // scrolling / binding on the profile page: nothing else touches the screen
            if (alreadyBoundSeen(all)) finishAlreadyBound();
            return true;
        }
        // "Filter" bottom sheet (Video Resolution / Country / Confirm) is open over the home screen -> press BACK once, then go on to the profile tab
        if (!filterSheetOpen(all)) filterBacks = 0;
        if (Cfg.on("t_filter") && filterSheetOpen(all) && filterBacks < 2) {
            if (now - lastFilterBack >= 1500L) {
                lastFilterBack = now;
                filterBacks++;                                  // never more than 2 Backs per appearance: a stale label must not push the app out
                nav(GLOBAL_ACTION_BACK);
                toast("Filter screen: pressed Back");
            }
            profileTries = 0; lastProfileTap = now;            // let the sheet close before the profile tap
            return true;
        }
        if (!popup && !home && !profileScrolled && Cfg.on("t_scroll") && isProfileScreen(all)) {
            startProfileScroll();                              // profile page just opened -> scroll all the way down
            return true;
        }
        if (popup) {
            rewardSeen = true; popupGoneAt = 0; profileTries = 0;
            if (now - lastRewardTap < 350L) return true;                        // v2.146: was 700 ms (Mako reward popup)
            lastRewardTap = now;
            closeRewardPopup(all, rewardTry++);
            toast("Reward popup: tapped empty area");
            return true;
        }
        // The profile icon was tapped >3.5 s ago, the Home screen is gone, but the profile chain never started (the page was not recognised, e.g. Niko's labels differ):
        // start it anyway - scroll -> Bind row -> code -> Bind. If this is not the profile page the Bind step fails and the retry walks back Home.
        if (!home && !popup && !profileScrolled && !profileBusy && profileTapAt != 0 && now - profileTapAt > Cfg.msSafe(3500L)
                && Cfg.on("t_scroll") && !strayVisible(all)) {
            profileTapAt = 0;
            toast("Profile page assumed - starting Bind");
            startProfileScroll();
            return true;
        }
        if (!home) {                                           // not on the home screen (profile page, other screens): reset
            rewardSeen = false; rewardTry = 0; profileTries = 0; popupGoneAt = 0;
            return false;
        }
        // home screen, no popup on screen right now
        profileScrolled = false;                               // a new visit of the home screen -> profile page will be scrolled again
        if (profileTries == 0) profileTapAt = 0;
        if (rewardSeen) {                                      // popup has just closed -> tiny pause for its close animation
            if (popupGoneAt == 0) popupGoneAt = now;
            if (now - popupGoneAt < Cfg.msSafe(120L)) return true;
        }                                                      // no popup: NO waiting, profile is tapped at once
        if (profileTries >= 12) {                              // never give up: short rest, then keep trying (next spots) for as long as the home screen is still there
            if (now - lastProfileTap > 700) { profileTries = 0; profileRound++; }
            return true;
        }
        // 1st tap goes out at once (lastProfileTap = 0). A RETRY happens only if the home screen is STILL visible after this short wait,
        // i.e. the previous tap really did nothing. When the 1st tap worked, the home screen is gone and no 2nd tap is ever sent.
        if (now - lastProfileTap < 250L) return true;                    // never two taps back to back
        if (profileTries > 0 && now - lastProfileTap < ("Tigo".equalsIgnoreCase(Cfg.targetApp()) ? 900L : 550L)) return true;   // v2.146: Mako / Niko retry sooner (their first spot often misses)    // retry only if the home screen is STILL there 0.9 s after the tap (the tap did nothing)
        if (!Cfg.on("t_profile")) return true;                 // profile-tab tap switched OFF in Settings
        lastProfileTap = now;
        profileTapAt = now;
        if (profileTries == 0) toast("Home screen found - tapping the profile icon");
        tapProfile(all, profileTries++);
        return true;
    }

    // ---- Unwanted bottom sheets (e.g. "My Props": Match / Video / Chat Tickets + VIP) in front of the home screen -> press BACK once
    private long lastStrayBack;
    private int strayBacks;

    /** Titles that identify a sheet the automation never needs. Every entry = ALL of its texts are on screen together.
     *  To cover one more unwanted sheet, add its texts here. */
    private static final String[][] STRAY_SHEETS = {
            {"My Props", "Match Tickets"},
            {"My Props", "Video Ticket"},
            {"My Props", "Chat Ticket"},
            {"Sensitive Content", "Keep Safe Search"},          // Niko home: "Sensitive Content" popup (Keep Safe Search On / Continue)
    };

    private boolean strayVisible(java.util.List<AccessibilityNodeInfo> all) {
        for (String[] set : STRAY_SHEETS) {
            boolean allIn = true;
            for (String t : set) {
                boolean seen = false;
                for (AccessibilityNodeInfo n : byLabel(all, t, false)) if (n.isVisibleToUser()) { seen = true; break; }
                if (!seen) { allIn = false; break; }
            }
            if (allIn) return true;
        }
        return false;
    }

    /** One Back press closes the sheet. If it is STILL there 2 s later Back is pressed again (3 times at most per appearance),
     *  then the profile tab is tapped as usual. Returns true while the sheet is on screen (nothing else touches the screen then). */
    private boolean handleStraySheet(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3 || !strayVisible(all)) { strayBacks = 0; return false; }
        profileTries = 0; lastProfileTap = now;                // let it close before the profile tap
        if (now - lastStrayBack < 2000L) return true;
        if (strayBacks >= 3) {                                 // Back does not close it: "Sensitive Content" popup -> press its Continue button; else let the other steps try
            for (AccessibilityNodeInfo n : byLabel(all, "Continue", true)) if (n.isVisibleToUser() && !byLabel(all, "Sensitive Content", false).isEmpty()) {
                lastStrayBack = now;
                clickNode(n);
                toast("Sensitive Content popup: pressed Continue");
                return true;
            }
            return false;
        }
        lastStrayBack = now; strayBacks++;
        nav(GLOBAL_ACTION_BACK);
        toast("Popup / sheet in front: pressed Back");
        return true;
    }

    /** Taps a blank spot OUTSIDE the popup to close it. The spot is always in the TOP part of the screen (never near the
     *  Location / Filter bar or the Start button) and is never on a clickable element. Every 4th try falls back to the X
     *  at the popup's top-right corner. Uses the real screen size. */
    private void closeRewardPopup(java.util.List<AccessibilityNodeInfo> all, int attempt) {
        android.util.DisplayMetrics dm = realDm();
        float W = dm.widthPixels, H = dm.heightPixels;
        if (attempt % 4 == 3) {                                // fallback: the X at the popup's top-right corner
            for (AccessibilityNodeInfo t : byLabel(all, "Newbie Reward", false)) {
                if (!t.isVisibleToUser()) continue;
                android.graphics.Rect tr = new android.graphics.Rect();
                t.getBoundsInScreen(tr);
                float xx = tr.centerX() + W * 0.33f, yy = tr.centerY() - H * 0.027f;
                if (yy > H * 0.05f && yy < H * 0.5f && xx < W * 0.97f) { tapAt(xx, yy); return; }
            }
        }
        // Only spots that are EMPTY on Mako's home screen: the top row has icons at ~7 %, ~17 % (left) and ~71 %, ~90 % (right = the props folder "5" and the crown "5" - tapping them opens "My Props" / VIP).
        float[][] spots = {{Cfg.pct("close_x"), Cfg.pct("close_y")}, {0.45f, 0.06f}, {0.08f, 0.14f}, {0.30f, 0.09f}, {0.50f, 0.10f}, {0.40f, 0.13f}};
        android.graphics.Rect r = new android.graphics.Rect();
        for (int i = 0; i < spots.length; i++) {
            float[] sp = spots[(attempt + i) % spots.length];
            float x = W * sp[0], y = H * sp[1];
            boolean onClickable = false;
            for (AccessibilityNodeInfo n : all) {
                if (!n.isClickable() || !n.isVisibleToUser()) continue;
                n.getBoundsInScreen(r);
                if (r.width() > W * 0.9f) continue;            // full-screen scrim/container: ignore
                if (r.contains((int) x, (int) y)) { onClickable = true; break; }
            }
            if (!onClickable) { tapAt(x, y); return; }
        }
        tapAt(W * Cfg.pct("close_x"), H * Cfg.pct("close_y"));
    }

    // ---- Profile page: scroll all the way down (once per visit)

    private boolean profileScrolled, profileBusy;
    private int pSwipes, pSame;
    private String pSig = "";

    /** Mako profile page: "Sign in & Tasks", "My Settings", "Get Tokens" ... (no home-screen label, no popup). */
    private boolean isProfileScreen(java.util.List<AccessibilityNodeInfo> all) {
        return !byLabel(all, "My Settings", false).isEmpty() || !byLabel(all, "Sign in & Tasks", false).isEmpty()
                || !byLabel(all, "Get Tokens", false).isEmpty()
                || (!byLabel(all, "App Settings", false).isEmpty() && (!byLabel(all, "Daily Bonus", false).isEmpty() || !byLabel(all, "Package", true).isEmpty()))   // Niko / Tigo
                || !byLabel(all, "Bind the invitation code", false).isEmpty()
                || !byLabel(all, "invitation code", false).isEmpty()            // Tigo "Bind invitation code" row / Niko row, whatever the capitals
                || !byLabel(all, "Invite to get bonus", false).isEmpty();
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
        pastLogin = true;
        profileBusy = true; pSwipes = 0; pSame = 0;
        toast("Profile opened - scrolling down");
        postS(() -> { pSig = screenSig(); profileSwipeStep(); }, 600);   // let the page finish loading
    }

    private void profileSwipeStep() {
        try {
            if (pSwipes++ >= 15) { finishProfileScroll(); return; }
            if (bindRowInView()) { finishProfileScroll(); return; }                              // Tigo / Niko: the Bind row is already on screen - no need to scroll
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(dm.widthPixels * 0.5f, dm.heightPixels * Cfg.pct("prof_from"));       // start on the vertical list (not the sideways Sign-in row)
            path.lineTo(dm.widthPixels * 0.5f, dm.heightPixels * Cfg.pct("prof_to"));
            final Runnable check = this::profileSwipeCheck;
            boolean ok = dispatchG(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                    strokeOf(path, 0, Cfg.swipe(350))).build(),
                    new GestureResultCallback() {
                        @Override public void onCompleted(android.accessibilityservice.GestureDescription d) { postS(check, 600); }
                        @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { postS(check, 600); }
                    }, null);
            if (!ok) postS(check, 600);
        } catch (Exception e) { finishProfileScroll(); }
    }

    /** The Bind row of the profile page: "Bind Invitation Code" (Mako, Tigo) / "Bind the invitation code" (Niko). */
    private java.util.List<AccessibilityNodeInfo> bindRows(java.util.List<AccessibilityNodeInfo> all) {
        java.util.List<AccessibilityNodeInfo> r = byLabel(all, "Bind Invitation Code", false);
        r.addAll(byLabel(all, "Bind the invitation code", false));
        if (r.isEmpty()) r.addAll(byLabel(all, "invitation code", false));        // any other wording of the row ("Enter invitation code", "Invitation code" ...)
        return r;
    }

    /** "Bind invitation code" row fully visible above the bottom tab bar. */
    private boolean bindRowInView() {
        try {
            android.util.DisplayMetrics dm = realDm();
            android.graphics.Rect r = new android.graphics.Rect();
            for (AccessibilityNodeInfo n : bindRows(allWindowNodes())) {
                if (!n.isVisibleToUser()) continue;
                n.getBoundsInScreen(r);
                if (r.top > dm.heightPixels * 0.2f && r.bottom < dm.heightPixels * 0.84f) return true;
            }
        } catch (Exception ignored) { }
        return false;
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
        profileScrolled = true;                                // (profileBusy stays true until the Bind row has been tapped)
        toast("Profile page: scrolled to the bottom");
        postS(() -> { if (Cfg.on("t_bind")) tapBindInvitation(0); else profileBusy = false; }, 500);
    }

    // ---- "The user has already bound the invitation code" (a toast at the bottom) = this account is DONE -> next mission
    private volatile long alreadyBoundAt, bindSuccessAt, bindVerifyFrom;

    private boolean alreadyBoundSeen(java.util.List<AccessibilityNodeInfo> all) {
        if (alreadyBoundAt != 0 && System.currentTimeMillis() - alreadyBoundAt < 8000) return true;
        try {
            if (all != null) for (AccessibilityNodeInfo n : all) {
                if (isField(n)) continue;
                if (isAlreadyBoundText(norm(n.getText())) || isAlreadyBoundText(norm(n.getContentDescription()))) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    /** Any wording of "this account already bound the invitation code" (Mako: "The user has already bound the invitation code"; Niko / Tigo word it differently). */
    private static boolean isAlreadyBoundText(String t) {
        if (t == null || t.isEmpty() || t.length() > 200) return false;
        return t.contains("already bound") || t.contains("already bind") || t.contains("already been bound") || t.contains("been bound")
                || t.contains("has bound") || t.contains("have bound") || t.contains("already used") || t.contains("already filled")
                || t.matches(".*already.*(invit|bound|bind).*") || t.matches(".*(invit|bound|bind).*already.*")
                || t.matches(".*(repeat|duplicate).*(bind|bound).*");
    }

    /** Message seen: stop touching the screen, count the mission as finished (REPEAT then starts the next account). */
    private void finishAlreadyBound() {
        alreadyBoundAt = 0;
        profileBusy = false;
        toast("Already bound - mission finished");
        OverlayService.missionDone();
    }

    // ---- Bind did not work: NEVER close the app. Go back to Mako's Home, open the profile again and redo Bind Invitation Code.
    /** True once the Mako home / profile screen was seen for this account (signed in). Until the code is bound the app is never closed from here on. */
    volatile boolean pastLogin;
    private int bindRetryToken, bindRetries;

    boolean bindBusy() { return profileBusy; }

    void retryBind(String why) {
        pastLogin = true;                                      // a Bind is being worked on = the account IS signed in: the app must never be closed from here
        if (bindRetries >= Cfg.i("bind_tries")) {              // many tries and still not bound: STOP (REPEAT on or off), the app stays open as it is
            final int n = bindRetries;
            bindRetryToken++; profileBusy = false;
            toast("Bind failed " + n + " times (" + why + ") - stopping");
            OverlayService.stopBindFailed("Bind not done after " + n + " tries (" + why + ")");
            return;
        }
        final int token = ++bindRetryToken;
        bindRetries++;
        profileBusy = true;                                    // nothing else touches the screen while we walk back to Home
        toast(why + " - back to Home, then Profile again (try " + bindRetries + ")");
        postS(() -> goHomeForBind(token, 0), 800);
    }

    private void goHomeForBind(final int token, final int n) {
        if (token != bindRetryToken) return;                   // STOP / new mission
        if (!OverlayService.running || !OverlayService.autoOn) { profileBusy = false; return; }
        try {
            java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
            if (alreadyBoundSeen(all)) { finishAlreadyBound(); return; }
            boolean home = false;
            home = homeVisible(all);
            if (home) {                                        // back on Home: the normal chain (profile tap -> scroll -> Bind row -> paste -> Confirm) runs again
                profileScrolled = false; profileTries = 0; lastProfileTap = 0; rewardSeen = false; rewardTry = 0; popupGoneAt = 0;
                profileBusy = false;
                return;
            }
            boolean dialog = !byLabel(all, "Cannot be bound", false).isEmpty() || bindFieldVisible(all);
            final boolean mako = "Mako".equalsIgnoreCase(Cfg.targetApp());
            if (!mako && !dialog && isProfileScreen(all)) {     // Tigo / Niko: already on the profile page - retry the Bind row right here (no blind tab taps, no Back that could leave the app)
                toast("Bind: trying again from the profile page");
                profileScrolled = true;
                postS(() -> tapBindInvitation(0), 400);
                return;
            }
            if (dialog) {
                nav(GLOBAL_ACTION_BACK);       // close the Bind dialog (the keyboard may take the first Back)
            } else {
                android.util.DisplayMetrics dm = realDm();
                AccessibilityNodeInfo tab = null;
                for (AccessibilityNodeInfo h : byLabel(all, "Home", true)) {
                    android.graphics.Rect r = new android.graphics.Rect();
                    h.getBoundsInScreen(r);
                    if (h.isVisibleToUser() && r.centerY() > dm.heightPixels * 0.75f) { tab = h; break; }
                }
                if (tab != null && n % 2 == 0) clickNode(tab);
                else if (mako) tapAt(dm.widthPixels * Cfg.pct("home_x"), dm.heightPixels * Cfg.pct("home_y"));   // bottom-left tab
                else tapAt(dm.widthPixels * 0.375f, dm.heightPixels * Cfg.pct("home_y"));                    // Tigo / Niko: Home is the 2nd tab (the 1st one is Videos)
            }
        } catch (Exception ignored) { }
        postS(() -> goHomeForBind(token, n + 1), 1500);        // never gives up by itself; STOP cancels
    }

    private boolean bindFieldVisible(java.util.List<AccessibilityNodeInfo> all) {
        for (AccessibilityNodeInfo n : all) if (isField(n) && n.isVisibleToUser()) return true;
        for (AccessibilityNodeInfo n : byLabel(all, "enter the invitation code", false)) if (n.isVisibleToUser()) return true;   // box not flagged as a text field: its hint still shows the dialog is open
        return false;
    }

    /** Bind dialog is open: tap its input box and put the saved MOTHER code in it (same as the floating MOTHER CODE button). Confirm is NOT pressed. */
    /** While the Bind row / dialog / button are worked on, the floating tool is invisible and touch-through (the Bind dialog, like Google's "I agree",
     *  does not react to touches while another app's window is drawn over the screen). Shown again when the mission is done / failed / stopped. */
    private void bindHide() { if (!OverlayService.isHidden()) OverlayService.hideForClose(true); }

    private int bindRefill;
    private void fillBindCode(final int attempt) {
        pastLogin = true;
        bindHide();
        if (alreadyBoundSeen(null)) { finishAlreadyBound(); return; }
        final String code = Codes.mother(this);
        if (code.isEmpty()) { toast("No Mother code saved in the app"); profileBusy = false; OverlayService.hideForClose(false); return; }
        if (attempt >= 2) {                                    // the dialog vanished while pasting: do not paste into nothing - redo Bind from the profile page
            java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
            if (byLabel(all, "Cannot be bound", false).isEmpty() && !bindFieldVisible(all)) { retryBind("Bind dialog closed before the code was pasted"); return; }
        }
        focusEmailField();                                     // taps the only text box (node click + real tap)
        pollUntil(this::fieldFocused, Cfg.i("bind_focus_ms"), gotFocus -> {            // paste the moment the box has focus (or after the max wait)
            try { pasteIntoFocused(code); } catch (Exception ignored) { }
            pollUntil(() -> fieldIsExactly(code), Cfg.i("bind_check_ms"), ok -> {      // EXACTLY the Mother code in the box (not just "contains")
                if (!ok) ok = fieldIsExactly(code);
                if (!ok && attempt < Cfg.i("bind_paste_tries") - 1) fillBindCode(attempt + 1);
                else if (ok) {
                    toast("Mother code pasted");
                    // short settle, then tapBindConfirm checks the code AGAIN and only then presses Confirm
                    if (Cfg.on("t_confirm")) postS(() -> tapBindConfirm(0), 200); else { profileBusy = false; OverlayService.hideForClose(false); }
                } else { toast("Mother code did not paste - Confirm not pressed"); OverlayService.missionFailed("Mother code did not paste"); }
            });
        });
    }

    /** Presses Confirm in the Bind dialog ONCE (only after the code really is in the box), then only WATCHES: the dialog closing = bound,
     *  "already bound" = bound. Confirm is pressed again only if the dialog is still there ~14 s after the press (max 3 presses). */
    private int confirmMiss, confirmGone;
    private void tapBindConfirm(int press) {
        if (press == 0) bindSuccessAt = 0;                                   // an old "success" toast must never count for this bind
        bindHide();
        final int token = bindRetryToken;
        try {
            java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
            if (alreadyBoundSeen(all)) { finishAlreadyBound(); return; }
            boolean dialog = !byLabel(all, "Cannot be bound", false).isEmpty() || bindFieldVisible(all);
            if (!dialog) {
                if (press == 0) {
                    if (confirmGone++ < 5) { postS(() -> tapBindConfirm(0), 400); return; }   // v3.12: the screen may just be re-drawing (keyboard): look again before walking back
                    confirmGone = 0; retryBind("Bind dialog gone before Confirm"); return;
                }   // no dialog and nothing pressed: NOT sure -> never leave the app, walk back and redo Bind
                verifyBindDone(token, press, 0);                                   // dialog closed after Confirm: make SURE before the mission counts as done
                return;
            }
            confirmGone = 0;
            if (press == 0 && bindRefill < 3) {                                   // last check BEFORE the first press: the box must still hold exactly the Mother code
                String mc = Codes.mother(this);
                if (!mc.isEmpty() && !fieldIsExactly(mc)) { bindRefill++; toast("Code not in the box - pasting again"); fillBindCode(0); return; }
            }
            if (press >= 3) { retryBind("Confirm did not work"); return; }          // not sure it is bound: stay in the app, redo Bind from the profile page
            AccessibilityNodeInfo cn = null;
            for (String bl : new String[]{"Confirm", "Bind"})                      // Mako: Confirm; Tigo / Niko: Bind
                if (cn == null) for (AccessibilityNodeInfo n : byLabel(all, bl, true)) if (n.isVisibleToUser()) { cn = n; break; }
            if (cn == null) {                                                     // button not readable yet: look again, never click blindly at once
                if (++confirmMiss < 5) { postS(() -> tapBindConfirm(press), 700); return; }
                android.util.DisplayMetrics dm = realDm();                        // really not readable: ONE tap by position
                float by = dm.heightPixels * 0.575f;
                if (!"Mako".equalsIgnoreCase(Cfg.targetApp())) {                  // Tigo / Niko: the Bind button is ~9 % of the screen below the code box (moves up when the keyboard is open)
                    for (AccessibilityNodeInfo f : all) if (isField(f) && f.isVisibleToUser()) {
                        android.graphics.Rect fr = new android.graphics.Rect();
                        f.getBoundsInScreen(fr);
                        if (fr.height() > 0) { by = fr.centerY() + dm.heightPixels * 0.09f; break; }
                    }
                }
                tapAt(dm.widthPixels * 0.50f, by);
            } else {
                // ONE well-aimed click per press. 1st / 3rd press: real touch on the button centre (Mako often ignores node clicks);
                // 2nd press (only if the first did nothing): node click.
                if (press % 2 == 0) {
                    android.graphics.Rect r = new android.graphics.Rect();
                    cn.getBoundsInScreen(r);
                    tapAt(r.centerX(), r.centerY());
                } else { try { clickNode(cn); } catch (Exception ignored) { } }
            }
            confirmMiss = 0;
            toast("Tapped Confirm");
            watchBindResult(token, press, android.os.SystemClock.uptimeMillis());
        } catch (Exception e) { profileBusy = false; }
    }

    /** An error message of the bind (wrong / used code ...) is on screen. */
    private boolean bindErrorVisible(java.util.List<AccessibilityNodeInfo> all) {
        for (String e : new String[]{"Invalid", "Incorrect", "Wrong code", "Failed", "does not exist", "not exist", "Network error", "Try again", "expired"})
            for (AccessibilityNodeInfo n : byLabel(all, e, false)) if (n.isVisibleToUser()) return true;
        return false;
    }

    /** The Bind dialog is gone after Confirm. That alone is NOT proof (keyboard / screen change / error). The mission counts as done only when, for ~3 s in a row,
     *  the dialog stays away, no error text shows and the app is still on its profile page; "already bound" counts at once. Anything else = not sure ->
     *  the app is NOT left: Bind is redone from the profile page (retryBind). */
    private void verifyBindDone(final int token, final int press, final int n) {
        postS(() -> {
            if (token != bindRetryToken) return;
            try {
                java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
                if (alreadyBoundSeen(all)) { finishAlreadyBound(); return; }
                boolean dialog = !byLabel(all, "Cannot be bound", false).isEmpty() || bindFieldVisible(all);
                if (dialog) { watchBindResult(token, press, android.os.SystemClock.uptimeMillis()); return; }   // it came back: keep watching / press again
                if (bindSuccessAt != 0 && System.currentTimeMillis() - bindSuccessAt < 10000 && !bindErrorVisible(all)) {   // the app said "success" and the dialog is gone: SURE -> finish now
                    bindSuccessAt = 0; profileBusy = false; toast("Bind confirmed"); OverlayService.missionDone(); return;
                }
                if (bindErrorVisible(all)) { retryBind("Bind error shown"); return; }
                boolean inApp = isProfileScreen(all) || tabBarVisible(all);
                final long nowV = android.os.SystemClock.uptimeMillis();
                if (n == 0) bindVerifyFrom = nowV;                                                              // REAL clock: the check lasts bind_stable_s seconds whatever the speed / scan time
                final long stableMs = Math.max(500L, Cfg.i("bind_stable_s") * 1000L);
                final long seen = nowV - bindVerifyFrom;
                if (!inApp) { if (seen >= stableMs + 3000L) { retryBind("Bind result not confirmed"); return; } verifyBindDone(token, press, n + 1); return; }   // screen changing: look again
                if (seen < stableMs) { verifyBindDone(token, press, n + 1); return; }                          // stable for bind_stable_s
                profileBusy = false;
                toast("Bind confirmed");
                OverlayService.missionDone();
            } catch (Exception e) { profileBusy = false; }
        }, 900);
    }

    /** After Confirm: NO more clicks. Poll until the dialog is gone / already-bound shows; after 14 s of nothing, press Confirm again. */
    private void watchBindResult(final int token, final int press, final long since) {
        postS(() -> {
            if (token != bindRetryToken) return;
            try {
                java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
                if (alreadyBoundSeen(all)) { finishAlreadyBound(); return; }
                boolean dialog = !byLabel(all, "Cannot be bound", false).isEmpty() || bindFieldVisible(all);
                if (!dialog) { verifyBindDone(token, press, 0); return; }
                if (android.os.SystemClock.uptimeMillis() - since >= Cfg.i("bind_result_s") * 1000L) { tapBindConfirm(press + 1); return; }
                watchBindResult(token, press, since);
            } catch (Exception e) { profileBusy = false; }
        }, 300);
    }

    private void waitBindDialog(final int attempt, final long since) {
        postS(() -> {
            try {
                java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
                if (alreadyBoundSeen(all)) { finishAlreadyBound(); return; }
                if (!byLabel(all, "Cannot be bound", false).isEmpty() || bindFieldVisible(all)) { fillBindCode(0); return; }   // dialog is up: paste now
                if (android.os.SystemClock.uptimeMillis() - since >= Cfg.i("bind_open_ms")) { tapBindInvitation(attempt + 1); return; }
                waitBindDialog(attempt, since);
            } catch (Exception e) { profileBusy = false; }
        }, 60);
    }

    /** After the scroll: tap the "Bind Invitation Code" row (real touch across the row, retried up to 3 times while it is still on screen). */
    private void tapBindInvitation(int attempt) {
        if (attempt == 0) bindRefill = 0;
        bindHide();
        try {
            java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
            if (alreadyBoundSeen(all)) { finishAlreadyBound(); return; }
            if (!byLabel(all, "Cannot be bound", false).isEmpty() || bindFieldVisible(all)) {   // the Bind Invitation Code dialog is open
                fillBindCode(0);
                return;
            }
            AccessibilityNodeInfo row = null;
            for (AccessibilityNodeInfo n : bindRows(all)) if (n.isVisibleToUser()) { row = n; break; }
            if (row == null) for (AccessibilityNodeInfo n : byLabel(all, "Invite to get bonus", false)) if (n.isVisibleToUser()) { row = n; toast("No Bind row on the page - opening 'Invite to get bonus'"); break; }   // Niko / Tigo page without a Bind row: the bind lives behind this row
            if (row == null || attempt >= 6 || (attempt > 0 && !isProfileScreen(all))) {   // not there / page already opened / enough tries
                if (row == null || attempt >= 6) { OverlayService.missionFailed("Bind row did not open"); return; }   // never leave the profile page idle
                profileBusy = false; return;
            }
            android.util.DisplayMetrics dm = realDm();
            android.graphics.Rect r = new android.graphics.Rect();
            row.getBoundsInScreen(r);
            boolean clicked = false;                                // ONE click per try (node click first; a real touch only if that failed / on retries)
            if (attempt % 2 == 0) { try { clickNode(row); clicked = true; } catch (Exception ignored) { } }   // node click, real touch, node click ... until the dialog opens
            if (!clicked) tapAt(Math.min(dm.widthPixels * 0.5f, Math.max(r.centerX(), dm.widthPixels * 0.3f)), r.centerY());
            toast("Tapped Bind Invitation Code");
            waitBindDialog(attempt, android.os.SystemClock.uptimeMillis());   // only WATCH for the dialog; tap the row again only if it never came
        } catch (Exception e) { profileBusy = false; }
    }

    /** REAL screen size in pixels (includes the navigation bar). getResources().getDisplayMetrics() leaves the nav bar out,
     *  so fractions of it land too high on screen - gestures use real screen coordinates. */
    private android.util.DisplayMetrics realDm() {
        android.util.DisplayMetrics m = new android.util.DisplayMetrics();
        try {
            ((android.view.WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(m);
            if (m.widthPixels > 0 && m.heightPixels > 0) return m;
        } catch (Exception ignored) { }
        return getResources().getDisplayMetrics();
    }

    /** Finds the profile tab: the RIGHT-MOST item of Mako's bottom tab bar (video / heart / chat / profile).
     *  Found by position, never by letter or colour, so it works for every account. Clickable nodes are preferred, but if the
     *  app does not flag its tabs as clickable any small visible node in the tab-bar band counts. The phone's own
     *  navigation bar (systemui) is ignored. */
    private AccessibilityNodeInfo findProfileTab(java.util.List<AccessibilityNodeInfo> all) {
        android.util.DisplayMetrics dm = realDm();
        android.graphics.Rect r = new android.graphics.Rect();
        for (String l : new String[]{"Me", "Profile", "Mine", "My", "Account", "Person"}) {          // tab named by text / description (Niko, Tigo ...)
            for (AccessibilityNodeInfo n : byLabel(all, l, true)) {
                if (!n.isVisibleToUser()) continue;
                n.getBoundsInScreen(r);
                if (r.width() > 0 && r.centerY() > dm.heightPixels * 0.80f && r.centerX() > dm.widthPixels * 0.55f) return n;
            }
        }
        AccessibilityNodeInfo best = null;
        for (int pass = 0; pass < 2 && best == null; pass++) {
            int bestX = -1;
            for (AccessibilityNodeInfo n : all) {
                if (!n.isVisibleToUser()) continue;
                if (pass == 0 && !n.isClickable()) continue;
                if ("com.android.systemui".contentEquals(String.valueOf(n.getPackageName()))) continue;
                n.getBoundsInScreen(r);
                if (r.centerY() < dm.heightPixels * 0.84f || r.centerY() > dm.heightPixels * 0.975f) continue;   // tab bar band only
                if (r.width() <= 0 || r.width() > dm.widthPixels * 0.36f) continue;                           // 3-tab bars (Niko / Tigo) have wider slots
                if (r.height() <= 0 || r.height() > dm.heightPixels * 0.12f) continue;
                if (r.centerX() > bestX) { bestX = r.centerX(); best = n; }
            }
            if (best != null && bestX <= dm.widthPixels * 0.70f) best = null;                               // must really be on the right
        }
        return best;
    }

    /** Taps the profile tab with a REAL touch (a node click often "succeeds" without doing anything). Each retry uses a
     *  slightly different spot: the node centre, then the usual spot, then a bit lower / further right. */
    /** Top edge (px) of the 3-button navigation bar (System UI window at the bottom); 93 % of the height when it cannot be read. */
    private float navBarTop(float H) {
        float top = H * 0.93f;
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                android.graphics.Rect b = new android.graphics.Rect();
                w.getBoundsInScreen(b);
                if (w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM
                        && b.top > H * 0.85f && b.height() < H * 0.12f && b.height() > 0) top = Math.min(top, b.top);
            }
        } catch (Exception ignored) { }
        return top;
    }

    private void tapProfile(java.util.List<AccessibilityNodeInfo> all, int attempt) {
        android.util.DisplayMetrics dm = realDm();
        float W = dm.widthPixels, H = dm.heightPixels;
        AccessibilityNodeInfo tab = findProfileTab(all);
        float x, y;
        if (tab != null && attempt % 4 == 3) {
            android.graphics.Rect r = new android.graphics.Rect();
            tab.getBoundsInScreen(r);
            x = r.centerX(); y = r.centerY();
        } else {
            final float px = Cfg.pct("prof_x"), py = Cfg.pct("prof_y");
            float[][] spots = {{px, py}, {px, py + 0.028f}, {px + 0.025f, py + 0.013f}, {px - 0.015f, py - 0.012f}, {px - 0.035f, py + 0.008f}};   // last spot: Niko's profile icon sits a little further left
            if ("Tigo".equalsIgnoreCase(Cfg.targetApp())) {                    // Tigo: 4-tab bar (play / globe / chat / person). Measured on 3 screenshots of the real screen (full height incl. nav bar):
                float yb = 0.909f;                                             // person icon centre = 90.9 % down (90.6 - 91.2 %), 88.1 % across (87.7 - 88.5 %); icon is ~3 % tall, so +-1.6 % still hits it
                float[] dy = {0f, -0.008f, 0.008f, -0.016f, 0.016f, 0f, -0.004f, 0.004f, -0.024f, 0.024f, 0.032f, -0.032f};
                float[] dx = {0.881f, 0.881f, 0.881f, 0.881f, 0.881f, 0.870f, 0.892f, 0.870f, 0.881f, 0.881f, 0.881f, 0.881f};
                spots = new float[12][];
                for (int k = 0; k < 12; k++) spots[k] = new float[]{dx[k], yb + dy[k]};
            }
            if ("Niko".equalsIgnoreCase(Cfg.targetApp())) {                    // Niko: dark 4-tab bar (home / hearts / chat / person). Measured on a real screenshot (full height incl. nav bar):
                float[] dy = {0f, -0.008f, 0.008f, -0.016f, 0.016f, 0f, -0.004f, 0.004f, -0.024f, 0.024f, 0.030f, -0.030f};   // person icon centre = 84.7 % across, 91.6 % down; icon ~3 % tall
                float[] dx = {0.847f, 0.847f, 0.847f, 0.847f, 0.847f, 0.835f, 0.860f, 0.835f, 0.847f, 0.847f, 0.847f, 0.847f};
                spots = new float[12][];
                for (int k = 0; k < 12; k++) spots[k] = new float[]{dx[k], 0.916f + dy[k]};
            }
            float[] sp = spots[(attempt + profileRound * 12) % spots.length];   // each new round (after the rest) continues with the next spots
            x = W * sp[0]; y = H * sp[1];
        }
        // NEVER touch the phone's own navigation bar: a tap there (Back / Home button) throws the app out of the home screen.
        y = Math.min(y, navBarTop(H) - H * 0.012f);
        android.graphics.Path path = new android.graphics.Path();
        path.moveTo(x, y);
        dispatchG(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                strokeOf(path, 0, Cfg.i("tap_ms") + 40 + (attempt % 3) * 70)).build(), null, null);   // press length changes every try (short / medium / long)
        toast("PROFILE tap try " + (attempt + 1) + " at " + posTxt(x, y) + (tab != null && attempt % 4 == 3 ? " (found icon node)" : " (fixed spot)"));
    }

    // ------------------------------------------------------------------ Birthday screen (Tigo / Niko): Year / Month / Day wheels -> 2000-01-01 -> Confirm

    private static final int BDAY_YEAR = 2000, BDAY_MONTH = 1, BDAY_DAY = 1;
    private long birthdayBusyUntil, birthdayConfirmAt;
    // v3.14: after Birthday -> Confirm the tool WAITS for Home (real time, never leaves the app), then taps the profile icon
    private long bdayConfirmedAt, bdayHomeWaitUntil, bdayLastProfile, bdayWaitToast;
    private int bdayPresses, bdayProfileTries;
    private boolean bdayDoneThisAccount;                      // Birthday was confirmed for this account: Tigo Home may be recognised by its Start button alone
    private static final long BDAY_HOME_WAIT_MS = 10_000L;    // real time without pressing Confirm again
    private int birthdayDir = 1;            // 1: a finger drag DOWN lowers the value, -1: it raises it (found out by looking at the result)
    private int birthdayLast = Integer.MIN_VALUE, birthdayStuck, birthdayBlind, birthdayConfirmTry, birthdayDrags;
    private String birthdayLastCol = "";

    private boolean birthdayVisible(java.util.List<AccessibilityNodeInfo> all) {
        return (!byLabel(all, "Birthday", false).isEmpty() || !byLabel(all, "Birth", false).isEmpty() || !byLabel(all, "Date of birth", false).isEmpty())
                && !byLabel(all, "Year", false).isEmpty() && !byLabel(all, "Month", false).isEmpty() && !byLabel(all, "Day", false).isEmpty();
    }

    /** Reads one wheel column: {selected value, its centre y, row pitch} or null when no number is readable. The selected row is the middle one. */
    private float[] readWheel(java.util.List<AccessibilityNodeInfo> all, AccessibilityNodeInfo header, String regex, float refY) {
        android.util.DisplayMetrics dm = realDm();
        android.graphics.Rect hr = new android.graphics.Rect(), r = new android.graphics.Rect();
        header.getBoundsInScreen(hr);
        java.util.List<float[]> rows = new java.util.ArrayList<>();
        for (AccessibilityNodeInfo n : all) {
            if (isField(n)) continue;
            String t = null;
            for (CharSequence c : new CharSequence[]{n.getText(), n.getContentDescription()}) {
                String x = c == null ? "" : c.toString().trim();
                if (x.matches(regex)) { t = x; break; }
            }
            if (t == null) continue;
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.top < hr.bottom || Math.abs(r.centerX() - hr.centerX()) > dm.widthPixels * 0.17f) continue;
            rows.add(new float[]{Integer.parseInt(t), r.centerY()});
        }
        if (rows.isEmpty()) return null;
        java.util.Collections.sort(rows, (a, b) -> Float.compare(a[1], b[1]));
        float[] mid = rows.get(rows.size() / 2);
        if (refY >= 0) {                                                        // other wheels: the row level with the Year wheel's selected row (a wheel may have blank rows below / above)
            float bd = Float.MAX_VALUE;
            for (float[] rw : rows) { float d = Math.abs(rw[1] - refY); if (d < bd) { bd = d; mid = rw; } }
        }
        float pitch = rows.size() >= 2 ? (rows.get(rows.size() - 1)[1] - rows.get(0)[1]) / (rows.size() - 1) : dm.heightPixels * 0.073f;
        return new float[]{mid[0], mid[1], Math.max(pitch, dm.heightPixels * 0.03f)};
    }

    /** Drags the wheel in column x by {@code rows} rows (rows > 0: finger down). Slow, so the wheel does not fling past the target. */
    private void wheelDrag(float x, float y, float rows, float pitch) {
        android.graphics.Path p = new android.graphics.Path();
        p.moveTo(x, y);
        p.lineTo(x, y + rows * pitch);
        long dur = 450 + (long) (Math.abs(rows) * 60);
        dispatchG(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                strokeOf(p, 0, dur)).build(), null, null);
        birthdayBusyUntil = android.os.SystemClock.uptimeMillis() + Cfg.msSafe(dur + 900);
    }

    /** True while the Birthday screen is on: sets Year 2000, Month 01, Day 01 (whatever the wheels show first), then presses Confirm. */
    private boolean handleBirthday(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3) return false;
        if (!birthdayVisible(all)) { birthdayLast = Integer.MIN_VALUE; birthdayStuck = 0; birthdayBlind = 0; birthdayConfirmTry = 0; birthdayDrags = 0; birthdayDir = 1; birthdayLastCol = ""; bdayPresses = 0; bdayProfileTries = 0; return false; }
        pastLogin = true;                                                      // Birthday screen = signed in
        if (now < birthdayBusyUntil) return true;
        android.util.DisplayMetrics dm = realDm();
        String[] names = {"Year", "Month", "Day"};
        String[] regex = {"(19|20)\\d\\d", "\\d{1,2}", "\\d{1,2}"};
        int[] want = {BDAY_YEAR, BDAY_MONTH, BDAY_DAY};
        boolean allOk = true;
        float refY = -1f;
        for (int i = 0; i < 3; i++) {
            java.util.List<AccessibilityNodeInfo> hl = byLabel(all, names[i], true);
            if (hl.isEmpty()) hl = byLabel(all, names[i], false);
            if (hl.isEmpty()) return false;
            AccessibilityNodeInfo head = hl.get(0);
            float[] w = readWheel(all, head, regex[i], refY);
            if (i == 0 && w != null) refY = w[1];
            android.graphics.Rect hr = new android.graphics.Rect();
            head.getBoundsInScreen(hr);
            if (w == null) {                                                   // numbers not readable: one blind drag on the Year wheel (16 rows), then Confirm
                if (i == 0 && birthdayBlind < 1) {
                    birthdayBlind++;
                    wheelDrag(hr.centerX(), dm.heightPixels * 0.34f, 16 * (birthdayDir), dm.heightPixels * 0.0735f);
                    toast("Birthday: year wheel not readable - dragging blind");
                    return true;
                }
                continue;
            }
            int cur = (int) w[0];
            if (cur == want[i]) { if (birthdayLastCol.equals(names[i])) { birthdayLast = Integer.MIN_VALUE; birthdayStuck = 0; } continue; }
            allOk = false;
            if (birthdayLastCol.equals(names[i]) && birthdayLast != Integer.MIN_VALUE) {      // look at what the last drag did
                int moved = cur - birthdayLast;
                int needed = want[i] - birthdayLast;
                if (moved == 0) { if (++birthdayStuck >= 2) { birthdayDir = -birthdayDir; birthdayStuck = 0; } }
                else if (Integer.signum(moved) != Integer.signum(needed)) birthdayDir = -birthdayDir;   // wrong way: turn round
                else birthdayStuck = 0;
            }
            birthdayLast = cur; birthdayLastCol = names[i];
            int diff = cur - want[i];                                           // > 0: the value must go DOWN
            float rows = Math.min(Math.abs(diff), 9);
            float dir = (diff > 0 ? 1 : -1) * birthdayDir;                      // finger down (+) lowers the value while birthdayDir == 1
            birthdayDrags++;
            wheelDrag(hr.centerX(), w[1], dir * rows, w[2]);
            toast("Birthday: " + names[i] + " " + cur + " -> " + want[i]);
            return true;
        }
        if (!allOk && birthdayDrags < 12) return true;                                  // wheels will not move to 2000-01-01 after 12 drags: the arrow is pressed anyway (the date shown is accepted by the app)
        if (bdayPresses >= 2) {                                                          // Confirm pressed twice with the right date: stop hammering it, WAIT for Home
            final long waited = now - bdayConfirmedAt;                                   // real time (never shortened by the speed)
            if (waited < BDAY_HOME_WAIT_MS) {
                if (waited > 2500L && now - bdayLastProfile > 2500L && bdayProfileTries < 6 && Cfg.on("t_profile")) {
                    bdayLastProfile = now; profileTapAt = now;                           // Home gives no readable texts: tap the profile icon by position, a new spot each try
                    toast("Birthday confirmed - Home not readable, tapping the profile icon (try " + (bdayProfileTries + 1) + ")");
                    tapProfile(all, bdayProfileTries++);
                } else if (now - bdayWaitToast > 4000L) {
                    bdayWaitToast = now;
                    toast("Birthday confirmed - waiting for the Home screen");
                }
                return true;
            }
            bdayPresses = 0; bdayProfileTries = 0;                                       // 10 s and the Birthday screen is still there: press Confirm again
        }
        if (now - birthdayConfirmAt < Math.max(Cfg.msSafe(900L), 1400L)) return true;   // real-time gap: at a very high speed Confirm used to be hit every 0.35 s                      // pressed and the Birthday screen is still here after 0.9 s: check the wheels, press again
        birthdayConfirmAt = now;
        AccessibilityNodeInfo btn = null;
        {   // the Birthday Confirm is the LOWEST one (the Gender page keeps a stale Confirm higher up)
            int low = -1; android.graphics.Rect cr = new android.graphics.Rect();
            for (AccessibilityNodeInfo n : byLabel(all, "Confirm", true)) { if (!n.isVisibleToUser()) continue; n.getBoundsInScreen(cr); if (cr.centerY() > low) { low = cr.centerY(); btn = n; } }
        }
        if (btn == null) for (AccessibilityNodeInfo n : byLabel(all, "Continue", true)) if (n.isVisibleToUser()) { btn = n; break; }
        if (btn == null) for (AccessibilityNodeInfo n : byLabel(all, "Next", true)) if (n.isVisibleToUser()) { btn = n; break; }
        if (btn == null) {                                                     // Niko: icon-only arrow button -> the lowest wide node under the wheels (clickable ones first)
            android.graphics.Rect br = new android.graphics.Rect();
            for (int pass = 0; pass < 2 && btn == null; pass++) {
                int bestTop = -1;
                for (AccessibilityNodeInfo n : all) {
                    if (!n.isVisibleToUser() || (pass == 0 && !n.isClickable())) continue;
                    if ("com.android.systemui".contentEquals(String.valueOf(n.getPackageName()))) continue;
                    n.getBoundsInScreen(br);
                    if (br.width() < dm.widthPixels * 0.4f || br.width() > dm.widthPixels * 0.95f || br.top < dm.heightPixels * 0.6f || br.height() > dm.heightPixels * 0.2f) continue;
                    if (br.top > bestTop) { bestTop = br.top; btn = n; }
                }
            }
        }
        // Press, a different way every time until the screen is gone: node click, REAL tap on the node centre, then real taps by position
        // (the arrow button of Niko: centre of the screen, ~84.8 % down, i.e. a bit above the phone's navigation bar).
        final int t = birthdayConfirmTry++;
        bdayConfirmedAt = now; bdayPresses++; bdayDoneThisAccount = true; bdayHomeWaitUntil = now + 45_000L;
        if (btn == null && "Tigo".equalsIgnoreCase(Cfg.targetApp())) {                   // Tigo has no arrow button: no Confirm = the page is gone -> no blind tap, wait for Home
            toast("Birthday: Confirm button gone - waiting for the Home screen");
            return true;
        }
        final boolean labelBtn = btn != null && (labelIs(btn, "Confirm", true) || labelIs(btn, "Continue", true) || labelIs(btn, "Next", true));
        // Same way as the Gender arrow (which works): try 0 node click, 1 real tap on the node centre, 2 / 3 real taps by position, then round again.
        final int m = t % 4;
        if (btn != null && m == 0) { toast("Birthday arrow try " + (t + 1) + ": node click"); clickNode(btn); }
        else if (btn != null && m == 1) {
            android.graphics.Rect r = new android.graphics.Rect();
            btn.getBoundsInScreen(r);
            toast("Birthday arrow try " + (t + 1) + ": touch on the found button");
            tapAt(r.centerX(), r.centerY());
        } else if (btn != null && labelBtn) {
            android.graphics.Rect r = new android.graphics.Rect();
            btn.getBoundsInScreen(r);
            toast("Birthday arrow try " + (t + 1) + ": touch on the label button");
            tapAt(r.centerX(), r.centerY());
        } else {
            float[] ys = {0.834f, 0.824f, 0.844f, 0.814f, 0.854f, 0.834f};          // Niko arrow button: centre 48.5 % across, 83.4 % down (measured, full height incl. nav bar); the button is ~6 % tall
            float yy = ys[t % ys.length];
            android.graphics.Path bp = new android.graphics.Path();
            float bx = dm.widthPixels * 0.485f, by = dm.heightPixels * yy;
            by = safeY(by);
            bp.moveTo(bx, by);
            toast("Birthday arrow try " + (t + 1) + ": position tap at " + posTxt(bx, by) + (btn == null ? " (no button node found)" : " (found node was NOT used)"));
            dispatchG(new android.accessibilityservice.GestureDescription.Builder().addStroke(
                    strokeOf(bp, 0, Cfg.i("tap_ms") + (t % 3) * 70)).build(), null, null);
        }
        return true;
    }

    private int genderStage, genderBlind;      // 0 = Male not tapped yet on this visit of the Gender screen, 1 = Male tapped: now the confirm button
    private int genderMaleTaps;                // Male taps in this round (a second tap "makes sure" when the app does not show which one is selected)

    /** Is Male really selected? 1 = a Male-column node says selected / checked, -1 = the Female column says so (wrong one), 0 = the app does not tell. */
    private int genderSelection(java.util.List<AccessibilityNodeInfo> all, AccessibilityNodeInfo male, AccessibilityNodeInfo female) {
        try {
            android.util.DisplayMetrics dm = realDm();
            android.graphics.Rect mr = new android.graphics.Rect(), fr = new android.graphics.Rect(), r = new android.graphics.Rect();
            male.getBoundsInScreen(mr); female.getBoundsInScreen(fr);
            boolean mSel = false, fSel = false;
            for (AccessibilityNodeInfo n : all) {
                if (!n.isVisibleToUser() || !(n.isSelected() || n.isChecked())) continue;
                n.getBoundsInScreen(r);
                if (r.width() <= 0 || r.width() > dm.widthPixels * 0.6f || r.centerY() > mr.bottom + dm.heightPixels * 0.05f || r.centerY() < mr.top - dm.heightPixels * 0.25f) continue;   // only the avatar / label row
                if (Math.abs(r.centerX() - mr.centerX()) < Math.abs(r.centerX() - fr.centerX())) mSel = true; else fSel = true;
            }
            return mSel && !fSel ? 1 : (fSel && !mSel ? -1 : 0);
        } catch (Exception e) { return 0; }
    }

    /** The button under Male / Female, whatever it is called (Continue, Confirm, Next, Done, Submit, OK ...). If no known label is readable,
     *  the topmost wide visible button below the Male row is used (so Mako, Tigo, Niko and any other wording all work). */
    private AccessibilityNodeInfo findGenderButton(java.util.List<AccessibilityNodeInfo> all, AccessibilityNodeInfo male) {
        for (String l : new String[]{"Continue", "Confirm", "Next", "Done", "Submit", "OK", "Save", "Proceed"}) {
            for (AccessibilityNodeInfo n : byLabel(all, l, true)) if (n.isVisibleToUser()) return n;
        }
        android.util.DisplayMetrics dm = realDm();
        android.graphics.Rect mr = new android.graphics.Rect(), r = new android.graphics.Rect();
        male.getBoundsInScreen(mr);
        AccessibilityNodeInfo best = null;
        for (int pass = 0; pass < 2 && best == null; pass++) {                  // pass 0: clickable nodes; pass 1: any wide node (an icon-only arrow button may not be flagged clickable)
            int bestTop = Integer.MAX_VALUE;
            for (AccessibilityNodeInfo n : all) {
                if (!n.isVisibleToUser() || (pass == 0 && !n.isClickable())) continue;
                if ("com.android.systemui".contentEquals(String.valueOf(n.getPackageName()))) continue;
                n.getBoundsInScreen(r);
                if (r.width() < dm.widthPixels * 0.4f || r.top <= mr.bottom || r.height() > dm.heightPixels * 0.25f || r.height() < dm.heightPixels * 0.03f) continue;
                if (r.top < bestTop) { bestTop = r.top; best = n; }
            }
        }
        return best;
    }

    /** Select Male by tapping the AVATAR picture above the label (the app only reacts to a tap on the picture / the man icon, not on the text).
     *  Attempt 0: real tap on the avatar centre; 1: real tap on the man icon between avatar and label; 2: click the avatar node (if readable);
     *  3: real tap on the label itself.  The avatar is found as the visible node right above the Male label (same column), else by position. */
    private void pressMale(java.util.List<AccessibilityNodeInfo> all, AccessibilityNodeInfo male, int attempt) {
        android.util.DisplayMetrics dm = realDm();
        android.graphics.Rect mr = new android.graphics.Rect(), r = new android.graphics.Rect();
        male.getBoundsInScreen(mr);
        AccessibilityNodeInfo avatar = null; int bestBottom = Integer.MIN_VALUE;
        for (AccessibilityNodeInfo n : all) {
            if (n == male || !n.isVisibleToUser()) continue;
            if ("com.android.systemui".contentEquals(String.valueOf(n.getPackageName()))) continue;
            n.getBoundsInScreen(r);
            if (r.width() < dm.widthPixels * 0.12f || r.width() > dm.widthPixels * 0.45f) continue;          // avatar-sized
            if (Math.abs(r.width() - r.height()) > r.width() * 0.35f) continue;                              // roughly round / square
            if (r.bottom > mr.top + 4 || r.bottom < mr.top - dm.heightPixels * 0.25f) continue;              // directly above the label
            if (Math.abs(r.centerX() - mr.centerX()) > dm.widthPixels * 0.12f) continue;                     // same column
            if (r.bottom > bestBottom) { bestBottom = r.bottom; avatar = n; }
        }
        float ax, ay;
        if (avatar != null) { avatar.getBoundsInScreen(r); ax = r.centerX(); ay = r.centerY(); }
        else { ax = mr.centerX(); ay = mr.centerY() - dm.widthPixels * 0.33f; }                              // avatar centre is ~1/3 of the screen width above the label
        switch (attempt % 4) {
            case 0: tapAt(ax, ay); break;
            case 1: tapAt(mr.centerX(), mr.centerY() - dm.widthPixels * 0.08f); break;                       // the man icon just above the word "Male"
            case 2: if (avatar != null) clickNode(avatar); else tapAt(ax, ay + dm.widthPixels * 0.03f); break;
            default: tapAt(mr.centerX(), mr.centerY());
        }
    }

    /** "Gender" screen (Mako: Male/Female then Continue appears; Tigo/Niko: Male/Female + Confirm): tap Male, then the button under it, whatever its name. */
    private boolean handleGender(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 3) return false;
        java.util.List<AccessibilityNodeInfo> male = byLabel(all, "Male", true);     // exact: never matches "Female"
        java.util.List<AccessibilityNodeInfo> female = byLabel(all, "Female", true);
        if (male.isEmpty() || female.isEmpty()) { genderStage = 0; genderBlind = 0; genderMaleTaps = 0; return false; }
        if (byLabel(all, "Gender", true).isEmpty() && byLabel(all, "Gender cannot be changed", false).isEmpty()) return false;
        pastLogin = true;                                                      // Gender screen = signed in
        lastGenderSeenAt = now;                                                // Tigo / Niko: the next 30 s are the dangerous ones (Back on the new Home = app thrown out)
        if (now - lastGenderTap < Math.max(60L, Cfg.ms(600L))) return true;      // Male -> Confirm right after each other (the code below still checks Male really is selected)
        lastGenderTap = now;
        AccessibilityNodeInfo btn = findGenderButton(all, male.get(0));
        // stage 0: select Male.  stage 1: press the button, but only when it is not clearly disabled (Tigo's Confirm is grey until Male is selected).
        // stage 2: the button was pressed and the Gender screen is STILL here 0.6 s later -> it did not work: Male again, then the button again ... until the screen is gone.
        final int sel = genderSelection(all, male.get(0), female.get(0));
        if (genderStage == 1 && ((btn != null && !btn.isEnabled()) || sel < 0)) genderStage = 0;       // Male did not register (button still grey / Female is the selected one): select it again
        if (genderStage == 0 || genderStage == 2) {
            pressMale(all, male.get(0), genderTry++);                  // taps the avatar picture / man icon
            genderStage = 1; genderMaleTaps = 1;
            toast("Gender screen: Male tapped");
            return true;
        }
        // Male was tapped. Be SURE before Confirm: the app shows it (selected node / enabled button) or Male is tapped once more.
        if (sel <= 0 && genderMaleTaps < 2 && !(btn != null && btn.isEnabled() && sel == 1)) {
            genderMaleTaps++;
            pressMale(all, male.get(0), genderTry++);
            toast("Gender screen: Male tapped again (making sure)");
            return true;
        }
        if (btn != null) {
            press(btn, genderTry++, 0);
            genderStage = 2;
            toast("Gender screen: pressed the button");
        } else {
            if ("Niko".equalsIgnoreCase(Cfg.targetApp())) {                                      // Niko: icon-only arrow without any readable node -> tap its usual spot (bottom centre) at once
                android.util.DisplayMetrics dm = realDm();
                float[][] arrow = {{0.5f, 0.85f}, {0.5f, 0.81f}, {0.5f, 0.89f}, {0.88f, 0.85f}, {0.5f, 0.77f}};   // a different spot on every retry until the screen is gone
                float[] ap = arrow[genderTry++ % arrow.length];
                tapAt(dm.widthPixels * ap[0], dm.heightPixels * ap[1]);
                genderStage = 2;
                toast("Gender screen: arrow button (by position)");
                return true;
            }
            pressMale(all, male.get(0), genderTry++);                  // no button yet (Mako shows it only after Male): tap Male again
            toast("Gender screen: Male selected");
        }
        return true;
    }

    /** Nodes of every app window except our own (the active-window root alone can miss the terms screen). */
    private java.util.List<AccessibilityNodeInfo> scanCache;
    private long scanAt;

    private java.util.List<AccessibilityNodeInfo> allWindowNodes() {
        long t0 = android.os.SystemClock.uptimeMillis();
        if (scanCache != null && t0 - scanAt < 60) return new java.util.ArrayList<>(scanCache);   // same tick: do not scan again
        java.util.List<AccessibilityNodeInfo> l = new java.util.ArrayList<>();
        final int gen0 = stopGen;
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                if (w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;   // keyboard keys: slow to read, never needed
                if (stopGen != gen0) break;                                           // STOP pressed: stop scanning at once
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || getPackageName().equals(String.valueOf(r.getPackageName()))) continue;
                walk(r, l, 0);
            }
        } catch (Exception ignored) { }
        if (l.isEmpty()) {
            AccessibilityNodeInfo r = getRootInActiveWindow();
            if (r != null && !getPackageName().equals(String.valueOf(r.getPackageName()))) walk(r, l, 0);
        }
        scanCache = l; scanAt = android.os.SystemClock.uptimeMillis();
        return new java.util.ArrayList<>(l);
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
                if ((long) wb.width() * wb.height() > screenArea * 0.25f) continue;   // real app windows are big (v3.20: a wide but short overlay strip around the bubble now counts too)
                if (!android.graphics.Rect.intersects(wb, target)) continue;
                long area = (long) wb.width() * wb.height();
                if (area < bestArea) { bestArea = area; best = new android.graphics.Rect(wb); }
            }
        } catch (Exception ignored) { }
        return best;
    }

    /** Press-and-hold the blocker, then drag it straight up the screen, and run {@code after} when the drag is over. */
    private void dragAway(android.graphics.Rect b, final Runnable after) { dragAway(b, after, Cfg.i("hold_ms"), Cfg.i("drag_ms")); }

    private void dragAway(android.graphics.Rect b, final Runnable after, final int holdMs, final int moveMs) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        final float sx = b.centerX(), sy = b.centerY(), ty = dm.heightPixels * Cfg.pct("drag_to");
        final android.graphics.Path hold = new android.graphics.Path(), move = new android.graphics.Path();
        hold.moveTo(sx, sy);
        move.moveTo(sx, sy);
        move.lineTo(sx, ty);
        final android.accessibilityservice.GestureDescription.StrokeDescription s1 =
                strokeOf(hold, 0, holdMs, true);   // press and hold
        boolean ok = dispatchG(new android.accessibilityservice.GestureDescription.Builder().addStroke(s1).build(),
                new GestureResultCallback() {
                    @Override public void onCompleted(android.accessibilityservice.GestureDescription d) {
                        android.accessibilityservice.GestureDescription.StrokeDescription s2 = contStroke(s1, move, 0, moveMs, false);   // ...then drag up
                        boolean ok2 = dispatchG(new android.accessibilityservice.GestureDescription.Builder().addStroke(s2).build(),
                                new GestureResultCallback() {
                                    @Override public void onCompleted(android.accessibilityservice.GestureDescription d2) { postS(after, 300); }
                                    @Override public void onCancelled(android.accessibilityservice.GestureDescription d2) { postS(after, 300); }
                                }, null);
                        if (!ok2) after.run();
                    }
                    @Override public void onCancelled(android.accessibilityservice.GestureDescription d) { after.run(); }
                }, null);
        if (!ok) after.run();
    }

    /** Google's "I agree" ignores / blocks touches while another app's window (our floating tool) is drawn over the screen. So the tool is made fully invisible and
     *  touch-through for the tap and shown again ~2 s later (hideForClose also has its own safety restore). */
    private void pressAgreeHidden(final int tryNo) {
        OverlayService.hideForClose(true);
        postS(() -> {
            pressAgree(tryNo);
            postS(() -> OverlayService.hideForClose(false), 1800);
        }, 300);
    }

    /** ONE tap on "I agree". Even tries: node click; odd tries: real touch on the button centre. No follow-up tap here:
     *  handleAgree() watches what happens (loading / screen gone) and only taps again if the screen clearly did not react. */
    private void pressAgree(int attempt) {
        try {
            java.util.List<AccessibilityNodeInfo> a1 = byLabel(allWindowNodes(), "I agree", true);
            if (a1.isEmpty()) return;
            AccessibilityNodeInfo n = a1.get(0);
            android.graphics.Rect r = new android.graphics.Rect();
            n.getBoundsInScreen(r);
            int m = attempt % 3;                                         // three different ways, one after the other, until the screen is gone
            if (m == 0 || r.width() <= 0) clickNode(n);
            else if (m == 1) tapAt(r.left + r.width() * 0.15f, r.centerY());                  // v3.20: left edge of the button (the bubble covers its centre / right)
            else tapAt(r.left + r.width() * 0.15f, r.bottom - r.height() * 0.2f);          // v3.20: bottom-left corner of the button: the bubble sits on its upper right, so this part is free
            toast("Tapped I agree (try " + (attempt + 1) + ")");
        } catch (Exception ignored) { }
    }

    private long agreeLastTap, agreeLoadUntil, agreeLastSeen;
    /** "I agree" was reached for this clone: a Google error after it is answered with Force stop + the SAME clone (no Back retries). */
    private boolean agreedOnce, forceStopNext;
    private int agreeTaps;

    /** A spinner (ProgressBar) is showing = Google is working. */
    private boolean spinnerVisible(java.util.List<AccessibilityNodeInfo> all) {
        for (AccessibilityNodeInfo n : all) if (n.isVisibleToUser() && String.valueOf(n.getClassName()).contains("ProgressBar")) return true;
        return false;
    }

    private long chooseBusyUntil, chooseEmptySince, chooseAddAt;
    private int chooseAddTaps;

    /** Google's "Choose an account to continue to Mako" screen. It does not always appear (e.g. after a Back/retry
     *  Google may remember the account instead of showing a fresh "Work email" box) - when it does, this taps the
     *  pending email's row to sign in with it, instead of "Add another account". */
    private boolean handleChooseAccount(long now) {
        java.util.List<AccessibilityNodeInfo> all = allWindowNodes();
        if (all.size() < 2) return false;
        if (byLabel(all, "Choose an account", false).isEmpty() || byLabel(all, "Add another account", false).isEmpty()) { chooseEmptySince = 0; chooseAddTaps = 0; return false; }   // not the chooser
        if (now < chooseBusyUntil) return true;
        AccessibilityNodeInfo row = findAccountRow(all);
        if (row == null) {                                                       // no account listed: after a short look press "Add another account" itself (never an empty spot)
            if (chooseEmptySince == 0) chooseEmptySince = now;
            if (now - chooseEmptySince < Cfg.msLoad(2500L)) return true;             // list may still be rendering
            if (chooseAddTaps > 0 && now - chooseAddAt < 6000) return true;      // tapped a moment ago: watch first
            for (AccessibilityNodeInfo an : byLabel(all, "Add another account", false)) {
                if (!an.isVisibleToUser()) continue;
                chooseAddAt = now;
                if (chooseAddTaps++ % 2 == 0) clickNode(an);
                else { android.graphics.Rect ar2 = new android.graphics.Rect(); an.getBoundsInScreen(ar2); tapAt(ar2.centerX(), ar2.centerY()); }
                toast("Choose an account: Add another account");
                break;
            }
            return true;
        }
        chooseEmptySince = 0;
        chooseBusyUntil = now + Cfg.msSafe(4000);
        final android.graphics.Rect r = new android.graphics.Rect();
        row.getBoundsInScreen(r);
        clickNode(row);
        toast("Choosing the account to continue");
        postS(() -> {
            try {
                if (byLabel(allWindowNodes(), "Choose an account", false).isEmpty()) return;   // gone: the click worked
                if (r.width() > 0) tapAt(r.centerX(), r.centerY());                              // still there: real tap
            } catch (Exception ignored) { }
        }, 1200);
        return true;
    }

    /** The account row (an email-looking label, never "Add another account"). Prefers the pool's pending email if its
     *  text is on screen, otherwise the first account row found - the chooser normally lists just the one account. */
    private AccessibilityNodeInfo findAccountRow(java.util.List<AccessibilityNodeInfo> all) {
        String want = OverlayService.readyMode ? "" : norm(QueueStore.lastEmail);   // READY: no pool mail, take the account Google shows
        AccessibilityNodeInfo fallback = null;
        for (AccessibilityNodeInfo n : all) {
            if (isField(n)) continue;
            String t = norm(n.getText());
            if (t.isEmpty() || !t.contains("@") || t.contains("add another account")) continue;
            if (!want.isEmpty() && t.equals(want)) return n;
            if (fallback == null) fallback = n;
        }
        return fallback;
    }

    /** Google "Welcome" terms screen: slide our tool up, drag Mako's floating bubble off the button, then tap "I agree". */
    private boolean handleAgree(long now) {
        // v3.20: the button is found by the window itself (no tree walk); the full scan is only the fallback
        java.util.List<AccessibilityNodeInfo> all = null;
        java.util.List<AccessibilityNodeInfo> agree = new java.util.ArrayList<>();
        AccessibilityNodeInfo qa = quickNode("I agree");
        if (qa != null) agree.add(qa);
        else {
            all = allWindowNodes();
            if (all.size() < 2) return false;
            agree = byLabel(all, "I agree", true);
        }
        if (agree.isEmpty()) {
            if (agreeTaps > 0 && now - agreeLastSeen > 3000) { agreeTaps = 0; OverlayService.restoreAfterDrag(); }          // the screen is gone for good: the next terms screen starts fresh
            return false;
        }
        // The terms texts are not always readable: an "I agree" button that does not belong to the clone app itself (Google's own page) is enough.
        boolean foreign = !String.valueOf(agree.get(0).getPackageName()).equals(cloneAppPkg);
        boolean terms = foreign || quickShown("Terms of Service", "Privacy Policy");
        if (!terms && all != null) terms = !byLabel(all, "Terms of Service", false).isEmpty() || !byLabel(all, "Privacy Policy", false).isEmpty();
        if (!terms && !foreign) return false;
        agreeLastSeen = now;
        agreedOnce = true;
        // Loading AFTER a tap = Google is working: wait (but not for ever: a stray spinner must not block the retries). Before the first tap nothing blocks.
        if (agreeTaps > 0 && now - agreeLastTap < 25_000L) {
            if (all == null) all = allWindowNodes();
            if (loadingVisible(all) || spinnerVisible(all)) { agreeLoadUntil = now + 3000; return true; }
        }
        if (now < agreeLoadUntil) return true;                                       // loading only just stopped: give the screen a moment to change
        if (agreeTaps > 0 && now - agreeLastTap < (agreeTaps == 1 ? 600 : 1200)) return true;   // v3.20: 2nd try after 0.6 s (was 1.2 s)                 // v3.18: re-tap after 1.2 s (was 2 s) if the screen did not react                 // tapped a moment ago: wait and watch, then tap again (a different way) if the screen is still there
        if (now < agreeBusyUntil) return true;
        final android.graphics.Rect ar = new android.graphics.Rect();
        agree.get(0).getBoundsInScreen(ar);
        if (agreeTaps == 0 && (!Cfg.on("t_drag") || findBlocker(ar) == null)) {      // v3.20: nothing (Mako bubble / popup) covers the button: node click RIGHT NOW. If something covers it, the drag-away below runs first, as before.
            agreeTaps++;
            agreeLastTap = now;
            agreeBusyUntil = now + 350L;
            clickNode(agree.get(0));
            toast("Tapped I agree (fast)");
            return true;
        }
        final long wait = OverlayService.dragToTop() ? 260 : 0;                      // v3.20: our tool slides up in ~240 ms (was a fixed 500 ms wait)
        agreeBusyUntil = now + Cfg.msSafe(wait + 2300);                                   // one sequence at a time
        final int tryNo = agreeTaps++;
        agreeLastTap = now;
        postS(() -> {
            try {
                final android.graphics.Rect blocker = Cfg.on("t_drag") ? findBlocker(ar) : null;
                if (blocker == null) { pressAgreeHidden(tryNo); return; }
                toast("Dragging the floating bubble away");
                // v3.20: after the drag LOOK whether the bubble is really gone; if it still covers the button, drag it again slowly (long press 400 ms, 600 ms move) - a bubble
                // often ignores a very short press-and-flick - and only then press I agree.
                dragAway(blocker, () -> {
                    android.graphics.Rect again = findBlocker(ar);
                    if (again == null) { pressAgreeHidden(tryNo); return; }
                    toast("Bubble still on I agree - dragging it slowly");
                    dragAway(again, () -> pressAgreeHidden(tryNo), 400, 600);
                });
            } catch (Exception e) { pressAgreeHidden(tryNo); }
        }, wait);
        return true;
    }

    /** Re-checks the screen every ~0.9 s so a screen that loads late is never missed (events alone can be throttled away). */
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            try { maybeHandleGender(); } catch (Exception ignored) { }
            h.postDelayed(this, Cfg.i("poll_ms"));
        }
    };

    /** Looks for the Google mail / password screen on its OWN clock (the "Mail / Password" speed slider, live), so the ALL speed never changes it. */
    private final Runnable pasteTicker = new Runnable() {
        @Override public void run() {
            try {
                if (OverlayService.running && OverlayService.autoOn && !resetBusy && !inClose && !inCheck) handleSignIn();
            } catch (Throwable ignored) { }
            h.postDelayed(this, Math.max(15L, Cfg.msp(60L)));
        }
    };

    @Override protected void onServiceConnected() { Cfg.init(this); instance = this; h.removeCallbacks(ticker); h.post(ticker); h.removeCallbacks(pasteTicker); h.post(pasteTicker); }

    private long lastInstallTap;

    /** Auto-update: when Android's installer asks "Do you want to update this app?", tap Install/Update by itself. */
    private void autoTapInstaller(AccessibilityEvent e) {
        try {
            if (System.currentTimeMillis() > Updater.assistUntil) return;
            String pk = String.valueOf(e.getPackageName()).toLowerCase();
            if (!(pk.contains("packageinstaller") || pk.contains("permissioncontroller") || pk.equals("android"))) return;
            long now = System.currentTimeMillis();
            if (now - lastInstallTap < 700) return;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            String[] labels = {"install", "update", "install anyway", "update anyway", "ইনস্টল", "আপডেট", "ইনস্টল করুন", "আপডেট করুন", "install without scanning"};
            for (String lb : labels) {
                java.util.List<AccessibilityNodeInfo> hits = root.findAccessibilityNodeInfosByText(lb);
                if (hits == null) continue;
                for (AccessibilityNodeInfo n : hits) {
                    CharSequence t = n.getText();
                    if (t == null || !t.toString().trim().equalsIgnoreCase(lb)) continue;
                    AccessibilityNodeInfo x = n;
                    for (int i = 0; i < 4 && x != null && !x.isClickable(); i++) x = x.getParent();
                    if (x != null && x.isEnabled() && x.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { lastInstallTap = now; return; }
                }
            }
        } catch (Throwable ignored) { }
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        int type = e.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) autoTapInstaller(e);
        if (type == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {            // toasts arrive here
            try {
                StringBuilder sb = new StringBuilder();
                for (CharSequence c : e.getText()) if (c != null) sb.append(c).append(' ');
                String tx = norm(sb.toString());
                if (isAlreadyBoundText(tx)) alreadyBoundAt = System.currentTimeMillis();
                else if (!getPackageName().equals(String.valueOf(e.getPackageName())) && (tx.contains("success") || tx.contains("bound successfully") || tx.contains("bind successful"))) bindSuccessAt = System.currentTimeMillis();
            } catch (Exception ignored) { }
            return;
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            maybeHandleGender();
            return;
        }
        AccessibilityNodeInfo src = e.getSource();
        if (src != null && src.isEditable() && !getPackageName().equals(String.valueOf(src.getPackageName()))) {
            lastEditable = src;   // remember the last field the user focused
        }
    }

    private Runnable volStop;

    /** Hold Volume Down for 1 s while a job runs = STOP (works even where the floating STOP button is hidden, e.g. some Recents screens). */
    @Override protected boolean onKeyEvent(android.view.KeyEvent e) {
        try {
            if (e.getKeyCode() != android.view.KeyEvent.KEYCODE_VOLUME_DOWN) return false;
            if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                if (volStop == null && OverlayService.jobActive()) {
                    volStop = () -> { volStop = null; if (OverlayService.jobActive()) { toast("STOP (Volume Down held)"); OverlayService.stopFromOutside(); } };
                    h.postDelayed(volStop, 1000);
                }
            } else if (e.getAction() == android.view.KeyEvent.ACTION_UP && volStop != null) {
                h.removeCallbacks(volStop); volStop = null;
            }
        } catch (Exception ignored) { }
        return false;
    }

    @Override public void onInterrupt() { }

    @Override public boolean onUnbind(android.content.Intent i) { h.removeCallbacks(ticker); h.removeCallbacks(pasteTicker); instance = null; lastEditable = null; OverlayService.guardNow(); return super.onUnbind(i); }

    @Override public void onDestroy() { h.removeCallbacks(ticker); h.removeCallbacks(pasteTicker); instance = null; super.onDestroy(); }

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
