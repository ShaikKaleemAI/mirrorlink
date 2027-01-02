// MirrorLink for Windows: the screens, the relay and the control helper in one program.
// In "Nearby" mode nothing leaves the local network. Pages are only ever shown to this computer; other devices get the relay alone.
package main

import (
	"crypto/rand"
	"embed"
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"net"
	"net/http"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"
)

//go:embed web
var web embed.FS

var pages = map[string][2]string{
	"/share": {"index.html", "text/html"}, "/view": {"view.html", "text/html"},
	"/app": {"app.html", "text/html"}, "/style.css": {"style.css", "text/css"}, "/secure.js": {"secure.js", "text/javascript"},
	"/qr.js": {"qr.js", "text/javascript"},
	"/files": {"files.html", "text/html"}, "/jsqr.js": {"jsqr.js", "text/javascript"},
}

var (
	port       = flag.Int("port", 47800, "port for the local website")
	helperPort = flag.Int("helper-port", 8765, "port of the control helper")
	noWindow   = flag.Bool("no-window", false, "do not open the app window")

	targetMu sync.Mutex
	target   string // "" = this computer, otherwise host:port of the nearby computer we are connecting to
	anywhere bool   // true = over the internet, through the website's relay; false = nearby only
	appKey   = random(16)
	code     = random(4)
)

func random(n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return hex.EncodeToString(b)
}

func getTarget() string { targetMu.Lock(); defer targetMu.Unlock(); return target }

// a request from this computer's own window: loopback address and a loopback name (stops other websites posing as us)
func local(r *http.Request) bool {
	ip, _, _ := net.SplitHostPort(r.RemoteAddr)
	name, _, err := net.SplitHostPort(r.Host)
	if err != nil {
		name = r.Host
	}
	return net.ParseIP(ip).IsLoopback() && (name == "localhost" || name == "127.0.0.1")
}

func sameOrigin(r *http.Request) bool {
	o := r.Header.Get("Origin")
	return o == "http://localhost:"+strconv.Itoa(*port) || o == "http://127.0.0.1:"+strconv.Itoa(*port)
}

func isAnywhere() bool { targetMu.Lock(); defer targetMu.Unlock(); return anywhere }

// the website's relay settings, plus the address that links and QR codes must carry
func siteConfig() map[string]any {
	c := map[string]any{}
	client := http.Client{Timeout: time.Minute} // a sleeping free server takes a while to wake
	if r, err := client.Get(site + "/config"); err == nil {
		defer r.Body.Close()
		json.NewDecoder(r.Body).Decode(&c)
	}
	if c["ice"] == nil {
		c = map[string]any{"ice": []any{}, "turn": "off", "max": maxViewers}
	}
	c["base"] = site
	c["app"] = true
	return c
}

func answer(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	json.NewEncoder(w).Encode(v)
}

func addresses() []string {
	out := []string{}
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagLoopback != 0 {
			continue
		}
		as, _ := i.Addrs()
		for _, a := range as {
			if n, ok := a.(*net.IPNet); ok && n.IP.To4() != nil && n.IP.IsPrivate() {
				out = append(out, net.JoinHostPort(n.IP.String(), strconv.Itoa(*port)))
			}
		}
	}
	return out
}

func handler(w http.ResponseWriter, r *http.Request) {
	path := r.URL.Path
	switch path {
	case "/ws":
		if outdated() && local(r) && r.Header.Get("Origin") != "" {
			http.Error(w, "update required", 426)
			return
		}
		// our own window may be pointed at a nearby computer; everyone else always gets this computer's relay
		// (browsers always send an Origin, so one without it is a program, such as the other computer's copy)
		if local(r) && r.Header.Get("Origin") != "" {
			if !sameOrigin(r) {
				http.Error(w, "forbidden", 403)
				return
			}
			if isAnywhere() {
				proxy(w, r, "ws"+strings.TrimPrefix(site, "http")+"/ws", time.Minute)
				return
			}
			if t := getTarget(); t != "" {
				proxy(w, r, "ws://"+t+"/ws", 6*time.Second)
				return
			}
		}
		relay(w, r)
		return
	case "/config":
		if local(r) && isAnywhere() {
			c := siteConfig()
			ice, _ := c["ice"].([]any)
			c["ice"] = append(ice, mediaRelays()...)
			answer(w, c)
			return
		}
		c := map[string]any{"ice": []any{}, "turn": "ready", "max": maxViewers, "app": true, "nearby": true}
		if a := addresses(); local(r) && len(a) > 0 {
			c["base"] = "http://" + a[0]
		}
		if local(r) {
			c["ice"] = mediaRelays()
		}
		answer(w, c)
		return
	}
	if !local(r) {
		http.NotFound(w, r)
		return
	}
	switch path {
	case "/app/info":
		checkIfStale()
		host, _ := os.Hostname()
		answer(w, map[string]any{"name": host, "addresses": addresses(), "key": appKey, "helper": code,
			"version": version, "built": built, "anywhere": isAnywhere(), "update": updateState()})
	case "/app/update":
		if r.Method != "POST" || !sameOrigin(r) || r.URL.Query().Get("key") != appKey {
			http.Error(w, "forbidden", 403)
			return
		}
		go checkForUpdate()
		answer(w, updateState())
	case "/app/mode":
		if r.Method != "POST" || !sameOrigin(r) || r.URL.Query().Get("key") != appKey {
			http.Error(w, "forbidden", 403)
			return
		}
		targetMu.Lock()
		anywhere = r.URL.Query().Get("to") == "anywhere"
		targetMu.Unlock()
		answer(w, map[string]bool{"anywhere": isAnywhere()})
	case "/app/peers":
		answer(w, discover(1200*time.Millisecond))
	case "/app/target":
		if r.Method != "POST" || !sameOrigin(r) || r.URL.Query().Get("key") != appKey {
			http.Error(w, "forbidden", 403)
			return
		}
		t := strings.TrimSpace(r.URL.Query().Get("to"))
		if t != "" {
			if !strings.Contains(t, ":") {
				t += ":" + strconv.Itoa(*port)
			}
			h, _, err := net.SplitHostPort(t)
			ip := net.ParseIP(h)
			if err != nil || ip == nil || !(ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast()) {
				http.Error(w, "not a nearby address", 400)
				return
			}
		}
		targetMu.Lock()
		target = t
		targetMu.Unlock()
		answer(w, map[string]string{"to": t})
	default:
		if outdated() && (path == "/share" || path == "/view" || path == "/files") {
			http.Redirect(w, r, "/app", http.StatusFound)
			return
		}
		if path == "/" {
			http.Redirect(w, r, "/app", http.StatusFound)
			return
		}
		p, ok := pages[path]
		if !ok {
			http.NotFound(w, r)
			return
		}
		data, err := web.ReadFile("web/" + p[0])
		if err != nil {
			http.NotFound(w, r)
			return
		}
		h := w.Header()
		h.Set("Content-Type", p[1]+"; charset=utf-8")
		h.Set("Referrer-Policy", "no-referrer")
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("Content-Security-Policy", "frame-ancestors 'none'")
		h.Set("Cache-Control", "no-cache")
		w.Write(data)
	}
}

func main() {
	flag.Parse()
	home := fmt.Sprintf("http://localhost:%d/app", *port)
	l, err := net.Listen("tcp4", ":"+strconv.Itoa(*port))
	if err != nil { // already running: just show the window again
		fmt.Println("MirrorLink is already running.")
		if !*noWindow {
			openWindow(home)
		}
		return
	}
	// the window speaks to "localhost", which some computers try over IPv6 first
	if l6, err := net.Listen("tcp6", "[::1]:"+strconv.Itoa(*port)); err == nil {
		go http.Serve(l6, http.HandlerFunc(handler))
	}
	go announce()
	go watchForUpdates()
	go func() {
		if err := serveHelper(); err != nil {
			fmt.Println("Mouse and keyboard control is unavailable (another MirrorLink control app may be open):", err)
		}
	}()
	startSystem()
	fmt.Println("MirrorLink Offline is running. Close this window to stop all sharing and control.")
	fmt.Println("Emergency stop: Ctrl+Alt+Shift+Q")
	for _, a := range addresses() {
		fmt.Println("  Address for phones:", a)
	}
	if !*noWindow {
		// closing the app's window closes the app
		go func() {
			start := time.Now()
			if openWindow(home) && time.Since(start) > 5*time.Second {
				os.Exit(0)
			}
		}()
	}
	fmt.Println(http.Serve(l, http.HandlerFunc(handler)))
}
