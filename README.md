# Buds Gestures (Android)

Head gestures and safer call controls for **Galaxy Buds Live** — works with **WhatsApp** calls too.

## Earbud features (like Galaxy Wearable / Galaxy Buds Client)

- Battery for each earbud and the case, and whether each earbud is in your ear, out, or in the case
- Noise cancelling, and relieving pressure with ambient sound
- Equalizer presets (Bass boost, Soft, Dynamic, Clear, Treble boost) and left/right balance
- Find my earbuds (play a sound, mute either side)
- Touch controls: lock, and each earbud's touch & hold action
- Seamless connection, call path control
- Firmware info, self test, pairing mode, factory reset
- Earbud and case battery with voltage and temperature, a home-screen widget, and an
  iPhone-style pop-up when the buds connect
- Starts by itself when the buds connect over Bluetooth

## Gestures

| Situation | Touch | Head |
|---|---|---|
| Call ringing | Double tap = answer · Touch & hold = decline | Nod once = answer · Shake once = decline |
| In a call | Double tap = end call | Tilt head left and hold: a beep every second, call ends after 3 s (rolling over in bed doesn't count) |
| Music | Buds' normal controls | Nod = play · Shake = pause (once by default, twice in settings) |
| Any time ("Other" mode) | Hold left / right = your choice (volume, play/pause, assistant, lock phone) | |

## Install

1. Download `BudsGestures-apk` from the latest run on this repo's **Actions** tab, unzip, copy `app-debug.apk` to the phone and open it (allow installing from this source).
2. **Galaxy Wearable must let go of the Buds:** Settings → Apps → *Galaxy Buds Live Manager* (show system apps if needed) → **Disable** (or Force stop). Only one app can use the Buds' settings channel. Re-enable it any time you want Wearable back.
3. Open **Buds Gestures**:
   - **Grant permissions** (Bluetooth, phone, notifications).
   - **Allow notification access.** Android blocks this for sideloaded apps at first: if the switch is greyed out, go to Settings → Apps → Buds Gestures → ⋮ (top right) → **Allow restricted settings**, then try again.
   - Optional: **Allow Accessibility** (only needed for "both buds = lock phone" and opening the assistant).
     Same "Allow restricted settings" step applies if it's greyed out.
   - Tap **Start**. Status should change to *Connected to Galaxy Buds Live…* and the head-tracking rate should be above 0.
   - Tap **Set buds' touch & hold to "Other"** – needed for decline-by-hold, the left/right hold
     actions and both-buds lock (in that mode touch & hold no longer switches noise control).
4. It starts in **Test mode**: everything is only listed under *Activity* (with a short beep for gestures);
   nothing is answered, declined or paused. Try nods and shakes, then have someone **WhatsApp-call you**
   and double tap / touch & hold. The *Activity* list shows which earbud buttons reached the app
   (e.g. `Earbud button: NEXT`). Send that list to Claude if taps don't show up. When it behaves well,
   switch Test mode off.

## Touch lock (wet hands)

Wet fingers can make the buds think you're touching & holding. Lock the touch controls while washing,
exercising or in the rain — head gestures keep working:
- the **Lock touch** button on the app's notification,
- the **Buds touch** quick-settings tile (swipe down → edit tiles → add it), or
- the button in the app.

While locked, the buds ignore all touches, including the built-in call controls.

## Tips

- Gestures too easy / too hard to trigger → change **Sensitivity**.
- To put touch & hold back to normal → **Restore touch & hold to noise control**.
- Phone call labels are matched in English (Answer / Decline / Hang up / End call).

Protocol details are based on [Galaxy Buds Client](https://github.com/timschneeb/GalaxyBudsClient)
by Tim Schneeberger. The earbud pictures (`app/src/main/res/drawable-nodpi/budslive_*.png`) are also
taken from that project. Like it, this app is licensed under the GPL-3.0 (see `LICENSE`).
