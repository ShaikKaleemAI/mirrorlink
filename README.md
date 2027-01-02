# MirrorLink
Laptop screen and sound on your phone. Open the hosted website, scan the QR, allow. Nothing is stored.

## File share

The first screen of the website and of both apps offers **Screen share** and **File share**. In File share, **Send** shows a QR code and a typed code; **Receive** scans it. Files are encrypted end to end and go directly between the devices when possible, otherwise through the same relay. Nearby mode (apps only) needs no internet. The Android app saves received files in Downloads.

## Host it (once, nothing to install)
1. Create a GitHub repository and upload everything in this folder (`server.js` must be at the top level).
2. On https://render.com choose **New > Blueprint**, pick the repository, and Apply.
3. Open the `https://....onrender.com` address it gives you. It opens on a scanner; the sender taps **Show my QR**.

Any Node or Docker host with WebSocket support also works (a `Dockerfile` is included). Run one instance.

## Use it
1. Laptop: open your site in Chrome or Edge and tap **Show my QR**.
2. Other device (phone or another laptop): scan the QR, pick a photo of it, or type the 8-character code shown under it. Then tap **Connect**.
3. Laptop: tap **Allow**, choose **Entire screen**, turn on system audio.

## Saved devices (connect without asking)
Tick **Always allow this device** when you allow it. It then appears under **Saved devices** on the laptop, and the
laptop appears on the other device's home page. Keep the laptop's MirrorLink tab open and sharing. After closing the tab
or restarting, someone has to click **Start sharing for saved devices** once. Use **Remove** to take access away.
This cannot wake a powered-off or sleeping laptop, or see or unlock the Windows lock screen.

## When the laptop locks
Windows stops screen capture when it locks, and no website can unlock it. Connected devices stay connected and show
**Screen is paused**. Unlock at the laptop and click **Resume sharing**; the picture returns without reconnecting.

## Watching from another laptop
Open the site, type the code and click **Connect**. Once control is allowed, your mouse, wheel and keyboard work on the
shared laptop. Use full screen in Chrome or Edge to pass on Esc, Alt+Tab and the Windows key.

## Control the shared laptop (Windows, one time)
Allow control (or tap **Set up control**), tap **Download essential file** and open it. After the first time, **Start control app** on the site launches it. It installs what it needs
(Python through winget if missing), then connects by itself. Windows may warn before opening it.
Open the same file again whenever you want control. Close its window, or press Ctrl+Alt+Shift+Q, to stop.

## Mobile data or strict networks (recommended)
Add a relay so phones connect from anywhere. In the Cloudflare dashboard open Realtime > TURN, create a key,
then set `CF_TURN_KEY_ID` and `CF_TURN_API_TOKEN` in your host's environment variables (leave blank to skip).
Check Cloudflare's current TURN pricing. Any other provider works through `TURN_URL`, `TURN_USER`, `TURN_PASS`.
The site hands short-lived relay credentials to its visitors, so watch your usage if you share the address widely.

## Reconnecting and safety
- An approved phone reconnects by itself after a lock, reload or network change (for up to 30 minutes away).
  Control comes back only if it was away under 2 minutes.
- Disconnect (either side) or Stop everything removes that approval.
- Reloading the laptop page forgets all phones.
- The helper stops instantly with Ctrl+Alt+Shift+Q.
- Pairing messages are encrypted with a key that is only in the QR (the typed code unlocks a locked copy of it). You still have to trust whoever hosts
  the website, because the host serves the code.

## Limits
- Free Render services sleep after 15 idle minutes; the first visit then takes about a minute.
- HTTPS is required (localhost also works on the laptop itself).
- Sound sharing works best in Chrome/Edge on Windows.
- 6 viewers per laptop by default (`MAX_VIEWERS`). Run one server instance.
- Control covers the main monitor, not Windows admin prompts or the lock screen.

## The Android app

`public/MirrorLink.apk` (standard) scans or takes a code to watch and control other screens, and shares the phone's
screen and, on Android 10+, its playback sound (never the microphone).

`public/MirrorLink-control.apk` (control edition) also lets an approved device tap and type. It uses Android's
Accessibility service, and Play Protect blocks such apps when installed from a download (in India and some other
countries), so install it with `adb install -r MirrorLink-control.apk`. Publishing on Google Play is the other route.

Both have the same package name and signing key, so one can be installed over the other.
Rebuild with `android/build.sh` (set `SITE` to fill in your address). Keep the keystore private.

## Nearby and Anywhere

- **Anywhere** goes through the website. The two devices can be on any networks. Some office and mobile networks
  also need a TURN relay (`/config` shows `"turn":"ready"` when one is set up).
- **Nearby** needs no internet. Both devices run the app and are on the same Wi-Fi or hotspot. The sharing device
  is its own relay. It works phone to phone, phone to computer, computer to phone and computer to computer.

## MirrorLink for Windows

`windows/` is a single program with the website, the relay and mouse/keyboard control built in. It opens in its
own window; closing the window stops everything.

Windows Firewall lets other devices contact MirrorLink itself but not the browser engine inside its window, so the
app carries a small relay (`windows/media.go`, UDP 47802 and 47810-47999) that only this computer can open.

Build the installer (needs Go and NSIS): `npm install && windows/build.sh`

## Releasing an update

Installed apps read `public/version.json`. When it lists a newer release, they stop working until updated.

- Android: raise `versionCode` and `versionName` in `android/AndroidManifest.xml`, run `android/build.sh` with the same keystore.
- Windows: raise `BUILD` and `NAME` in `windows/build.sh`, run it with the same update key (`UPDATE_KEY`).
- Push everything in `public/` together, so the version file and the downloads always match.

Keep the keystore and the update key private and backed up. Without them installed apps cannot be updated.
