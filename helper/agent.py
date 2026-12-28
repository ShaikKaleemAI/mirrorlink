"""MirrorLink control helper. Listens only on this laptop (127.0.0.1)."""
import argparse, asyncio, json, os, secrets, socket, sys, webbrowser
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
KEY_NAMES = ["esc", "tab", "ctrl", "alt", "shift", "cmd", "left", "up", "down", "right", "enter", "backspace", "delete",
             "caps_lock", "home", "end", "page_up", "page_down", "insert", "print_screen", "menu"] + [f"f{i}" for i in range(1, 13)]
KEYS = {n: getattr(Key, n) for n in KEY_NAMES if hasattr(Key, n)}  # some keys do not exist on every system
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
    elif t == "rel":
        s = screen()
        dx = min(max(float(m["dx"]), -1), 1)
        dy = min(max(float(m["dy"]), -1), 1)
        x, y = mouse.position
        x = min(max(x + round(dx * s.width), s.x), s.x + s.width - 1)
        y = min(max(y + round(dy * s.width), s.y), s.y + s.height - 1)
        mouse.position = (x, y)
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
    ap.add_argument("--ask", action="store_true", help="ask for the website address")
    ap.add_argument("--open", help="open this website with control already paired")
    args = ap.parse_args()
    if not args.origin and (args.ask or getattr(sys, "frozen", False)):  # double-clicked
        url = input("Paste your MirrorLink website address (https://...): ").strip()
        parts = urlsplit(url if "://" in url else "https://" + url)
        args.origin = [f"{parts.scheme}://{parts.netloc}"] if parts.netloc else []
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
        except (websockets.ConnectionClosed, asyncio.TimeoutError, ValueError):
            pass  # a browser tab closed or sent nothing useful
        finally:
            release()

    GlobalHotKeys({"<ctrl>+<alt>+<shift>+q": emergency_stop}).start()
    with socket.socket() as probe:
        if probe.connect_ex(("127.0.0.1", 8765)) == 0:
            print("The control app is already running. You can close this window.")
            return
    async with websockets.serve(serve, "127.0.0.1", 8765, origins=origins, max_size=8192):
        print(f"\n  Helper code: {code}\n  Type it on the MirrorLink page. Emergency stop: Ctrl+Alt+Shift+Q.\n", flush=True)
        if args.open:
            webbrowser.open(f"{args.open.rstrip('/')}/share#helper={code}")
        await asyncio.Future()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        release()
