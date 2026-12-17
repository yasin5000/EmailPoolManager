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

## v2.4
Newbie Reward popup: the service now taps the X at the popup's top-right (never Start), retrying with a real tap, and once the popup
is gone it taps the profile icon (bottom-right), re-tapping by coordinates if the home screen is still showing.

## v2.5
Profile tab: once the profile screen is showing (My Settings / Sign in Rewards / My Level), the service scrolls down (swipe, alternating with
the list's own scroll action) until the "Bind Invitation Code" row is visible, at most 6 tries per visit. It only scrolls; it taps nothing else.

## v2.6
YES now uploads name + email + password. The password is kept with the pending email (COPY PASS removes the pair from the queue, so it
used to be lost), and the name is the one set in the app (Save sheet also saves it). The upload sends extra GET params `n` (name) and
`p` (password) next to `e`; the Apps Script `yes` action must write them to the sheet. YES is refused (with a toast) when a sheet is
connected but no name is set.

## v2.7
Removed the automatic profile-screen scrolling (v2.5). After the reward popup is closed the service only taps the profile icon.

## v2.8 (server)
Added `server/YesHandler.gs`: Apps Script `yes` handler that writes `email | yes | password | name` to the sheet
(skips duplicates in column A). App code is unchanged; it already sends `e`, `p`, `n`. Redeploy the script as a new version.

## v2.10
Google "Sign in" screen (Email or phone / Forgot email? / Create account), floating tool running: once per appearance the service
(1) opens the tool if it is hidden, (2) presses COPY MAIL, (3) taps the "Email or phone" box, (4) presses PASTE MAIL.

## v2.11
Fix: auto PASTE MAIL did nothing on the Google Sign in screen. Paste now looks for the focused field in every window (not just the
active one), uses SET_TEXT first (works in Chrome/WebView), waits 1 s after tapping the "Email or phone" box and retries up to 6 times
(re-tapping the box on every second try).

## v2.12
Sign in automation now verifies the paste: after PASTE MAIL it checks that the mail is really in the box and, if not, presses PASTE MAIL
again (up to 8 tries, re-tapping the box every 2nd). Once the mail is in the box it presses NEXT (re-pressing up to 4 times while the
Sign in screen is still showing).

## v2.13
Google password screen (Welcome / Enter your password / Show password / FORGOT PASSWORD?), floating tool running: once per appearance the
service opens the tool if hidden, presses COPY PASS, taps the password box, presses PASTE PASS (verified, retried up to 8 times), then NEXT
(re-pressed up to 4 times while the screen is still showing). Same engine as the email step.

## v2.14
Fix: PLAY could tap a clone card instead of "+" in Multiple App when the list is full (cards at the bottom were matched as the "+").
tapPlus now only accepts a small, roughly square, label-less clickable near the horizontal centre (cards carry a name), picks the one
closest to the centre, and falls back to the coordinate tap at ~88.6 % of the screen height.

## v2.15
"I agree": the floating tool may cover the button, so before pressing it the tool is slid to the top of the screen (not saved as its position),
then I agree is pressed 0.5 s later (re-tapped by coordinates after 1.2 s if still showing).

## v2.16
"I agree": if a small floating window (Mako's round bubble) overlaps the button, the service presses and holds it (0.6 s), drags it straight up
to ~18 % of the screen height, then taps I agree. Repeats automatically (every ~4 s) while I agree is still showing. Our own tool is also
slid to the top first.

## v2.17
"Getting account info…" stuck: after 20 s the service presses Back; the password (or sign-in) screen then reappears and is filled again with the
SAME pair (no new COPY, so the queue is not advanced), then NEXT. Max 3 retries per hang, then a toast.

## v2.18 (replaces the v2.17 "reuse" flag)
Personal stock: the automatic COPY MAIL / COPY PASS now take the pair from the pool WITHOUT removing it and keep it in the tool's own stock
(saved on the phone, survives app restarts). Back/retry/stuck loading always paste the same pair from the stock. Only when the sign-in is
finished (password screen shown, then gone for good: I agree / Google services / Gender / reward screen appears, or 6 s with no sign-in screen)
is the pair removed from the pool and set as Pending (YES / NO). Manual COPY PASS still works as before.

## v2.19
Google "Something went wrong / There was a problem communicating with Google servers" screen, floating tool running (after 1.5 s):
1. Back, then the sign-in screens are filled again with the SAME mail/pass from the tool's stock (up to 3 times, 8 s apart).
2. Still failing: Recents -> swipe the current app's card away -> Home -> Multiple App -> NEW clone -> open -> Google, signing in with the
   same pair from the stock (up to 3 such restarts in a row; STOP cancels).
The pair stays in the stock (saved on the phone) until the sign-in is finished; the automatic clone sign-in now also takes it from the stock.
The retry budget is refilled after every finished sign-in.

## v2.7
Profile tab tap fix: gestures now use the REAL screen size (nav bar included) instead of getResources().getDisplayMetrics(), so the tap no longer lands above the
bottom tab bar. The tab is found even if it is not flagged clickable, taps are real touches (110 ms) with a different spot on each retry, and after 6 failed tries
the service rests 6 s and starts again instead of giving up for the whole visit.

## v2.8
If the "Filter" sheet (Video Resolution / Country / Confirm) shows up over the home screen, the service presses Back once and then taps the profile tab.

## v2.8
If the "Filter" sheet (Video Resolution / Country / Confirm) is on screen, the service presses Back once (retries after 1.5 s only if it is still showing), then taps the profile tab and scrolls as before. If the sheet does not appear nothing extra happens.

## v2.9
Reward popup: closing taps now go only to the TOP of the screen (never near the Location/Filter bar), skip clickable elements, use real screen size,
count only a visible popup and stop after 6 tries. With no popup nothing is tapped: home -> profile tab at once.

## v2.10
New "Codes" card in the app: **Host code** and **Mother code** boxes (Save codes / Paste to Mother). The floating tool has a new **MOTHER CODE** button
(bottom row) that pastes the saved Mother code into the focused field, like PASTE MAIL / PASS.

## v2.11
After the profile page has been scrolled to the bottom, the service taps the "Bind Invitation Code" row (retries up to 3 times, 1.5 s apart, only while the row is still on screen).

## v2.12
When the "Bind Invitation Code" dialog opens (after the profile scroll + tap), the service taps its input box and pastes the saved Mother code into it
(same effect as the floating MOTHER CODE button, retried up to 3 times until the text is really in the box). It does NOT press Confirm.

## v2.13
After the Mother code is really in the Bind dialog's box, the service taps **Confirm** (retries up to 3 times while the dialog is still open). If the paste failed, Confirm is not pressed.

## v2.30 — Admin sends a .txt to another phone
New card **"Admin: send .txt to users"** + `server/RemoteInbox.gs`.
* Every phone (while the app is open or the floating tool runs) contacts the Apps Script every ~30 s, registers itself and downloads any
  `email|password` lines the admin sent to it, adds them to its own queue, then tells the server to delete them (`r_pull` / `r_ack`).
* On the admin phone: type the Admin key, tap **Save & load users**. Each phone is listed with its queue size, pending parts and last seen.
  Tap **Upload .txt** next to a phone, pick the file, done (`r_users` / `r_push`, 900-character chunks).
* Server setup: see the header of `server/RemoteInbox.gs` (paste file, add 1 line to `doGet`, set `ADMIN_KEY` script property, run `rSetup`, redeploy as New version).

## v2.31 — Give access from the admin phone (no key)
Every phone registers itself (even without a key) and shows up in the admin's "Admin" card. Pick a duration (1 day … 1 year / Lifetime)
and tap **Give time**; the server adds a grant for that phone (stacks on the time left) and the phone picks it up within ~30 s.
**Remove** disables all access of that phone. Keys from keygen.html still work. Server: new `r_grant`, `r_revoke`; `r_pull` now also returns the phone's license list.

## v2.32 — many clones: scroll to the new one
With many Mako clones the new clone is far below the screen. PLAY now (1) scrolls the Multiple App list to the bottom before pressing +, and remembers
the highest clone number, (2) after "Clone Apps" scrolls to the bottom again until a higher number (e.g. "Mako 15") shows up (up to ~25 re-checks while
it is still being created), then (3) opens that clone. Only the newest number is ever opened.

## v2.14 (PLAY / STOP gate)
The automatic screen handlers (Google terms, Google services, reward popup, Gender, Sign in, password, error retry, Bind code ...) no longer run just because
the floating tool is visible. They are enabled only after **PLAY** is pressed (`OverlayService.autoOn = true`) and stop immediately when **STOP** is pressed
(or when the floating tool is closed). Half-finished state is cleared on STOP so the next PLAY starts clean.

## v2.15 (mission end)
When the Bind Invitation Code dialog closes after **Confirm** was tapped (code bound), the mission is finished: `OverlayService.missionDone()` turns the
automation off exactly like STOP (PLAY button returns to "PLAY", toast "Mission finished - code bound"). Press PLAY again for the next account.
If the dialog is still open after 3 Confirm tries, nothing is finished and the automation stays on.

## v2.16 (REPEAT)
New **REPEAT** toggle (floating tool, next to MOTHER CODE; ON = green, remembered). With REPEAT ON, when the mission finishes (Bind code confirmed) the
tool waits 4 s (STOP cancels), closes the current app via Recents, opens Multiple App, clones a NEW Mako and signs in with the next pair from the pool,
over and over. It stops by itself when the email pool is empty or the activation key expires. REPEAT OFF = mission ends after the bind, as in v2.15.

## v2.17 (Settings page)
New **⚙ Settings** page in the app (button at the top right of the main page). Every click is controlled there and saved at once (`Cfg.java`, SharedPreferences "cfg"):
* **Speed**: global speed % (divides every wait), screen-check interval, tap press time, swipe time, REPEAT pause.
* **Drag** (Mako bubble on the I agree screen): hold time, drag time, drop height.
* **Tap positions** (% of screen): "+" in Multiple App, Google button, Reward popup close spot, profile tab.
* **Swipe paths**: Multiple App list, profile page scroll, Recents swipe-away (start % -> end %).
* **Automatic steps ON/OFF**: sign-in mail, password, I agree, bubble drag, Google services, reward popup, Gender, Filter sheet, profile tab,
  profile scroll, bind (row + paste), Confirm, Google-error retry, stuck-loading retry, step toasts.
* **Waits and retries**: stuck-loading wait, sign-in screen wait, Back retries, new-clone restarts.
Defaults equal the old hard-coded values, so nothing changes until a value is edited. "Reset all" restores the defaults.
Note: turning "Scroll the profile page" OFF also skips the bind steps (they start after the scroll); turning "Confirm" OFF means the mission is not ended automatically.

## v2.37 (slow net / slow phone defaults)
Default values on the Settings page are now the slow preset: Global speed 65 %, Screen check 1500 ms, Tap 110 ms, Swipe 450 ms, REPEAT pause 8 s,
Hold before drag 850 ms, Drag time 1000 ms, Stuck loading wait 35 s, Sign-in screen wait 18 s. Everything else is unchanged.
Phones that already have saved values keep them: open the app > gear > "Reset all" (tap twice) to load the new defaults.

## v2.38 (Settings page = 2 speed sliders)
The Settings page now has only two controls, both in % (higher = faster):
* **Speed (everything)**: every wait, tap press time, swipe time, drag/hold time, screen-check interval and the REPEAT pause scale with it.
* **Mail / password paste speed**: only the COPY -> PASTE -> NEXT steps of the Google mail and password screens (`Cfg.msp`).
Default for both is 65 % (the v2.37 slow preset). All other options (tap positions, swipe paths, ON/OFF toggles, retry counts, stuck/sign-in wait) were removed
from the page and are fixed in `Cfg.java` (all automatic steps always ON). "Reset all" sets both sliders back to 65 %.
Note: the "stuck loading" (35 s) and "sign-in screen" (18 s) timeouts are network waits, so they do not change with speed.

## v2.39 (more speed headroom)
Speed slider range is now 25-1000 % (was 400 %). At high speed the floors are lower: screen check >= 80 ms, tap >= 25 ms, swipe >= 60 ms, drag/hold >= 100 ms.
The 4 s cool-down between "I agree" attempts is now scaled by the speed too (it was fixed before).
Not affected by speed: the time Mako / Google / Multiple App need to load a screen (clone creation, "Getting account info"), and the stuck (35 s) / sign-in (18 s) timeouts.

## v2.40 (fast mail / password paste)
Mail and password steps (COPY -> focus box -> PASTE -> verify -> NEXT) now use much shorter base waits (focus 150 ms, paste 250 ms, verify 200/300 ms, NEXT re-check 500 ms,
were 600 / 1000 / 500 / 700 / 1200 ms) and are scaled by the **paste speed** slider (floor 60 ms per step). Because the waits are shorter the retry budget was raised
(paste 8 -> 20 tries, NEXT 4 -> 8 presses) so a slow screen still gets the same total time. The Sign in / password screen check now runs first in each screen check, so
COPY MAIL / COPY PASS start as soon as the screen is seen (how fast it is seen is the global **Speed** slider).

## v2.41 (safe speed range)
v2.39 / v2.40 allowed up to 1000 %: taps of 25 ms and swipes of 60 ms are not recognised as clicks / scrolls by many phones, and the screen was scanned every 40-80 ms,
which overloads the accessibility service (everything gets slower, clicks are missed). Now:
* Speed sliders: 25-300 % (saved higher values are clamped to 300 %).
* Floors: tap >= 70 ms, swipe >= 150 ms, hold >= 300 ms, drag >= 350 ms, screen check >= 250 ms, handler throttle >= 150 ms, paste steps >= 120 ms.
* NEXT is not pressed again for at least 1.5 s (max 4 presses): pressing NEXT again while Google is still loading the next screen only delays it.

## v2.42 (Google button on the Mako login screen)
Fix: the flow could stop on the Mako login screen (Google / More options / Terms Of Service) without ever pressing Google. The Google step now
* alternates a node click with a REAL touch on the button's centre,
* checks 3 s after each tap: if the login screen is still showing it taps Google again (max 8 taps; the sign-in wait timer restarts on every tap),
* if the screen is the Mako login but the Google text is not readable, taps by position after 3 ticks (was 15, and only if "Multiple" was not on screen),
* uses the REAL screen size for the position tap (the nav bar was left out before) and 68.5 % height as the centre of the button.

## v2.43 (Work email screen + lighter screen checks)
* **"Sign in with your work account" / Work email screen** is now handled like the Google "Email or phone" screen: COPY MAIL -> tap the box -> PASTE (verified, retried) -> NEXT.
  Before, only the "Forgot email? + Create account" screen was recognised, so the flow stopped on the work-account screen with an empty box.
  The step after "Tapped Google" no longer pastes by itself (it only waits for the screen); `handleSignIn()` does the paste. `fillEmail()` is no longer used.
* **Phone no longer freezes**: the full-screen scan skipped nothing before, it also read every key of the keyboard, several times per check. Now: the keyboard window is skipped,
  a scan is reused for 100 ms, a screen check never overlaps another and the 250 ms pause counts from the END of a check. This keeps the floating tool clickable while Google's page is open.
* The floating tool no longer folds itself away on "touch outside" while PLAY is running (the automation's own taps used to collapse it).

## v2.44 (skip a mail that keeps failing)
Where the retried mail lives: the pool (SQLite `pool.db`, shown in the Queue card) AND the floating tool's stock (`overlay` prefs: `stock_e` / `stock_p`).
The stock is kept until the sign-in is finished and PLAY always uses it first, so deleting the mail from the queue did not stop the retries.
* Queue card: shows "Mail in use" and a **Skip this mail** button (2 taps): removes it from the queue and from the stock, the next PLAY uses the next mail.
* The x on a queue row and "Clear all" now also drop the saved stock if it is that mail.
* A stock whose mail is not in the queue any more is dropped automatically.

## v2.45 (slow Google: no more "Sign-in screen did not appear")
* After "Tapped Google" the flow waits while Google shows "Checking info" / "Getting account info" (up to 3 minutes, re-checked every 5 s). The toast and the stop are gone.
  If the Mako login (Google / More options) is still on screen, Google is tapped again (max 8 taps). Any other screen: the flow hands over silently to the screen handlers.
* The tool now stays **RUNNING** after the clone is open and Google is reached (it used to fall back to PLAY / dim STOP), until the mission is finished (REPEAT starts the next account),
  STOP is pressed, or a real error stops it.

## v2.46 (optional turbo: speed up to 1000 %)
Speed sliders (Speed + Mail/password paste) range is now 25-1000 % again, default still 65 %. The safe floors from v2.41 stay (tap >= 70 ms, swipe >= 150 ms, hold >= 300 ms,
drag >= 350 ms, screen check >= 250 ms, paste steps >= 120 ms), and every other wait is at least 15 ms. So above ~300 % only the waits/pauses keep shrinking (e.g. REPEAT pause 1 s at 500 %+),
taps and swipes stay recognisable. If clicks miss, lower the slider.

## v2.47 (never stop on slow Google)
* Step 6 keeps waiting (up to 3 min) while Google's page is on screen even if its "Checking info" text is not readable: it only hands over when the Mako login screen is gone AND the wait is over.
* If an attempt still fails (timeout etc.) and REPEAT is ON, the tool no longer stays stopped: it starts a fresh account after the REPEAT pause (STOP cancels).
* The old toast "Sign-in screen did not appear within 18 s" no longer exists in the code: if you still see it, the installed APK is older than v2.45, install the new build.

## v2.48 (REPEAT never idles)
REPEAT only started the next account after "code bound". If a step failed quietly (Mother code did not paste, Confirm did not work, a screen the tool could not handle) the tool stayed RUNNING and nothing repeated.
* Those failures now call `OverlayService.missionFailed()` -> with REPEAT ON a fresh account starts after the REPEAT pause.
* Watchdog: with REPEAT ON, if a mission neither finishes nor fails for 6 minutes it is abandoned and the next account starts (any screen). STOP cancels it.

## v2.49 (Google is tapped once, then checked)
Google could be tapped many times (the re-tap rules counted poll ticks, so a fast speed made them fire too early). Now:
* Tap Google ONCE. The tap counts as worked as soon as the Mako login screen (More options + Google) is gone: loading screen, Google page or sign-in screen = no more taps.
* Only if the login screen stays on screen WITHOUT a break for 5 real seconds after the tap, Google is tapped again (alternating node click / real touch, max 8 taps).
* The "tap by position" fallback also waits real time (3 s) instead of counting ticks. These waits do not change with the Speed slider.

## v2.50 (wait on "Checking info" / "Getting account info")
Slow Google loading no longer restarts the account:
* "Checking info" and "Getting account info" are only waited on. The REPEAT watchdog (6 min) is pushed back for as long as either text is on screen (`OverlayService.loadingAlive()`).
* "Getting account info" waits 240 s (was 35 s) before the Back + retry (`stuck_s` in `Cfg.java`); step 6 waits up to 10 min (was 3) after tapping Google.
* "Checking info" now counts as busy in `handleFinish`, so the pair is not removed from the pool while Google is still checking.
* "I agree" is not re-pressed / the Mako bubble is not dragged again while Google is loading after the tap.
The "Something went wrong" error handling (Back, then new clone) is unchanged.

## v2.51 (Recents / restart on the "Google services" spinner)
The REPEAT watchdog ran 6 min from the START of an account, so on a slow net it fired while Google was still on the "Google services" spinner (no "Checking info" text there) and the tool closed the app via Recents.
* Watchdog is now 10 min and is pushed back every time "Checking info", "Getting account info" or "Google services" is on screen.
* The toast of a restart always names the reason ("Stuck for 10 min", "Confirm did not work", ...).

## v2.52 (HOST CODE button)
New **HOST CODE** button at the bottom of the floating tool (under MOTHER CODE / REPEAT). It pastes the Host code saved in the app's "Codes" card into the focused field,
exactly like MOTHER CODE does with the Mother code (toast "Save a Host code in the app first" if none is saved).

## v2.9
REPEAT fix: before the next account the tool now looks in Recents for the "Multiple App" / "Mako" card by its title and swipes only that card away (it scrolls Recents if the card is not on screen). If the card is not there it closes nothing and goes Home, so the card of another app in front is never removed.

## v2.10
Profile tap on the Mako home screen is now ONE real tap (the extra node click that doubled the first tap is gone). It is sent at once; a retry is sent only if the home screen is still visible after ~0.9 s, and never when the first tap already opened the profile page. Reward popup waits shortened (retap 1.5 s -> 0.7 s, close pause 0.4 s -> 0.12 s).

## v2.55 (REPEAT: Home -> clear Recents -> new mission)
With REPEAT ON, when a mission ends the tool now: (1) presses **Home**, (2) opens **Recents** and removes EVERY "Multiple App" / "Mako" card (several cards in a row, up to 15; it scrolls Recents if needed), (3) goes Home and only then starts the new mission.
If a swipe does not remove a card on your phone, the same card is retried with (a) the accessibility "dismiss" action, (b) a short fast flick from the top of the card, before giving up. Other apps' cards are never touched.

## v2.56 (org blocks the account - drop it, don't retry)
New screen handled: Google's **"Couldn't sign you in / Your sign-in settings don't meet your organization's 2-Step Verification policy"** (also matches "Contact your admin for more info."). Retrying with the same email never works here, so instead of pressing TRY AGAIN the tool now:
1. Removes that email/password pair from the pool for good (it is not reusable).
2. Closes the app via Recents and opens a brand-new Mako clone.
3. Signs in with the NEXT email from the pool, same as REPEAT normally starting a new mission.
If the pool is empty after removing it, the tool stops and shows a toast instead of looping.

## v2.57 (Choose an account - tap the pending email)
Google sometimes shows **"Choose an account to continue to Mako"** with the pending email already listed (plus "Add another account"), instead of a fresh "Work email" box - it does not happen every time. The tool now taps that email's row to sign in with it; it prefers the pool's current pending email if it's on screen, otherwise the one account row shown.

## v2.58 (Recents: card would not swipe away on some phones)
On phones where the Multiple App card in Recents ignores the swipe (the card stays after every try), the tool now tries more ways before giving up:
1. normal swipe up, 2. accessibility "dismiss" action, 3. short fast flick, 4. NEW slow two-part finger drag (press, move, hold, release),
5. NEW last resort: **Force stop of Multiple App** (opens its App info, presses Force stop and OK). The Mako clones run inside Multiple App so they stop too; this tool and other apps are never touched. ("Close all" is NOT used, it would close this tool.)
It gives up (toast + Home) only after all 5 ways failed.

## v2.59 (message "The user has already bound the invitation code" = mission finished)
If Mako shows the bottom message **"The user has already bound the invitation code"** (after Confirm, or at any point of the profile / Bind steps), the tool now treats the account as DONE:
it stops tapping Confirm at once and starts the normal "mission finished" flow (REPEAT: Home -> clear Multiple App -> next account). Before, it kept pressing Confirm and ended with "Confirm did not work".
The message is read from the screen text and from the Android toast event (the accessibility service now also listens to notification/toast events: turn the Email Pool accessibility service OFF and ON once after installing).
Profile tap is unchanged: ONE tap per visit of the home screen, retried only while the home screen is still visible.

## v2.56 (wait longer on "Checking info")
"Checking info" could take 20-60 s and the tool left it too early: `handleFinish` called the sign-in finished (and removed the pair from the pool)
6 s after the password screen disappeared whenever the "Checking info" text was not readable.
* That grace is now 60 s of real time (`FINISH_GRACE_MS`); a next screen (I agree / Google services / Gender / ...) still finishes it at once.
* Sign-in screen wait after tapping Google (`signin_s`) 18 s -> 30 s.

## v2.57 (never close the app before the code is bound)
* Once Mako's Home or Profile screen has been seen for an account (`pastLogin`), the tool never clears Recents / starts a new clone until **Bind Invitation Code** really worked.
  The REPEAT watchdog ("Stuck for 10 min") no longer restarts the account in that state, and the Google-error / org-block handlers are off.
* If the Mother code does not paste, Confirm does not work or the Bind row is not found: Back closes the Bind dialog, the **Home** tab is tapped
  (node "Home" in the bottom bar, else a tap at `home_x/home_y` = 12.5 % / 90.2 % in `Cfg.java`), then the normal chain runs again (profile icon -> scroll -> Bind row -> paste -> Confirm).
  It retries until it works; STOP cancels.
* Before the sign-in is finished (Google error, org block) the old restart behaviour is unchanged.

## v2.58 (sign-in failed -> same clone, no new clone)
* A failed sign-in (Google "Something went wrong" after the Back retries, "Getting account info" stuck after 3 Backs, or the 10-min watchdog before login) no longer makes a **new clone**:
  the app is closed via Recents, Multiple App is opened and the **same clone** (number remembered in `lastCloneNo`) is opened again with the same mail/pass.
  If the number is not on screen the list is scrolled; at the bottom the newest clone is taken.
* Patience: the Google error must stay on screen 15 s (real time) before any action, 25 s between actions (was 1.5 s / 8 s); Back retries 3, then up to 6 reopen-same-clone rounds.
* Org-policy block: the blocked mail is still dropped, but the next mail is tried in the same clone.
* Account creation by REPEAT after a finished mission is unchanged (a new clone per new account).

## v2.59 (org-policy block: skip the mail, TRY AGAIN, next mail)
On "Couldn't sign you in / 2-Step Verification policy / Contact your admin":
* the blocked mail is removed from the pool and the stock at once (`OverlayService.dropBlockedMail()`), the tool stops if the pool is empty;
* **TRY AGAIN** is pressed (node click, then real taps, max 3) and the usual sign-in chain (COPY MAIL / PASTE / NEXT) enters the next mail on Google's sign-in screen. No app restart.
* only if TRY AGAIN does not leave the block screen after 3 presses: close the app and open the SAME clone with the next mail (v2.58 behaviour).
All other problems still retry the same mail in the same clone.

## v2.60 (YES counter + CLEAR on the floating tool)
New bottom row: **YES n** (lime) adds 1 per tap and shows the count on the button (1, 2, 3 ...), **CLEAR** sets it back to 0.
The count is saved on the phone (`overlay` prefs, key `quick_yes`) and survives a restart. It is separate from the sheet YES / NO (✔ ✘) above.

## v2.61 (app update system: admin uploads, users update with one tap)
**Admin:** Admin card > *Publish app update* > Choose APK & publish. The app reads the version from the APK itself, checks it is this app, uploads it to your Apps Script (stored in your Drive).
**Users:** every ~30 s the phone asks the server. A higher `versionCode` => a notification "Update available" + an *Update available* card at the top of the app.
Tapping the notification or *Update now* downloads the APK (progress bar + notification) and opens Android's installer once; the new build installs over the old one (same signing key).
* First time only: Android asks to allow "Install unknown apps" for Email Pool; after allowing, the update continues by itself.
* "Important update" makes the card un-dismissable text only (no skip); notification is shown once per version.
* **Every new build must raise `versionCode` in `app/build.gradle`** (now 64 / 2.64). Users on an older build than 2.64 must install this build by hand once.
* Server: paste `server/UpdateServer.gs`, add the one `u_` line to `doGet` and the one `u_up` line at the top of your existing `doPost`, run `uSetup` once (Drive permission), redeploy as a new version. Steps are at the top of that file.
* The admin can also publish from `keygen.html` (card 5): it reads versionCode / name from the APK and uploads it.

## v2.67 (Mother accounts go to the admin + Claim -> balance)
* Every **YES** on a pending email = a **mother account** (once per email). It is sent to the admin (name, email, password) with `r_madd`; if offline it is kept and retried
  (`Tally` key `munsent`, retried on every YES upload and every ~30 s pull). The sheet upload is unchanged.
* **Admin page**: Admin card > *Mother accounts page*. Lists every mother account (newest first) with **Copy name / mail / pass / all** and a **Claim** button.
  Top of the page: total, claimed, and *amount per claim* (**Set amount**).
* **Claim** (`r_mclaim`) marks the account claimed once and stores the CURRENT amount with it; that amount is added to the balance of the phone that sent the account.
  Later amount changes never change old claims.
* **Phone card** *Mother accounts & Balance*: mother accounts, claimed, balance (= sum of its claimed accounts, read from the server with `r_mine`).
* Server (`RemoteInbox.gs`): new sheet tab `mothers` (auto-created), new actions `r_madd`, `r_mine`, `r_mlist`, `r_mclaim`, `r_mrate`.
  If your deployed script is older than this file, paste the new functions + the 5 `case` lines in `handleRemote`, then Deploy > New version.

## v2.68 (Mother accounts page: sheet layout, Copy + Claim)
* The *Mother accounts page* (Admin card) now shows every mother account in the same column order as the sheet: **email | yes | password | name**.
* **Copy** puts the whole row on the clipboard tab-separated, so pasting into a sheet fills the 4 columns at once. Small **Mail / Pass / Name** buttons copy one value.
* **Claim** (unchanged) marks it claimed once and credits the current amount to the sending phone. **Copy all (sheet)** at the top copies every row, one per line.
* `versionCode` 68 / 2.68.

## v2.69 (Balance system with admin control)
Balance of a phone = **earned** (claimed mother accounts) **+ adjustments - payouts**.
* **Mother accounts page > Balances tab** (admin): every phone with name, mothers, claimed, earned, adjust, paid and balance (biggest first); totals *Owed / Paid out / Phones* on top.
  Per phone: type an amount (+ optional note) then **Add**, **Subtract** or **Pay out** (cannot pay more than the balance); **History** shows its ledger.
* **Accounts tab**: **Claim** now has an optional amount box (empty = current *Per claim* amount); claimed accounts have **Undo claim** (tap twice).
* **Phone card** shows Earned / Adjustments / Paid out and the last payouts / adjustments.
* Server (`RemoteInbox.gs`): new sheet tab `ledger` (auto-created), new actions `r_munclaim`, `r_blist`, `r_badj`, `r_bpay`, `r_bhist`; `r_mclaim` accepts `v`; `r_mine` also returns earned / adj / paid / hist.
  Paste the new file over the old one, then **Deploy > Manage deployments > Edit > New version > Deploy**.
* versionCode 69 / 2.69.

## v2.70 (Admin panel: separate page)
* Admin card > **Open Admin panel**: one full page with two tabs.
  * **Users**: every phone with name, device ID, access time left, queue, last seen, app version, mother accounts, earned / adjust / paid / **balance**.
    Per phone: **✎ Rename** (your own name, the phone never overwrites it), **＋ Add / － Subtract / Pay out** (+ note), **History**, **Give time / Remove access**. Search box on top.
  * **Mother accounts**: Copy (row / mail / pass / name) and **Claim** (tap twice). Claim adds the amount to the owner's balance AND removes the account from the list
    (a copy is kept in the sheet tab `claimed_archive`; the balance line is kept in `ledger` as type `claim`). The same email is never accepted again.
* Server: new `r_aall`; `r_mclaim` now moves the account out; `rTotals_` / `rMAdd_` know the `claim` ledger lines. Paste the new `Code.gs`, then Deploy > New version.
* versionCode 70 / 2.70.

## v2.71 (Account status: Working / Paid / Rejected + user balance page)
* Every mother account now has a **status**: **Pending** (default) -> **Working** -> **Paid** or **Rejected**. Only the admin changes it, and it can be changed again at any time.
  * **Paid**: the amount (typed amount, or *Per claim*) is added to the owner's balance (ledger line type `claim`). Leaving *Paid* later takes it back (negative `claim` line).
  * **Rejected**: a **reason is required** and the owner sees it.
  * Accounts are no longer removed from the list; filter chips: All / Pending / Working / Paid / Rejected.
* **Admin panel > Mother accounts**: buttons **Working / Paid (tap twice) / Reject (reason box) / Pending** per account.
* **User**: Balance card > **Open my balance & account status** = separate page with Balance (earned / adjustments / paid out), counters per status, every account with its status (+ amount or reject reason) and the balance history. Works offline with the last saved data.
* Server: new file `server/MotherStatus.gs` (actions `r_slist`, `r_sset`, `r_smine`; sheet `mothers` gets columns I status, J reason, K statusTs automatically).
  Paste it into Apps Script, add the 3 `case` lines (see top of the file) to `handleRemote`, make sure `rTotals_` adds ledger lines of type `claim` to `earned`
  (`else if (l.t === 'claim') t.earned += l.a;` next to the `adj` / `pay` lines), then **Deploy > New version**.
* versionCode 71 / 2.71.

## v2.73 (Status buttons always visible)
* Admin panel > Mother accounts: the amount box is on its own line and **Working / Paid / Reject / Pending** share the next row, so none of them can be pushed out of view.
* Server `Code.gs` is the full v2.71+ script (includes `r_slist`, `r_sset`, `r_smine`). Paste it, then Deploy > Manage deployments > Edit > New version.
* versionCode 73 / 2.73.

## v2.74 (Settings > Clone app: Multiple App / Clone Master)
* **Settings** (gear) has a new top card **Clone app** with two choices and a **Save** button.
  * **Multiple App** (default): PLAY works as before (opens Multiple App, clones a new Mako, opens it).
  * **Clone Master**: PLAY opens the **Clone Master** app, taps the first **Mako** icon of its list (no cloning, no + button) and then the same Mako flow runs (Google login, mail / password, bind code, repeat).
* The choice is kept when you press *Reset all* (that only resets the speeds). Recents / Force stop clean-up also handles the chosen app.
* versionCode 74 / 2.74.

## v2.7
Clone Master mode: after Clone Master opens, the service now taps its green round + button (bottom right), then runs the normal add / search / Clone flow. Re-opening the same clone after a failed sign-in still opens the first Mako icon.

## v2.8
Clone Master flow: + (bottom right) -> magnifier -> types "Mako" -> taps the Mako result (and Clone/OK if a confirm button shows) -> back on the list scrolls to the bottom and opens the NEWEST Mako clone (the clone number badge / list change proves it is new). Re-open after a failed sign-in opens the lowest (newest) Mako again. Everything after opening Mako is the same as Multiple App.

## v2.81 (Force stop fallback fix)
Closing Multiple App / Mako from Recents now ALWAYS falls back to Force stop (App info > Force stop > OK) when Recents cannot do the job:
card not found (launcher hides the title), card cannot be swiped away, swipe gesture refused, or Recents will not open.
Before, Force stop only ran when the card WAS found and 4 swipes failed - if the card was not found it just went Home and nothing was closed.
Force stop button is now matched by exact label (the confirm text "Force stop?" no longer counts), the dialog's own OK button (button1) is pressed first.

## v2.82 (no premature close on Google services)
* The app is no longer closed from Recents while a progress screen is on screen (Google services, I agree, Gender, Newbie Reward, Mako home/profile, "Checking info"): error restarts, admin-block restarts and the clone-step timeout all check this first and keep running instead.
* Google services: if MORE / ACCEPT labels are not readable, the bottom-right button is tapped by position after 3 ticks.

## v2.83
* Mail / password PASTE + NEXT never gives up while the sign-in / password screen is showing (re-focus, re-paste, re-NEXT); only STOP or the screen moving on ends it.
* Bind code: the Bind Invitation row is clicked once per try (2.5 s wait before any re-click); Confirm is pressed ONCE, then the tool only watches (dialog gone / already bound = done) and presses Confirm again only after 14 s of nothing (max 3). Profile-tab retry waits 2 s. Mother-code paste retries up to 9 times.

## v2.84
Bind Confirm: one well-aimed real tap on the button centre (waits until the button is readable, position tap only if it never is). Then it only watches 9 s; a 2nd press (node click) happens only if the dialog is still there, max 3.

## v2.85
I agree: ONE tap, then it watches. Loading ("Checking info" / "Getting account info" / a spinner) = never tap again, wait. Re-tap (alternating node click / real touch) only if "I agree" is still on screen, nothing is loading, 3 s after loading stopped and 5 s after the last tap.

## v2.86
* Google error ("Something went wrong") AFTER "I agree": no Back retries - Force stop Multiple App at once, then the SAME clone is opened again.
* "Choose an account": if an email row is listed it is selected; if only "Add another account" is there it is pressed itself. While Google's chooser / work sign-in is on screen the Mako "Google" button is never tapped by position (that was the blank-spot click).

## v2.87 (mother account: Cancel / final Paid & Rejected / Remove)
* YES = the account shows at once in the user's *balance & account status* page (Pending, "Sending…" until it reaches the admin).
* **User Cancel**: while the account is Pending or Working the owner can cancel it (tap twice). Once it is Paid or Rejected it is final. A cancelled account is deleted on the server (the email can be sent again) and the YES count goes back by one.
* **Admin**: Rejected accounts go to the Rejected tab and cannot be paid afterwards; **Paid** and **Rejected** only have a **Remove** button (tap twice) which hides the row from the admin list (the balance and the owner's history stay).
* Server (`Code.gs`, also `MotherStatus.gs` / `RemoteInbox.gs`): new actions `r_scancel`, `r_sremove`; `r_sset` refuses to change a Paid / Rejected account; sheet `mothers` gets column L `removed`. **Paste the new Code.gs and Deploy > New version.**

## v2.88 (floating tool stays put while Recents / Force stop work)
* **Cause**: the Recents swipes (card swipe up, and the sideways list scroll at 45 % height) started on top of the floating tool, so they DRAGGED THE TOOL (sideways to the left / up, and the position was even saved) instead of the card. That also made "remove from Recents" fail and the tool then covered the App info buttons.
* **Fix**: while the app is closed (Recents + Force stop) the tool is invisible and touch-through; it is NOT moved at all and comes back by itself (also on STOP, and after 2 min at the latest).
* The slide-to-top used for "I agree" now remembers where the tool was and slides it back once the terms screen is gone.

## v2.89 (Close method + "tool stops by itself" fixes)
* **Settings > Close method** (new card, saved on the phone): how Multiple App / Clone Master is closed before the next account and after errors.
  * **Recents**: opens Recents, FINDS the Multiple App / Clone Master (and Mako) card and swipes it away (swipe, dismiss action, slow drag ...). If Recents cannot do it, nothing else is tried.
  * **Force stop**: Home > Settings > App info of the chosen clone app > Force stop > OK, then the page is checked again: the button must be greyed out (= really stopped). Up to 3 rounds x 3 presses before it gives up.
  * **Both** (default): Recents first; only if Recents fails, Force stop (verified), then the rest of the steps go on.
* **Why the tool sometimes stopped, and the fixes**
  1. A running close (Recents / Force stop) shared its cancel token with the "find" step, so any unrelated cancel ended the close silently and nothing ever continued. The close now has its own token (only STOP ends it) and a hard 2-minute limit that always continues.
  2. A failed clone / open attempt set PLAY to stopped (when REPEAT was off). Now the app is closed with the chosen Close method and the same account is tried again, up to 4 times in a row, before it stops.
  3. When the phone killed the tool (battery saver / low memory) and restarted it, it came back idle. Now a running job is remembered and continues by itself after such a restart (STOP or a normal stop clears it).
* Tip: set the battery of Email Pool, Multiple App / Clone Master to "No restrictions" so the phone does not kill them.

## v2.90 (Mako "My Props" sheet)
* **Cause**: closing the "Newbie Reward" popup taps an empty spot. Two of those spots, (70 %, 6 %) and (70 %, 9 %), sit exactly on the folder icon "5" at the top right of Mako's home screen, which opens the **My Props** sheet (Match / Video / Chat Tickets, VIP). Those spots were removed; the remaining spots are all empty on the home screen.
* **Back handler**: if a sheet is in front anyway (My Props = the title + Match Tickets / Video Ticket / Chat Ticket on screen together), the service presses **Back once**, waits 2 s, presses again only if it is still there (3 times at most), then goes on with the profile tab. While it is shown nothing else is tapped.
* To cover one more unwanted sheet, add its texts to `STRAY_SHEETS` in `EmailAccessibilityService.java`.

## v2.91 (RESUME button on the floating tool)
* New full-width **RESUME** button under PLAY / STOP. It never closes or restarts anything: it forgets every half-finished step (but keeps the clone number, the pair in stock and the pool), looks at the screen in front RIGHT NOW and carries on from there. Works after STOP, after a stop caused by an error, or while the tool is running.
* What it recognises, in this order:
  1. **Bind dialog open** -> puts the Mother code in (if it is not already in the box) and presses Confirm.
  2. **Mako login screen** (Google button) -> goes on with the Google tap and the sign-in.
  3. **Any Google / Mako screen the handlers know** (Sign in, password, Choose an account, I agree, Google services, Gender, Newbie Reward, home, profile, Filter / Props sheets, errors, loading) -> the normal screen handlers continue from it.
  4. **Multiple App / Clone Master** in front (list or add screen) -> the clone flow continues from there.
  5. **Nothing known** -> opens the clone app like PLAY does (nothing is closed).
* Needs a mail in the pool (or in stock) and Accessibility on.

## v2.91+ (Target app)
Settings > **Target app**: Mako (default), Tigo or Niko. PLAY searches, clones and opens the selected app inside Multiple App / Clone Master
(the selected name is typed in the search box and used to find the clone and its Recents card). The login / bind steps after opening are still the Mako ones.

## v2.93 (CLEAR APP DATA)
New floating button **CLEAR APP DATA** (bottom). Tap once -> "SURE? clear <app> data", tap again within 4 s -> opens App info of the clone app chosen in
Settings (Multiple App / Clone Master), presses Storage > Clear data > OK, then goes Home. This wipes every clone / login inside that app. Not available while PLAY runs (press STOP first).

## v2.94 (Chat: user <-> admin, with notifications)
* **User**: main page > **Message admin** > write and Send. The admin's reply comes as a notification ("Message from admin"); tapping it opens the chat.
* **Admin** (logged in via the 5-tap Admin login): Admin card > **User messages** = list of conversations (unread badge, newest first); tap one to read and reply.
  In the Admin panel every phone also has a **Message** button to write first.
* How it works: no push service. Phones check about every 30 s while the app is open and about every 15 min in the background (UpdateJob). Opening the chat marks messages as read.
  Limits: 500 characters per message, 20 messages per phone per 10 minutes.
* **Server**: replace Code.gs in Apps Script, then Deploy > Manage deployments > New version. New actions: r_cs, r_cg, r_cthreads, r_cunread, r_cthread, r_creply. Sheet "chat" is created automatically.

## v2.95 (Home = icon cards)
Home now shows a grid of icon cards (Activation, Floating tool, Add emails, Queue, YES / NO, Balance, Codes, Message admin, Background). Tap one to open only that feature; the phone Back button
(or the Back bar) returns to the grid. The admin cards (Admin panel, User messages, Admin tools) are in a separate "Admin" row that stays hidden for everyone until the admin logs in
(tap the "Email Pool" title 5 times, as before); Lock admin hides them again.

## v2.96 (Chat: fast + who is writing)
* **Server**: chat no longer waits for the global lock and uses CacheService, so sending / polling is fast. Replace Code.gs, then Deploy > New version.
* **Speed**: phones check for messages every 6 s (own thread, started from the app and the floating tool); the heavy balance / status read runs once a minute instead of every 30 s.
* **Notifications**: new channel "messages_v2" with sound + vibration; admin notification shows the sender and the text.
* **IDs**: every phone has its own short ID (last 6 characters of its device id), shown as "Name #ABC123" in the thread list, chat title and notification.

## v2.97 (Faster + bulk claim)
* **Server speed**: read-only actions (r_pull, r_users, r_mine, r_smine, r_slist, r_mlist, r_blist, r_bhist, r_aall) no longer wait for the global lock; totals / ledger / licences are cached for a few seconds; the device row is written only when something changed (or once a minute).
* **Chat speed**: phones check every 4 s, the chat page every 3 s, and only NEW messages are downloaded (merged on the phone).
* **Bulk update** (Admin panel > Mother accounts): three boxes, one account per line. **Accepted** -> Paid at the per-claim amount (set it first), **Working** -> Working, **Rejected** -> Rejected (optional common reason). Tap Apply all twice. Accounts not found, already Paid/Rejected, or in two boxes are listed and skipped. Server action: r_bulk (POST).
* Replace Code.gs, Deploy > New version, install the new APK.

## v2.98 (Request emails from the admin)
* **User**: Add emails card > "or ask the admin for emails": type how many you need > **Request**. An automatic chat message ("Wants N emails") goes to the admin.
* **Admin**: the message shows an **Upload .txt** button in the user's chat (and the notification says "Requests N emails"). Pick the .txt (email|password lines): it goes to that phone's inbox and the emails are added to its queue within ~30 s; the user also gets an automatic "Sent N emails" reply, and the request shows "Sent".
* Uploads to a phone are now sent as POST with 5000-character parts (a few calls instead of one per 900 characters). Replace Code.gs + Deploy > New version, install the new APK.

## v2.99 (Premium UI + Transfer pool)
* Premium UI layer (v3.1 light: no blur, no endless animations, smooth scrolling) (`<style id="premium">` in index.html).
* **Transfer pool** tile: type how many, tap *Select user*, pick a user in the popup, confirm -> that many pairs leave your pool
  and are added to his pool. Server: `r_xusers` (list users) and `r_xfer` (send a chunk) in Code.gs, logged in a `transfers` tab.
  The mail currently in use is never sent. Pairs are removed locally before the upload and put back if the server does not confirm.
* **Deploy:** paste the new `server/Code.gs` into Apps Script, then Deploy > Manage deployments > New version.

## v2.100 (Host code + Google Sheet link set by the admin)
Admin tools > **Settings for all users**: host code, sheet link, tab. Saved once on the server (script property `GCFG`, actions
`r_gset` / `r_gget`); every phone with access applies it from its normal 30 s pull and the fields are locked on the user's phone.
An empty field = not managed by the admin (the user's own value stays, unlocked). Mother code stays personal.
Deploy the new `server/Code.gs` (New version) and install the new APK.


## Withdraw (bKash / Nagad)

* **User**: Home → Balance → *Open my balance* → **Withdraw** card. Pick bKash or Nagad, type the 11-digit number and the amount, tap *Request withdraw*. The amount is reserved while the request is *Pending*; the user can cancel a pending request.
* **Admin**: Admin panel → **Withdraws** tab. Send the money yourself from bKash / Nagad (Copy number / Copy amount buttons), then tap **Paid** (tap twice to confirm). That writes a normal `pay` line into the ledger, so *Balance* and *Paid out* stay correct. **Reject** needs a reason and frees the amount.
* **Server** (`Code.gs`, redeploy the Apps Script as a new version): new sheet `withdraws` (auto-created), actions `r_wreq`, `r_wmine`, `r_wcancel`, `r_wlist`, `r_wset`. `W_MIN` at the top of the withdraw section sets a minimum amount (0 = none).

## Language
Settings (gear) → Language: English / Bangla. Saved on the phone.

## v2.101 (READY + RESUME (READY))
New floating buttons under RESUME: **READY** (with its own STOP) and **RESUME (READY)**.
* **READY**: same as PLAY (opens Multiple App / Clone Master, clones the app chosen in Settings > Target app, e.g. Tigo, opens the clone, taps Google) but the email pool is NOT used:
  nothing is copied, pasted or removed from the pool. On Google's "Choose an account" screen the account that Google shows is tapped and the normal screens
  (I agree, Google services, Gender, reward, profile, bind) carry on from there.
* **RESUME (READY)**: like RESUME (carries on from whatever screen is in front) but in READY mode, so it also needs no pool mail.
* PLAY, RESUME and STOP switch READY mode off again, so the normal pool flow is unchanged.

## v2.101b (APP button)
Floating tool: **APP: Mako / Tigo / Niko** button (below RESUME (READY)). Tap to cycle the app that PLAY and READY clone and open (same value as Settings > Target app). Not while running (STOP first).

## v2.101c (Gender: any button name)
Gender screen: after tapping **Male** the service presses the button under it whatever it is called (Continue, Confirm, Next, Done, Submit, OK ...). If no known label is readable, it presses the topmost wide button below the Male row. Works for Mako (Continue), Tigo and Niko (Confirm).

## v2.101d (Birthday screen, Tigo / Niko)
When the **Birthday** screen (Year / Month / Day wheels + Confirm) appears, the service reads the wheels, drags them (slowly, checking the result and turning round if a drag went the wrong way)
until **2000 - 01 - 01** is selected, then presses **Confirm**. If the numbers are not readable it drags the Year wheel blind once (16 rows) and presses Confirm.

## v2.101e (Home screen of Tigo / Niko)
The home screen is now recognised on Mako ("Start Random Call") and on Tigo / Niko (**Start** + **Free** with the bottom tab bar). On it the service closes the reward popup (if any) and taps the **profile**
icon (rightmost tab, found in the tab bar, or by the Settings position 87.5 % / 90.2 %), then the normal profile scroll / Bind steps follow.

## v2.101f (Tigo profile page)
Tigo / Niko profile page ("Get Tokens", "Bind invitation code" visible without scrolling): if the Bind row is already fully on screen above the tab bar, the scroll step is skipped and the row is tapped at once.

## v2.101g (Niko login screen)
Niko's login screen (Google / More options / Terms checkbox) uses the same labels as Mako, so "Google" is tapped by label. If the label cannot be read, for Niko the tap goes ~9.7 % of the screen height above "More options" (where Niko's Google button is) instead of the fixed Mako position.

## v2.101h (Niko Gender screen)
Niko's Gender screen has Female / Male and an icon-only arrow button. After Male is tapped, the button under it is found even if it has no text and is not flagged clickable (any wide node below the Male row);
if none can be read at all, for Niko the bottom-centre spot (85 % of the screen height) is tapped.

## v2.101i (Niko Birthday / profile / home)
* **Birthday** (Niko, icon-only arrow button): the Month / Day wheels are read at the same row as the Year wheel's selected row (their lower rows can be blank), then the lowest wide clickable button under the wheels is pressed (fallback: 86 % of the screen height for Niko).
* **Profile page** (Niko: Tokens / Credits / Daily Bonus / Package / "Bind the invitation code" / App Settings): recognised, and the Bind row is found by either wording.
* **Home** (Niko: heart tab + "Start" with a camera icon, no "Free"): recognised when Niko is the target app, then the profile tab (rightmost) is tapped.

## v2.101j (Bind dialog of Tigo / Niko)
Bind dialog ("Bind invitation code", box "Please enter the invitation code", button **Bind**): after the Mother code is pasted and verified, the button is pressed whether it is called Confirm (Mako) or Bind (Tigo / Niko).
If the button is not readable, for Tigo / Niko the tap goes ~9 % of the screen height below the code box (so it also works with the keyboard open). RESUME recognises this dialog too.

## v2.101k (fewer wrong taps, no leaving before Bind)
* **Home detection is stricter** (Tigo / Niko): the "Start" button must be in the lower part of the screen, the screen must not be Multiple App / Clone Master itself, and Tigo needs "Free" (or a 3+ icon tab bar); only Niko accepts "Start" alone. A wrongly detected "home" made the service tap the profile spot on other screens.
* **Bind retry** (Tigo / Niko): when a Bind step fails and the profile page is on screen, the Bind row is retried right there. The old Mako walk-back (tap bottom-left tab, Back) could tap the wrong tab / leave the app; for Tigo / Niko the Home tab is now the 2nd tab.

## v2.102 (Host + Mother code for each app: Mako / Tigo / Niko)
* **User**: Codes page now has 3 groups (Mako, Tigo, Niko), each with its own **Host code** and **Mother code** box. The floating HOST CODE / MOTHER CODE buttons and the automatic Bind step use the codes of the app chosen in Settings > Target app (the group of the selected app is marked). Codes saved before this version are kept as the Mako codes.
* **Admin**: Admin tools > Settings for all users has 6 boxes (Host + Mother for Mako, Tigo, Niko) next to the sheet link / tab. A box that is filled is set on every user's phone and locked there ("set by the admin"); an empty box = the user's own value.
* **Server**: replace `server/Code.gs` in Apps Script, then Deploy > Manage deployments > New version (new fields: host_tigo, host_niko, mom_mako, mom_tigo, mom_niko; `host` stays the Mako host code). Then install the new APK.

## v2.103 (floating tool no longer blocks the automatic taps)
The floating tool now has many buttons and covers a big part of the screen, so an automatic tap / swipe that landed under it hit one of ITS buttons (PLAY, STOP, RESUME ...) instead of the app.
Every automatic gesture now goes through `dispatchG`: for the length of the gesture the tool stays visible but is touch-through (`FLAG_NOT_TOUCHABLE`), then it is touchable again. The tool can stay open and the service can tap anywhere on the screen.

## v2.104 (the app can be anywhere in Multiple App's list)
Multiple App's clone list is no longer assumed to have the app at the bottom:
* the highest existing clone number is taken from the whole list (scanned while scrolling down);
* the NEW clone is the one with a higher number wherever it is on screen (top, middle, bottom); if it is not visible the list is scrolled down to the bottom and then back up to the top, and looked at again;
* re-opening the SAME clone, and the app row in the search results, are searched the same way (down, then up).

## v2.105 (Niko "Sensitive Content" popup)
Niko home screen can show a "Sensitive Content" popup (Keep Safe Search On / Continue) that blocks the profile tab. It is now treated like the other unwanted sheets: **Back is pressed once** (again after 2 s if it is still there, 3 times at most; then its Continue button is pressed), then the profile tab is tapped and the usual chain runs (Bind row -> code -> Bind -> mission done -> with REPEAT ON the next account starts).
The profile-tab retry also has one more spot a little further left (Niko's icon).

## v2.106 (floating tool hidden while "I agree" is tapped)
Google's "I agree" could not be tapped while the floating tool was drawn over the screen (the tool is tall now). For the tap the tool is made fully invisible and touch-through, and it comes back ~2 s later.

## v2.107 (floating tool hidden during Bind)
While the Bind row is tapped, the code is pasted and Bind / Confirm is pressed, the floating tool is invisible and touch-through. It is shown again when the mission is done, fails (retry), the code is missing, or STOP is pressed (and automatically after 2 minutes at the latest).

## v2.108
Version bump only (versionCode 108).

## v2.109 (fast, verified Gender step + faster profile retry)
* **Gender** (Tigo / Niko / Mako): one step every ~0.6 s. Male is selected; the button is pressed only when it is not clearly disabled (Tigo's grey Confirm); if the Gender screen is still there after the button press, Male is selected again and the button pressed again, until the screen is gone.
* **Home -> profile**: if the home screen is still there 0.9 s after the profile tap (it did nothing) the tap is repeated (before: 2 s); after 6 tries it rests 3 s (before: 6 s) and starts again. Then Bind -> mission done as before.

## v2.110 (verify-and-repeat on every step, Niko arrow buttons)
Every step now checks that the screen changed and repeats the click if it did not:
* **Gender**: Male -> button, repeated every 0.6 s until the screen is gone. Niko's icon-only arrow is tapped at once by position when no node can be read.
* **Birthday**: wheels re-read each time; the button (or Niko's arrow) is pressed again after 0.9 s if the Birthday screen is still there.
* **Home -> profile tab**: repeated 0.9 s after a tap that did nothing.
* **Bind row**: node click / real touch alternately, every 1.3 s, up to 6 tries, until the dialog opens; then code -> Bind / Confirm -> mission done.

## v2.111 (admin: warns when the server script is old)
If the admin's Tigo / Niko / Mother codes do not come back from the server after Save, the app now says so ("NOT fully saved: the Google Apps Script is an OLD version ..."): an old `Code.gs` only keeps the Mako host code and silently drops the rest.
Fix: paste the new `server/Code.gs`, Deploy > Manage deployments > Edit (pencil) > Version: **New version** > Deploy, then Save again in the app.

## v2.113 (floating tool hides while a job runs - only STOP stays)
* **Idle** (you only use COPY / PASTE / YES / NO by hand): the normal floating panel is shown, as before.
* **PLAY / READY / RESUME running** (also while REPEAT waits before the next account): the whole panel is hidden and only a small red **■ STOP** button stays on screen (drag it anywhere). The automation keeps working underneath; the hidden panel no longer pops open by itself.
* Tap **STOP** (or the job ends / fails for good) and the full panel comes back by itself.
* If the STOP button is briefly not reachable (the tool turns invisible and touch-through while the automation is in Recents / App info, and for a moment during each automation gesture), use the **Stop** action in the notification: it shuts the whole tool down at once.

## v2.114 (no more Force stop / app close before "I agree" and "MORE")
Cause: after "Google" is tapped the clone step waits for Google's screens with its own limits (up to 10 min, then it hands over to the screen handlers). A separate
2-second "deadline" check ran BEFORE those limits, so one slow tick (Google's I agree / Google services pages are heavy to scan, and the I agree tap + bubble drag
also take time) was enough for "Timed out at step 6" -> the attempt counted as failed -> the tool closed the app (Home, Recents, Force stop) and retried, without
having clicked I agree / MORE / NEXT.
Fix: that deadline no longer applies to step 6; the step's own wait / hand-over rules decide. Other steps keep their deadlines.
If it ever closes the app again, the toast just before it names the reason ("Timed out at step N", "Google error", "Stuck loading", "Stuck for 10 min" ...).

## v2.115 (timeout after "Google" was tapped = hand over, not failure)
"Timed out at step 5" could still fire after Google was tapped (a re-tap of Google moves the step back to 5 while the old deadline has already passed). Now, when the
deadline passes at step 5+ and Google was already tapped (or a Google / Mako login screen is on screen), the clone step hands over to the screen handlers
("Google step slow - handing over ...") instead of failing, so the app is not closed / Force stopped. Timeouts inside Multiple App (clone / open steps 0-4) still retry as before.

## v2.116 (Gender: sure Male; Tigo profile icon)
* **Gender**: Male is tapped, then checked: the app's own "selected" state (or the Confirm button turning enabled) counts as proof; if the app does not show it, Male is tapped a second time before Confirm.
  If Confirm is still grey, or Female is the selected one, Male is selected again. If the Gender screen is still there after Confirm, Male + Confirm are repeated until it is gone. Then Home.
* **Home -> profile**: Tigo's person icon (far right, ~93 % across) now has its own tap spots (before only Mako / Niko spots were tried when the icon node was not readable). The tap is repeated 0.9 s later while the Home screen is still there, with a different spot each time, until the profile page opens.
* **Bind -> mission done**: unchanged (code pasted and verified, Bind / Confirm pressed, repeated if the dialog stays, mission ends when the dialog closes).

## v2.117 (Niko, REPEAT with READY / PLAY)
* **Niko Gender**: Male is tapped (and tapped once more to be sure), then the arrow button; if the Gender screen is still there the arrow is tapped at a different spot each retry (bottom centre, a bit higher / lower, right side) together with Male again, until the screen is gone. Then Home -> profile icon (Niko's own tap spot first, the others on retries) -> Bind -> mission done.
* **REPEAT ON + READY**: after every finished (or failed) mission the next account is started in READY mode again and again (pool not used). **REPEAT ON + PLAY**: the same with PLAY (pool used). The mode is kept for the whole loop; only STOP (or PLAY / READY pressed again) changes it.
* If the phone kills the tool during a job, the restart now continues in the SAME mode (READY jobs were not resumed before).

## v2.118 (Tigo / Niko: profile page -> Bind)
* The profile page is now also recognised by "...invitation code" (Tigo "Bind invitation code", Niko's row, any capitals) and "Invite to get bonus".
* If the profile icon was tapped, the Home screen is gone, and 3.5 s later the Bind chain still has not started (page not recognised), it starts anyway ("Profile page assumed - starting Bind"). If it was not the profile page the Bind step fails and the existing retry walks back Home.
* The Bind dialog is also recognised by its hint "Please enter the invitation code" when the box is not flagged as a text field, and that hint is tapped to focus the box.

## v2.119 (screen-driven: works from whatever interface is in front; I agree first and verified)
* **Works from any screen**: the clone loop no longer insists on its own step. If a later screen is already in front (you did a step by hand: Mako login, Google sign-in, I agree, Google services, Gender, Birthday, Home, Profile, Bind dialog ...), it says "Screen is already further on - continuing from here" and the screen handlers carry on from there. If the Mako login is in front and no clone step is running, Google is tapped from there ("Mako login screen found - continuing with Google"). The handlers are the same for Mako, Tigo and Niko.
* **I agree**: checked FIRST on every pass. Works even when the Terms / Privacy texts are not readable (an "I agree" button of Google's own page is enough). Nothing blocks the first tap; a spinner only blocks re-taps for up to 25 s after a tap. If the screen is still there 3.5 s after a tap it is tapped again in another way (node click -> touch on the centre -> touch a little higher), until the screen is gone.

## v2.120 (fix of v2.119: no false "Screen is already further on" inside Multiple App)
The v2.119 shortcut treated Multiple App's own list screen as a later screen and ended the clone step at once, so nothing was cloned or opened.
Now the shortcut only fires when the front app is NOT the clone app (Multiple App / Clone Master) and a known later screen is seen 3 ticks in a row; the idle "Mako login -> Google" start also never runs inside the clone app's own screens. If the clone app's package is not known the shortcut stays off.

## v2.121 (Gender: tap the Male avatar picture)
On the Gender screen the app only reacts to a tap on the avatar picture / man icon, not on the word "Male". The service now taps the **Male avatar picture** (found above the label, else by position) with a real touch; retries alternate: avatar -> man icon -> avatar node click -> label.

## v2.122 (Home -> profile icon on Niko / Tigo)
* The profile tab is now also found by its name (Me / Profile / Mine / My / Account) and tab slots up to 36 % of the screen width are accepted (3-tab bars of Niko / Tigo).
* Niko / Tigo tap spots now cover the 3-tab (~83 %) and 4-tab (~87.5 %) positions at several heights. Each tap round uses the next 6 spots, so after the rest the retries try different places instead of repeating the same ones.

## v2.123 (profile icon position measured; profile opened by hand now continues)
* Niko / Tigo: the person icon of the 3-tab bar sits at ~83 % across and ~87.7 % down; the tap spots now start exactly there (before they were ~2 % too low and missed the icon).
* The Bind row is now found by any text containing "invitation code" (not only "Bind Invitation Code" / "Bind the invitation code").
* If the profile page is opened by hand (home gone, tab bar still shown) and was not recognised, the chain (scroll -> Bind row -> code -> Bind -> mission done) starts 3.5 s after the last home screen.

## v2.124 (Niko / Tigo profile icon: correct 4-tab position)
The Niko / Tigo bottom bar has 4 tabs (play / globe / chat / person). The person icon is at ~86.5 % across and ~89.9 % down (measured on a real screenshot); the tap spots now start there and only then try the neighbours. (v2.123 wrongly assumed a 3-tab bar.)

## v2.125 (REPEAT: next account really opens; leave the app only when the bind is SURE)
* **REPEAT stuck on Home**: Android can silently refuse to open Multiple App from the background, then the clone step waited for it forever. Now the tool checks (up to 3 s, launch repeated once) that the app is really in front; if not, it goes Home and taps the app icon through Accessibility, then starts cloning.
* State of the finished account (profile / reward / gender counters) is now fully cleared when the mission ends, so the next account starts clean.
* **Bind safety**: "dialog gone after Confirm" is no longer enough. The mission is finished only when for ~3 s the Bind dialog stays away, no error text shows and the app is still on its profile page (or "already bound" shows). If that cannot be confirmed, or Confirm did not work after 3 presses, the app is NOT left: the tool goes back Home -> Profile and redoes Bind (before it counted as done / failed and, with REPEAT, closed the app).

## v2.126 (Birthday screen: the arrow button is always pressed)
* The arrow (Niko) / Confirm button is pressed a different way on every retry (node click, real touch on the node centre, real touches by position ~49 % across, ~82-87 % down) until the Birthday screen is gone.
* If the wheels do not reach 2000-01-01 after 12 drags the button is pressed anyway (before it dragged for ever and never pressed).
* The arrow button node is also found when it is not flagged clickable.

## v2.127 (Niko / Tigo: "already bound" in any wording finishes the mission)
The "already bound" message was only recognised as the exact text "already bound" (Mako's wording). Niko / Tigo word it differently, so the mission never finished and REPEAT never started the next account. Any text that says the invitation code was already bound / been bound / already used (toast or on-screen) now counts, in toasts and on screen.

## v2.128 (Niko: profile icon sweep)
Niko's bottom bar was never measured. Its profile icon (rightmost tab) is now tried at 18 spots: the rightmost slot of a 3 / 4 / 5-tab bar (~83 / 87.5 / 90 % across) at 89-97 % down (also low bars with gesture navigation), 6 spots per round, a new spot every 0.9 s while the home screen is still shown. Tigo keeps its measured spots.

## v2.138 (clone number, bind, speed, timer, READY count, human Recents close)
* **Clone number**: the FIRST clone has only the name (Mako / Tigo / Niko), the next ones 2, 3, 4 ... The new clone is the card whose number was not in the list before; only small app cards count (not whole rows). Clone Master: a first clone without a badge is found (the icon above the first badge) instead of tapping the lowest icon.
* **Bind in one go**: waits for the dialog, pastes, checks the box holds EXACTLY the Mother code, pauses, checks again, then presses Confirm once and only watches. New Settings group "Bind invitation code" (waits, tries, result time).
* **Settings**: new group "Mail / password paste - details".
* **Speed up to 100x** (slider max 10000 %, step 25). Gates against repeated risky taps keep 350 ms at least, loading waits keep half of their base time; Back / Home / Recents keep 300 ms between them and steps wait ~0.5 s after them.
* **Mission timer** under the STOP button (time of the running mission, then the last mission time).
* **READY + REPEAT**: counts the "Google Play Store" clones in Multiple App at the start and repeats exactly that many times, then stops (shown as 3/10 in the timer).
* **Recents**: Home, Recents, then the Multiple App card is pressed, held and pushed up like a finger; only that card.

## v2.142 (READY + REPEAT count starts after the existing clones; app is re-opened if it is thrown out)
* **READY + REPEAT count**: the total is still the number of "Google Play Store" clones, but counting now starts AFTER the Mako / Tigo / Niko clones that already exist in the list. Example: 10 Play Store clones and 4 Niko clones already there -> READY makes 6 more (timer 5/10 ... 10/10), then stops. If the existing clones already reach the Play Store number, nothing is started.
* **App left too early**: when the account is signed in (Home / profile / gender / birthday seen) but the launcher Home screen has been in front for 3.5 s before the code is bound, the SAME clone is opened again (max 4 times per account, 20 s apart). Nothing is closed and no new clone is made.

## v2.143 (2x speed, loading waits unchanged)
Full speed doubled (5000 % -> 10000 %): every wait, poll, tap / swipe / hold / drag time is half of before (floors lowered too). Waits for loading screens (msLoad: "Checking info", lists, etc.) are NOT shortened. The 300 ms gap between Back / Home / Recents and the 350 ms gate against repeated risky taps stay, so the app is not left by a double press.

## v2.144 (REPEAT fix, PLAY and READY)
* A finished mission reported twice no longer cancels / duplicates the next account (second report is ignored).
* The next account now starts after the pause even if a late callback cleared the running flags; only a real STOP (button or volume key) or REPEAT OFF prevents it.
* Self-heal: if 6 s after the pause the next account is still not running, it is started ("next account did not start by itself - starting it now"). Same after a failed attempt with REPEAT on.

## v2.145 (REPEAT never idles on the profile page)
* Bind failed too many times with REPEAT ON: the account is skipped, the app is closed and the next account starts (before: the tool STOPPED on the profile page). With REPEAT OFF it still stops and leaves the app open. READY counts the skipped account as done.
* Profile page without a "Bind invitation code" row (only "Invite to get bonus", as on some Niko / Tigo accounts): that row is tapped and the Bind steps continue from the page it opens.

## v2.146 (Mako / Niko faster)
The speed setting is global, but several fixed real-time waits only slowed Mako and Niko (Tigo's first tap usually hits, so it never waited). Shortened: Google button by position 3 s -> 1.2 s (login screen without a readable "Google" text), profile-icon retry 0.9 s -> 0.55 s (Tigo keeps 0.9 s), profile round rest 1.2 -> 0.7 s, back-to-back guard 0.4 -> 0.25 s, Reward popup re-tap 0.7 -> 0.35 s, Gender re-tap floor 120 -> 60 ms. Loading waits are unchanged.

## v2.147 (mission finishes right after the bind)
The "bind stays confirmed" check counted TICKS (bind_stable_s / ms(900)). After the 2x speed a tick is only a few ms long, so it needed ~110 ticks, and every tick is a full screen scan (0.1-0.3 s) -> the check lasted tens of seconds instead of ~1 s, and the mission (and with it REPEAT, the Recents close of the finished app) was delayed or ran into the "not confirmed" retry. The check now uses the real clock: bind_stable_s seconds (1 s), whatever the speed.

## v2.148 (version bump)
Version bump only (versionCode 146).

## v2.149 (REPEAT starts the next account after every finished mission)
* `missionDone()` ignored a finished mission whenever the `playing` flag had been cleared by a late callback, so with REPEAT ON nothing started the next account. Now it is ignored only if the mission was really stopped (STOP clears both `playing` and `autoOn`) or the next account is already pending. versionCode 147.

## v2.150 (the app is no longer left before the mission is finished)
* **Back guard**: while a signed-in account is being worked on (code not bound yet), Back is refused when the app is on its root Home screen with no sheet / popup / Bind dialog in front (that Back is what threw the app out to the phone's Home screen). Back still works to close the Filter sheet, My Props / Sensitive Content popups and the Bind dialog.
* **Faster re-entry**: if the phone's Home screen still shows up before the mission is finished (crash, gesture, other app), the SAME clone is opened again after 1.5 s (before 3.5 s), up to 12 times per account, 8 s apart (before 4 times, 20 s apart). Nothing is closed and no new clone is made.

## v2.151 (Tigo: app no longer thrown out after Gender -> Home)
* The Filter sheet check ("Video Resolution") and the Back guard counted HIDDEN / off-screen nodes too. Tigo keeps such a node on its Home screen, so the tool thought a Filter sheet was open, pressed Back on the Home screen (and the Back guard let it through) = the app was thrown out to the phone's Home. Now only a node that is really visible counts (Video Resolution, Cannot be bound, Sensitive Content), and the Filter Back is pressed at most 2 times per appearance.

## v2.152 (Tigo: Back never pressed on a Tigo / Niko root page; Filter sheet needs 2 texts)
* The Filter-sheet check now needs "Video Resolution" AND ("Country" or "Confirm") visible; the Back guard refuses every Back on a Tigo / Niko page after sign-in unless a real sheet / dialog is open.

## v3.11
Mission not finished + signed in: Back is pressed ONLY when a sheet / popup / Bind dialog is in front (all apps). Taps never land on the phone navigation bar.
If the app is still thrown out before the mission ends (crash / anything else), the tool removes the Multiple App / clone cards from Recents, opens the SAME clone again and carries on from the screen it sees. Tries: Cfg "leave_retries" (default 12).

## v3.12 (app no longer leaves during Bind)
* Back guard no longer switches itself off when the clone number is unknown (RESUME / manual start) or when the screen cannot be read for a moment (keyboard opening): Back is refused there, unless the Bind dialog was just seen.
* Taps are kept off the phone navigation bar in the same cases.
* "App was left" detection (which closes Recents and reopens the clone) is ignored while Bind is running, while the Bind dialog is up, or while any real app window is still visible.
* "Bind dialog gone before Confirm" is re-checked 5 times (0.4 s apart) before the tool walks back and redoes Bind.

## v3.13 (2x speed, waiting times unchanged)
* Global speed 2x (FULL_SPEED 10000 -> 20000): every action wait (postS steps, screen-check throttle, poll tick) is half as long; floors lowered (wait 4->2 ms, poll 8->4 ms, screen-check throttle 40->20 ms, same-tick scan cache 100->60 ms).
* NOT changed: loading waits (msLoad, never below half of base), tap-repeat gates (msSafe, min 350 ms), Back/Home/Recents spacing, sign-in / Google / Bind real-time clocks, and the Mail / Password / Bind PASTE steps (own PASTE_SPEED, still 10000).

## v3.14 (Tigo: Birthday -> Confirm -> wait for Home -> profile icon)
* After **Confirm** on the Birthday screen the tool now WAITS for the Home screen (real time, not shortened by the speed). While it waits there is no Back, and the "app was left" re-open needs 8 s (was 0.6 s) instead of firing at once.
* Confirm is no longer hit every 0.35 s at high speed: at least 1.4 s (real time) between presses, and after 2 presses with the right date it stops pressing for 10 s and waits for Home (then presses again if the Birthday screen is really still there).
* The Birthday Confirm is the LOWEST visible "Confirm" (the stale Gender page also has one). Tigo has no arrow button, so when no Confirm is found there is NO blind tap by position any more (that tap could land on the Home screen).
* Tigo Home is recognised by its "Start" button alone once Birthday was confirmed (the "Free" label / tab bar are not always readable), so the profile icon is tapped at once.
* If Home is still not readable 2.5 s after Confirm, the profile icon is tapped by position (up to 6 spots, 2.5 s apart); stale Birthday / Gender nodes no longer block that blind tap.

## v3.15 (Tigo: Home loading after Birthday no longer closes the app)
* "The app was left" (launcher in front -> close in Recents + reopen) is no longer concluded while the TOP application window still belongs to the app. While Tigo loads its Home after Birthday the active window can be the launcher for a moment and the loading screen gives no readable texts; that used to look like "app thrown out" and the app was closed. Now the tool only reopens when the launcher itself is the top window.
* Speed: the global speed (FULL_SPEED 20000) already applies to Tigo, Niko and Mako alike. The only per-app gap is the profile-icon retry (Tigo 0.9 s, Mako / Niko 0.55 s), which is left as it is.

## v3.16 (Mako login: faster re-tap on Google)
* Mako often ignores the first tap on "Google". The check "is the login screen still there?" waited 5 real seconds (not shortened by the speed) before tapping again, so every missed tap cost 5 s. It now re-taps after 2.2 s (node click and real touch alternate, max 8 taps as before), and the extra sign-in wait while the login screen is still visible is 2 s instead of 5 s.

## v3.17 (speed x50, faster mail / password paste)
* FULL_SPEED 20000 -> 1000000 (50x), PASTE_SPEED 10000 -> 500000 (50x). Waits that already sit at their floor (2 ms, the 350 ms tap gate, half of a loading wait, 5 ms paste floor) do not get shorter; only waits above their floor shrink.
* Mail / password: the box is tapped as soon as it is seen, the text is pasted the moment it has focus, checked after 60 ms (first try) / 100 ms and pasted again at once when it did not land (the loop checks every 15 ms, was 30 ms). It never gives up while the screen is there.

## v3.18 (faster: Multiple App open, Google services, I agree)
* Opening Multiple App: the check "is it in front yet?" ran every 500 ms real time, so the clone step started up to 0.5 s late. It now checks every 80 ms (the relaunch moments stay at 2.5 s / 5.5 s, the total wait stays 9 s / 5 s).
* Google services: gap between MORE and ACCEPT 1.2 s -> 0.45 s.
* I agree: if the first tap did not make the screen react, the next try comes after 1.2 s (was 2 s).
* Mail / password paste, clone steps and speed: unchanged from v3.17 (already at their floor; the first paste is made the moment the box has focus and repeated when the text did not land).

## v3.19 (faster mail box fill)
* The "box has focus?" check used the 60 ms scan cache (an old snapshot) and the paste wait was capped at 5 ms, so the first paste always went into a box that was not ready, was wiped, and the tool had to look, wait and paste again. Now: the focus is read LIVE, the first paste goes out the moment the cursor is in the box (up to 0.12 s wait at most), so the first paste lands.
* After the node click the tool looks at the live node: the extra real tap (20 ms gesture + dispatch) is only sent when the box really did not take focus.
* Paste watch loop every 10 ms (was 15 ms). Mail and password use the same code.

## v3.20 (screen first, box fill never stalls)
* SCREEN FIRST: the clone loop no longer walks its steps one after the other. At every tick it looks at the screen in front and acts on THAT: Google sign-in / password box in front -> handed over at once (all earlier steps skipped); Mako login in front -> "Google" is pressed at once (no waiting for steps 0-4). "Screen is already further on" now needs 2 looks (was 3).
* The mail / password box is the FIRST thing every screen pass does (before I agree, Gender, reward ...).
* Box detection is FAST: each app window is asked "is this text here?" (one call) instead of the tool walking the whole tree node by node every 60 ms. A "Work email" / "Email or phone" labelled text box also counts as the sign-in screen even when the title texts are not readable.
* Box fill self-heals: the fill chain (tap box -> paste -> check -> NEXT) now sends a heartbeat; if the screen is still there 1.5 s after the start and the chain has died, it is started again. Before, a screen was marked "done" after the first start and a dropped step meant the box was never filled.

## v3.20b (I agree fast)
* "I agree" is looked for right after the mail / password box (before the full screen scan) and found by the window itself (no tree walk).
* 1st try = node click at once: no floating-bubble drag, no hiding the tool, no waits. Only if the screen does not react the old careful way (bubble drag + hidden tool + real touch) follows, first after 0.6 s (was 1.2 s).

## v3.20c (password box never gets the mail)
* The password screen is recognised by ANY of "Show password" / "Forgot password" / "Enter your password" or a visible password-type box (was: both of the first two). A screen that showed only one was not recognised and the MAIL was pasted into the password box.
* Safety: the mail chain stops at once when the password screen is in front (and the password chain when the sign-in screen is), before every paste / NEXT. The screen handler then starts the right chain.

## v3.20d (wait for the box, bubble drag back, lighter scans)
* Mail / password box: if the box is not on screen yet, the chain WAITS for it (looks every 30 ms, up to 10 s) instead of pasting into nothing and retrying slowly.
* The other handlers' full screen scans no longer run while the box fill chain is alive (they starved the chain on the main thread = slow retries); the scan pass floor is 50 ms (was 20 ms). The chain heartbeat is cleared the moment the chain ends.
* I agree: the fast node click is used only when nothing covers the button. When Mako's bubble / popup covers it, it is dragged away first (as before; the tool's slide-up wait is 260 ms, was 500 ms).
* Sign-in screen: a plain text box inside a Google / Chrome / WebView window before sign-in also counts as the mail box when the labels cannot be read.

## v3.20e (I agree: Mako bubble on top of the button)
* The bubble finder no longer ignores wide-but-short overlay windows (only windows above 25 % of the screen are skipped).
* After the bubble drag the tool LOOKS whether the bubble is gone; if it still covers the button it is dragged again slowly (400 ms press, 600 ms move) before I agree is pressed.
* Real touches on I agree go to the LEFT part of the button (left edge / bottom-left), where the bubble does not cover it, instead of the centre.

## v3.20f (two speed sliders again)
* Settings page, card "Speed (drag + / -)": TWO sliders, both default 10000x (max 10000x, min 0.25x), live, saved:
  1. "Speed - everything EXCEPT mail / password": every clone step, tap, swipe, Google screen, I agree, Gender, reward, profile, Bind ...
  2. "Mail / password speed": ONLY the mail / password box (tap box, paste, check, NEXT).
  Neither slider changes the other. Reset all puts both back to 10000x.
