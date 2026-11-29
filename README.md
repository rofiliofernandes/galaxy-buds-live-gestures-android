# Buds Gestures (Android)

Head gestures and safer call controls for **Galaxy Buds Live** — works with **WhatsApp** calls too.

| Situation | Touch | Head |
|---|---|---|
| Call ringing | Double tap = answer · Touch & hold = decline | Nod once = answer · Shake once = decline |
| In a call | Double tap = end call | Tilt head left & hold ~1 s → beep → nod once = hang up |
| Music | Buds' normal controls | Nod twice = play · Shake twice = pause |
| Any time | Touch & hold left / right = your choice (volume, assistant, play/pause) · **Both buds together = lock phone** | |

Nods, turns and tilts are measured as separate 3D rotations (calibrated from real Buds Live
readings), so tilting your head is never mistaken for a nod. Ordinary nodding and shaking while you
talk never ends a call.

Regular phone calls already work with the Buds' own touch controls. For **WhatsApp and other app
calls**, the app catches the Buds' taps and presses the call's Answer / Decline / Hang up buttons.
Looking down at the phone, looking around, or crossing a street doesn't answer or decline.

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

Protocol details are based on [Galaxy Buds Client](https://github.com/timschneeb/GalaxyBudsClient) (GPL-3.0).
