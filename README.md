# MirrorLink
Laptop screen and sound on your phone. Open the hosted website, scan the QR, allow. Nothing is stored.

## Host it (once, nothing to install)
1. Create a GitHub repository and upload everything in this folder (`server.js` must be at the top level).
2. On https://render.com choose **New > Blueprint**, pick the repository, and Apply.
3. Open the `https://....onrender.com` address it gives you. It opens on a scanner; the sender taps **Show my QR**.

Any Node or Docker host with WebSocket support also works (a `Dockerfile` is included). Run one instance.

## Use it
1. Sender (laptop): open your site in Chrome or Edge, click **Show my QR**, then **Start sharing**, pick **Entire screen**, tick system audio.
2. Receiver: open the site, scan the QR, check the number matches, click **Allow** on the laptop.

## Control from the phone (optional)
Browsers cannot move the mouse or type, so this needs one small app on the laptop.
1. On GitHub open **Actions > Build Windows helper > Run workflow**. When it finishes, download **MirrorLinkHelper** and unzip it.
2. Double-click it and paste your site address. Windows may warn that the app is unsigned.
3. Enter its code on the website, click **Connect helper**, then **Give control**.
If the browser asks to access apps or devices on your local network, click Allow. Close the helper to stop control.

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
- Pairing messages are encrypted with a key that is only in the QR. You still have to trust whoever hosts
  the website, because the host serves the code.

## Limits
- Free Render services sleep after 15 idle minutes; the first visit then takes about a minute.
- HTTPS is required (localhost also works on the laptop itself).
- Sound sharing works best in Chrome/Edge on Windows.
- 6 viewers per laptop by default (`MAX_VIEWERS`). Run one server instance.
- Control covers the main monitor, not Windows admin prompts or the lock screen.
