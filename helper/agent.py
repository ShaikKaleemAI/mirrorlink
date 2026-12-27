"""MirrorLink control helper. Listens only on this laptop (127.0.0.1)."""
import argparse, asyncio, json, os, secrets, sys
from urllib.parse import urlsplit

if sys.platform == "win32":  # use real pixels on scaled displays
    import ctypes
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(2)
    except Exception:
        ctypes.windll.user32.SetProcessDPIAware()

import websockets
from pynput.keyboard import Controller as Keyboard, GlobalHotKeys, Key
from pynput.mouse import Button, Controller as Mouse
from screeninfo import get_monitors

mouse, keyboard = Mouse(), Keyboard()
BUTTONS = {"left": Button.left, "right": Button.right}
KEYS = {n: getattr(Key, n) for n in ("esc", "tab", "ctrl", "alt", "shift", "cmd", "left", "up", "down", "right", "enter", "backspace", "delete")}
held_keys, held_buttons = set(), set()
scroll = [0.0, 0.0]


def screen():
    mons = get_monitors()
    return next((m for m in mons if m.is_primary), mons[0])


def release():
    for k in list(held_keys):
        keyboard.release(k)
    for b in list(held_buttons):
        mouse.release(b)
    held_keys.clear()
    held_buttons.clear()


def handle(m):
    t = m.get("t")
    if t == "move":
        s = screen()
        x = min(max(float(m["x"]), 0), 1)
        y = min(max(float(m["y"]), 0), 1)
        mouse.position = (s.x + round(x * (s.width - 1)), s.y + round(y * (s.height - 1)))
    elif t in ("down", "up") and m.get("b") in BUTTONS:
        b = BUTTONS[m["b"]]
        if t == "down":
            mouse.press(b)
            held_buttons.add(b)
        else:
            mouse.release(b)
            held_buttons.discard(b)
    elif t == "scroll":
        for i, key in enumerate(("dx", "dy")):
            scroll[i] += min(max(float(m[key]), -10), 10)
        sx, sy = int(scroll[0]), int(scroll[1])
        if sx or sy:
            mouse.scroll(-sx, sy)
            scroll[0] -= sx
            scroll[1] -= sy
    elif t in ("keydown", "keyup"):
        k = m.get("k", "")
        key = KEYS.get(k) or (k if len(k) == 1 else None)
        if key is None:
            return
        # Ctrl+C must not become Ctrl+Shift+C because the phone keyboard sent a capital
        if isinstance(key, str) and held_keys & {Key.ctrl, Key.alt, Key.cmd}:
            key = key.lower()
        if t == "keydown":
            keyboard.press(key)
            held_keys.add(key)
        else:
            keyboard.release(key)
            held_keys.discard(key)
    elif t == "text":
        keyboard.type(str(m.get("v", ""))[:500])
    elif t == "release":
        release()


def emergency_stop():
    release()
    print("\nEmergency stop: helper closed, control is off.", flush=True)
    os._exit(0)


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--origin", action="append", default=[], help="your deployed site, e.g. https://name.onrender.com")
    ap.add_argument("--port", type=int, default=3000, help="local website port")
    args = ap.parse_args()
    if not args.origin and getattr(sys, "frozen", False):  # double-clicked app
        url = input("Paste your MirrorLink website address (https://...): ").strip()
        parts = urlsplit(url if "://" in url else "https://" + url)
        args.origin = [f"{parts.scheme}://{parts.netloc}"]
    origins = [o.rstrip("/") for o in args.origin] + [f"http://localhost:{args.port}", f"http://127.0.0.1:{args.port}"]
    code = secrets.token_hex(4)
    fails = 0

    async def serve(ws, *_):
        nonlocal fails
        try:
            first = json.loads(await asyncio.wait_for(ws.recv(), 10))
            if fails >= 5 or not secrets.compare_digest(str(first.get("code", "")).encode(), code.encode()):
                fails += 1
                await ws.close(4001, "wrong code")
                return
            await ws.send('{"t":"ok"}')
            async for raw in ws:
                try:
                    handle(json.loads(raw))
                except Exception as e:  # one bad message must not stop control
                    print("ignored:", type(e).__name__)
        finally:
            release()

    GlobalHotKeys({"<ctrl>+<alt>+<shift>+q": emergency_stop}).start()
    async with websockets.serve(serve, "127.0.0.1", 8765, origins=origins, max_size=8192):
        print(f"\n  Helper code: {code}\n  Type it on the MirrorLink page. Emergency stop: Ctrl+Alt+Shift+Q.\n", flush=True)
        await asyncio.Future()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        release()
