# Buds Gestures (Android)

Head gestures and safer call controls for **Galaxy Buds Live** — works with **WhatsApp** calls too.

| Situation | Do this | Result |
|---|---|---|
| Call ringing | Nod twice | Answer |
| Call ringing | Shake head twice | Decline |
| In a call | Touch & hold a bud → beep → touch & hold again within 3 s | Hang up |
| Music playing | Shake head twice | Pause |
| Music paused | Nod twice | Play |

Head gestures are switched off during calls, so nodding while you talk never does anything.
A touch & hold while an earbud is slipping out / being pushed back in is ignored.

## Install

1. Download `BudsGestures-apk` from the latest run on this repo's **Actions** tab, unzip, copy `app-debug.apk` to the phone and open it (allow installing from this source).
2. **Galaxy Wearable must let go of the Buds:** Settings → Apps → *Galaxy Buds Live Manager* (show system apps if needed) → **Disable** (or Force stop). Only one app can use the Buds' settings channel. Re-enable it any time you want Wearable back.
3. Open **Buds Gestures**:
   - **Grant permissions** (Bluetooth, phone, notifications).
   - **Allow notification access.** Android blocks this for sideloaded apps at first: if the switch is greyed out, go to Settings → Apps → Buds Gestures → ⋮ (top right) → **Allow restricted settings**, then try again.
   - Tap **Start**. Status should change to *Connected to Galaxy Buds Live…* and the head-tracking rate should be above 0.
   - Tap **Set buds' touch & hold to "Other"** (needed for hang-up).
4. It starts in **Test mode**: gestures are only listed under *Activity* (with a short beep), nothing is answered or paused. Try nods and shakes, then a test call. When it behaves well, switch Test mode off.

## Tips

- Gestures too easy / too hard to trigger → change **Sensitivity**.
- To put touch & hold back to normal → **Restore touch & hold to noise control**.
- Phone call labels are matched in English (Answer / Decline / Hang up / End call).

Protocol details are based on [Galaxy Buds Client](https://github.com/timschneeb/GalaxyBudsClient) (GPL-3.0).
