# Galaxy Buds (Android)

Head gestures and hands-free call controls for **Galaxy Buds Live** on any Android phone — works with **WhatsApp** calls too.

## Screenshots

| | | |
|:---:|:---:|:---:|
| <img src="docs/screenshots/main.jpg" width="240" alt="Main screen"> | <img src="docs/screenshots/earbuds.jpg" width="240" alt="Earbud settings"> | <img src="docs/screenshots/gestures.jpg" width="240" alt="Head gesture settings"> |
| Main screen | Earbud settings | Head gestures |
| <img src="docs/screenshots/practice-ringing.jpg" width="240" alt="Practice call ringing"> | <img src="docs/screenshots/practice-call.jpg" width="240" alt="Practice hang-up"> | <img src="docs/screenshots/touch.jpg" width="240" alt="Touch controls"> |
| Practice call | Practise hanging up | Touch controls |
| <img src="docs/screenshots/noise.jpg" width="240" alt="Noise control"> | <img src="docs/screenshots/equalizer.jpg" width="240" alt="Equalizer"> | <img src="docs/screenshots/find.jpg" width="240" alt="Find my earbuds"> |
| Noise control | Equalizer | Find my earbuds |
| <img src="docs/screenshots/battery.jpg" width="240" alt="Battery history"> | <img src="docs/screenshots/advanced.jpg" width="240" alt="Advanced settings"> | <img src="docs/screenshots/about.jpg" width="240" alt="About and system"> |
| Battery history | Advanced, wear detection & pop-up | About & system |

## Gestures

| Situation | Head | Touch |
|---|---|---|
| Call ringing | Nod once = answer · Shake once = decline | Touch & hold = decline (optional) |
| In a call | – | Double tap or touch & hold = end the call |
| Music & videos | Nod = play · Shake = pause (once, or twice in settings) | Double tap = next · Triple tap = previous |

- Works for normal phone calls and WhatsApp calls.
- **Say who's calling:** the caller's name is spoken in your buds ("Call from Mum, on WhatsApp"; unsaved numbers are "Unknown caller"). For phone calls this needs call log and contacts access – the app asks under *Finish setup*.
- **Touch & hold ends calls:** during a call the buds' touch & hold switches to ending the call, and goes back to your own setting (e.g. Volume) afterwards.
- **Tells you when gestures stop working** ("Head gestures paused" / "…are back"), e.g. when the buds' motion sensor stops.
- **Falls asleep with you:** once your head has hardly moved for 15 minutes, music and videos pause (Head gestures → *Pause when I fall asleep*: off, 10, 15 or 30 min). Nod twice, or press play, to carry on.
- **Calibrate** once per pair (Head gestures → Fit) so the app knows how the buds sit in your ears.
- **Practice call** lets you try answering and declining without a real call. **Test mode** (off by default) only logs – calls aren't answered while it's on.

## Earbud features (like Galaxy Wearable / Galaxy Buds Client)

- Battery for each earbud and the case (the last case reading is remembered while the buds are out), voltage, temperature, and whether each bud is in your ear, out, or in the case
- **Battery history**: levels over time and how fast each bud drains
- Noise cancelling, and relieving pressure with ambient sound
- Equalizer presets and left/right balance
- Find my earbuds (play a sound, mute either side)
- Touch controls: touch lock, and each earbud's touch & hold action
- Wear detection: pause when you take the buds out, resume when you put them back
- Seamless connection, call path control
- Firmware info, self test, pairing mode, factory reset
- Home-screen widget (battery, noise cancelling, Find), quick-settings switches, and a pop-up when the buds connect
- Starts by itself when the buds connect over Bluetooth

## Install

1. On your phone, download [**GalaxyBuds.apk**](https://github.com/rofiliofernandes/galaxy-buds-live-gestures-android/releases/latest/download/GalaxyBuds.apk) and open it (allow installing from this source). Later releases install as updates.
2. **Galaxy Wearable must let go of the Buds:** Settings → Apps → *Galaxy Buds Live Manager* (show system apps if needed) → **Disable** (or Force stop). Only one app can use the Buds' settings channel. Re-enable it any time you want Wearable back.
3. Open **Galaxy Buds**:
   - **Grant permissions** (Bluetooth, phone, notifications).
   - **Allow notification access** (needed for WhatsApp calls and music). Android blocks this for sideloaded apps at first: if the switch is greyed out, go to Settings → Apps → Galaxy Buds → ⋮ (top right) → **Allow restricted settings**, then try again.
   - Connect your buds. The status should change to *Connected to Galaxy Buds Live…*.
   - Go to **Head gestures → Calibrate** and follow the steps, sitting upright.
   - Try a **Practice call**.

## Touch lock (wet hands)

Wet fingers can make the buds think you're touching & holding. Lock the touch controls while washing,
exercising or in the rain — head gestures keep working (Quick settings → **Lock touch controls**, or Touch controls).
While locked, the buds ignore all touches, including the built-in call controls.

## Tips

- Gestures too easy / too hard to trigger → change **Sensitivity** in Head gestures.
- If the app says the motion sensor is spinning or stopped: put both buds in the case, close the lid for 10 s, and put them back in.
- **Recent activity → Open full log** shows what the app saw and did; copy it when reporting a problem.
- Phone call buttons are matched in English (Answer / Decline / Hang up / End call).

Protocol details are based on [Galaxy Buds Client](https://github.com/timschneeb/GalaxyBudsClient)
by Tim Schneeberger. The earbud pictures (`app/src/main/res/drawable-nodpi/budslive_*.png`) are also
taken from that project. Like it, this app is licensed under the GPL-3.0 (see `LICENSE`).
