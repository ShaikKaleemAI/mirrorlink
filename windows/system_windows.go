package main

import (
	"fmt"
	"math"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"syscall"
	"unicode/utf16"
	"unsafe"
)

var (
	user32           = syscall.NewLazyDLL("user32.dll")
	kernel32         = syscall.NewLazyDLL("kernel32.dll")
	sendInput        = user32.NewProc("SendInput")
	setCursorPos     = user32.NewProc("SetCursorPos")
	getCursorPos     = user32.NewProc("GetCursorPos")
	getSystemMetrics = user32.NewProc("GetSystemMetrics")
	registerHotKey   = user32.NewProc("RegisterHotKey")
	getMessage       = user32.NewProc("GetMessageW")
	setDpiAware      = user32.NewProc("SetProcessDPIAware")
	keepAwake        = kernel32.NewProc("SetThreadExecutionState")
)

// INPUT as Windows lays it out: a type, then the larger of the mouse and keyboard records
type mouseInput struct {
	kind      uint32
	_         uint32
	dx, dy    int32
	data      uint32
	flags     uint32
	time      uint32
	_         uint32
	extraInfo uintptr
}
type keyInput struct {
	kind      uint32
	_         uint32
	vk, scan  uint16
	flags     uint32
	time      uint32
	_         uint32
	extraInfo uintptr
	_         [8]byte
}

const (
	keyUp      = 0x0002
	keyUnicode = 0x0004
	keyExtend  = 0x0001
)

func mouse(flags, data uint32) {
	in := mouseInput{flags: flags, data: data}
	sendInput.Call(1, uintptr(unsafe.Pointer(&in)), unsafe.Sizeof(in))
}

func key(vk, scan uint16, flags uint32) {
	in := keyInput{kind: 1, vk: vk, scan: scan, flags: flags}
	sendInput.Call(1, uintptr(unsafe.Pointer(&in)), unsafe.Sizeof(in))
}

var named = map[string]uint16{"esc": 0x1B, "tab": 0x09, "ctrl": 0x11, "alt": 0x12, "shift": 0x10, "cmd": 0x5B, "left": 0x25,
	"up": 0x26, "right": 0x27, "down": 0x28, "enter": 0x0D, "backspace": 0x08, "delete": 0x2E, "caps_lock": 0x14, "home": 0x24,
	"end": 0x23, "page_up": 0x21, "page_down": 0x22, "insert": 0x2D, "print_screen": 0x2C, "menu": 0x5D,
	"f1": 0x70, "f2": 0x71, "f3": 0x72, "f4": 0x73, "f5": 0x74, "f6": 0x75, "f7": 0x76, "f8": 0x77, "f9": 0x78, "f10": 0x79, "f11": 0x7A, "f12": 0x7B}
var extended = map[uint16]bool{0x5B: true, 0x25: true, 0x26: true, 0x27: true, 0x28: true, 0x2E: true, 0x24: true, 0x23: true, 0x21: true, 0x22: true, 0x2D: true, 0x2C: true, 0x5D: true}
var buttons = map[string][2]uint32{"left": {0x0002, 0x0004}, "right": {0x0008, 0x0010}, "middle": {0x0020, 0x0040}}

var (
	heldKeys    = map[string]uint16{}
	heldButtons = map[string]bool{}
	carry       [2]float64
	wheel       [2]float64
)

func screenSize() (float64, float64) {
	w, _, _ := getSystemMetrics.Call(0)
	h, _, _ := getSystemMetrics.Call(1)
	return math.Max(float64(int32(w)), 2), math.Max(float64(int32(h)), 2)
}

type point struct{ x, y int32 }

func cursor() (point, bool) {
	var p point
	r, _, _ := getCursorPos.Call(uintptr(unsafe.Pointer(&p)))
	return p, r != 0
}

func pointer() (float64, float64, bool) {
	p, ok := cursor()
	w, h := screenSize()
	r := func(v float64) float64 { return math.Round(v*10000) / 10000 }
	return r(float64(p.x) / (w - 1)), r(float64(p.y) / (h - 1)), ok
}

func place(x, y float64) {
	setCursorPos.Call(uintptr(int32(x)), uintptr(int32(y)))
	mouse(0x0001, 0) // a zero move, so programs notice the pointer has arrived
}

func apply(m input) {
	w, h := screenSize()
	switch m.T {
	case "move":
		place(math.Round(clamp(m.X, 0, 1)*(w-1)), math.Round(clamp(m.Y, 0, 1)*(h-1)))
	case "rel":
		carry[0] += clamp(m.DX, -1, 1) * w
		carry[1] += clamp(m.DY, -1, 1) * w
		sx, sy := math.Trunc(carry[0]), math.Trunc(carry[1])
		if p, ok := cursor(); ok && (sx != 0 || sy != 0) {
			carry[0] -= sx
			carry[1] -= sy
			place(clamp(float64(p.x)+sx, 0, w-1), clamp(float64(p.y)+sy, 0, h-1))
		}
	case "down", "up":
		if b, ok := buttons[m.B]; ok {
			if m.T == "down" {
				mouse(b[0], 0)
				heldButtons[m.B] = true
			} else {
				mouse(b[1], 0)
				delete(heldButtons, m.B)
			}
		}
	case "scroll":
		wheel[0] += clamp(m.DX, -10, 10)
		wheel[1] += clamp(m.DY, -10, 10)
		x, y := math.Trunc(wheel[0]), math.Trunc(wheel[1])
		wheel[0] -= x
		wheel[1] -= y
		if y != 0 {
			mouse(0x0800, uint32(int32(y*120)))
		}
		if x != 0 {
			mouse(0x1000, uint32(int32(-x*120)))
		}
	case "keydown", "keyup":
		vk, ok := named[m.K]
		r := []rune(m.K)
		if !ok && len(r) != 1 {
			return
		}
		var flags uint32
		if !ok {
			c := r[0]
			switch {
			case c >= 'a' && c <= 'z':
				vk = uint16(c - 32)
			case c >= 'A' && c <= 'Z', c >= '0' && c <= '9':
				vk = uint16(c)
			case c == ' ':
				vk = 0x20
			default: // a symbol: type the character itself
				if m.T == "keydown" {
					typeText(m.K)
				}
				return
			}
		}
		if extended[vk] {
			flags = keyExtend
		}
		if m.T == "keydown" {
			key(vk, 0, flags)
			heldKeys[m.K] = vk
		} else {
			key(vk, 0, flags|keyUp)
			delete(heldKeys, m.K)
		}
	case "text":
		t := []rune(m.V)
		if len(t) > 500 {
			t = t[:500]
		}
		typeText(string(t))
	case "release":
		releaseHeld()
	}
}

func typeText(s string) {
	for _, u := range utf16.Encode([]rune(s)) {
		if u == '\n' {
			key(0x0D, 0, 0)
			key(0x0D, 0, keyUp)
			continue
		}
		key(0, u, keyUnicode)
		key(0, u, keyUnicode|keyUp)
	}
}

func releaseHeld() {
	for k, vk := range heldKeys {
		flags := uint32(keyUp)
		if extended[vk] {
			flags |= keyExtend
		}
		key(vk, 0, flags)
		delete(heldKeys, k)
	}
	for b := range heldButtons {
		mouse(buttons[b][1], 0)
		delete(heldButtons, b)
	}
}

func release() { inputMu.Lock(); defer inputMu.Unlock(); releaseHeld() }

func startSystem() {
	setDpiAware.Call()
	go func() { // the emergency stop and "stay awake" both belong to one thread
		runtime.LockOSThread()
		keepAwake.Call(0x80000000 | 0x00000001 | 0x00000002)
		if r, _, _ := registerHotKey.Call(0, 1, 0x0001|0x0002|0x0004, 'Q'); r == 0 {
			fmt.Println("Ctrl+Alt+Shift+Q is taken by another program: close this window to stop.")
		}
		var msg struct {
			hwnd, message, wparam, lparam uintptr
			time                          uint32
			x, y                          int32
		}
		for {
			r, _, _ := getMessage.Call(uintptr(unsafe.Pointer(&msg)), 0, 0, 0)
			if int32(r) <= 0 {
				return
			}
			if uint32(msg.message) == 0x0312 {
				release()
				os.Exit(0)
			}
		}
	}()
}

// runs the new installer; Windows asks the person to allow it
func install(path string) error {
	shell := syscall.NewLazyDLL("shell32.dll").NewProc("ShellExecuteW")
	verb, _ := syscall.UTF16PtrFromString("runas")
	file, _ := syscall.UTF16PtrFromString(path)
	args, _ := syscall.UTF16PtrFromString("/S")
	if r, _, _ := shell.Call(0, uintptr(unsafe.Pointer(verb)), uintptr(unsafe.Pointer(file)), uintptr(unsafe.Pointer(args)), 0, 1); r <= 32 {
		return fmt.Errorf("not allowed to install (code %d)", r)
	}
	return nil
}

// a window of its own without address bar, drawn by the Edge engine that Windows already has (or Chrome).
// It has its own profile, so closing it ends its process; returns when that happens.
func openWindow(url string) bool {
	profile := filepath.Join(os.Getenv("LocalAppData"), "MirrorLink", "window")
	for _, base := range []string{os.Getenv("ProgramFiles(x86)"), os.Getenv("ProgramFiles"), os.Getenv("LocalAppData")} {
		for _, exe := range []string{`Microsoft\Edge\Application\msedge.exe`, `Google\Chrome\Application\chrome.exe`} {
			p := filepath.Join(base, exe)
			if _, err := os.Stat(p); base == "" || err != nil {
				continue
			}
			cmd := exec.Command(p, "--app="+url, "--user-data-dir="+profile, "--no-first-run", "--no-default-browser-check",
				"--disable-background-mode", "--window-size=1100,820",
				// nearby devices must be told this computer's real address, or they cannot find it without internet
				"--disable-features=WebRtcHideLocalIpsWithMdns")
			if cmd.Start() == nil {
				cmd.Wait()
				return true
			}
		}
	}
	// never fall back to the web browser: say what is missing instead
	title, _ := syscall.UTF16PtrFromString("MirrorLink")
	text, _ := syscall.UTF16PtrFromString("MirrorLink needs Microsoft Edge to show its window. Edge comes with Windows 10 and 11. Install or repair it, then open MirrorLink again.")
	syscall.NewLazyDLL("user32.dll").NewProc("MessageBoxW").Call(0, uintptr(unsafe.Pointer(text)), uintptr(unsafe.Pointer(title)), 0x30)
	os.Exit(1)
	return false
}
