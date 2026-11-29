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


    @Override protected void onServiceConnected() { instance = this; }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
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
