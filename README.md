# Email Pool Manager (Android)

WebView UI (assets/index.html) + native foreground service (OverlayService) drawing a draggable
COPY / PASTE overlay via "Display over other apps". Queue is stored in SQLite (QueueStore).
PASTE uses an AccessibilityService (EmailAccessibilityService) — the only Android mechanism for
inserting text into another app's focused field.

## Build
* Android Studio (Hedgehog+): File > Open this folder > Build > Build APK(s)
* CLI (JDK 17 + Android SDK 34, Gradle 8.7): `gradle assembleDebug`
  -> app/build/outputs/apk/debug/app-debug.apk
* GitHub: push this folder; Actions > "Build APK" produces the APK as an artifact.

## First run
1. Tap **Allow** for Display over other apps, and Notifications.
2. Tap **Enable** for Accessibility -> turn on "Email Pool".
   Android 13+ sideloaded apps: App info > ⋮ > "Allow restricted settings" first.
3. Add emails, tap **Start floating tool**, switch to any app.

## PLAY / STOP (v1.1)
Bottom row of the floating tool. PLAY finds the launcher app named "Multiple App" and opens it
(fallback: Home + tap the icon via Accessibility). STOP cancels a search in progress.

After Multiple App opens, PLAY also clones **Mako** (tap +, search "mako", tick it, "Clone Apps") and opens
the newly created clone (never an existing one). Then taps "Google" on the Mako login screen and waits up to 8 s for the "Sign in with your work account" screen, then types the next email from the pool into "Work email". Needs Accessibility on.


## Gender screen (v1.8)
While the floating tool is running, if Mako shows the "Gender" screen (text "Gender cannot be changed once chosen."), the Accessibility service taps **Male** and then **Continue** automatically.

## Google terms screen (v1.9)
While the floating tool is running, whenever Google's "Welcome" terms screen appears (it has an **I agree** button and the Terms of Service text), the Accessibility service taps **I agree**. Works at any point of the flow.

## Google services screen (v2.0)
While the floating tool is running, on Google's "Google services" (Back up device data) screen the service taps **MORE**, and when the button turns into **ACCEPT** it taps **ACCEPT**.

## Reward popup (v2.1)
While the floating tool is running, if the "7 Days Newbie Reward" popup appears the service taps an empty area to close it (it does not press Start / claim) and then taps the profile icon at the bottom right.

## I agree fix (v2.2)
The "I agree" tap no longer depends only on accessibility events: the service re-checks every ~0.9 s while the floating tool runs,
scans all app windows (not just the active one), ignores non-breaking spaces/curly quotes in labels, and if "I agree" is still on
screen 1.2 s after the click it taps its coordinates.

## v2.3
Google services (MORE -> ACCEPT), Newbie Reward popup and Gender (Male -> Continue) now use the same engine as "I agree":
0.9 s polling, all-window scan, and retry with a real coordinate tap. Gender screen is now detected by the Male + Female
labels (the "Gender cannot be changed" text only appears after Male is picked, so it could not be used to detect the screen).
