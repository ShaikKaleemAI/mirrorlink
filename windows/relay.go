package main

// the same blind relay as server.js: it passes encrypted boxes between the two ends and stores nothing

import (
	"encoding/json"
	"net"
	"net/http"
	"regexp"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

const maxViewers = 6

type peer struct {
	c    *websocket.Conn
	mu   sync.Mutex
	once sync.Once
}

func (p *peer) send(v any) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.c.SetWriteDeadline(time.Now().Add(10 * time.Second))
	if p.c.WriteJSON(v) != nil {
		p.close()
	}
}
func (p *peer) close()          { p.once.Do(func() { p.c.Close() }) }
func (p *peer) bye(kind string) { p.send(map[string]any{"type": kind}); p.close() }

type room struct {
	host    *peer
	owner   string
	viewers map[string]*peer
	codes   []string
}

var (
	mu      sync.Mutex
	rooms   = map[string]*room{}
	codes   = map[string]json.RawMessage{}
	lookups = map[string]int{}
	isHex   = regexp.MustCompile(`^[a-f0-9]{32}$`).MatchString
	upgrade = websocket.Upgrader{CheckOrigin: func(*http.Request) bool { return true }} // the phone app sends no origin
)

func init() {
	go func() {
		for range time.Tick(time.Minute) {
			mu.Lock()
			lookups = map[string]int{}
			mu.Unlock()
		}
	}()
}

func forget(r *room) {
	for _, c := range r.codes {
		delete(codes, c)
	}
}

// keeps a connection alive and notices when the other end has gone
func keepAlive(c *websocket.Conn) func() {
	c.SetReadDeadline(time.Now().Add(50 * time.Second))
	c.SetPongHandler(func(string) error { return c.SetReadDeadline(time.Now().Add(50 * time.Second)) })
	stop := make(chan struct{})
	go func() {
		t := time.NewTicker(15 * time.Second)
		defer t.Stop()
		for {
			select {
			case <-stop:
				return
			case <-t.C:
				c.WriteControl(websocket.PingMessage, nil, time.Now().Add(5*time.Second))
			}
		}
	}()
	return func() { close(stop) }
}

type message struct {
	Type  string          `json:"type"`
	Room  string          `json:"room"`
	Owner string          `json:"owner"`
	ID    string          `json:"id"`
	Box   json.RawMessage `json:"box"`
}

func relay(w http.ResponseWriter, r *http.Request) {
	c, err := upgrade.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	c.SetReadLimit(128 * 1024)
	p := &peer{c: c}
	defer p.close()
	defer keepAlive(c)()
	ip, _, _ := net.SplitHostPort(r.RemoteAddr)
	var name, role, id string
	count, window := 0, time.Now()
	defer func() {
		mu.Lock()
		rm := rooms[name]
		var away []*peer
		var host *peer
		if rm != nil && role == "host" && rm.host == p {
			for _, v := range rm.viewers {
				away = append(away, v)
			}
			forget(rm)
			delete(rooms, name)
		}
		if rm != nil && role == "viewer" && rm.viewers[id] == p {
			delete(rm.viewers, id)
			host = rm.host
		}
		mu.Unlock()
		for _, v := range away {
			v.bye("away")
		}
		if host != nil {
			host.send(map[string]any{"type": "left", "id": id})
		}
	}()
	for {
		var m message
		_, raw, err := c.ReadMessage()
		if err != nil {
			return
		}
		c.SetReadDeadline(time.Now().Add(50 * time.Second))
		if time.Since(window) > time.Second {
			count, window = 0, time.Now()
		}
		if count++; count > 200 {
			return
		}
		if json.Unmarshal(raw, &m) != nil {
			continue
		}
		if role == "" {
			if m.Type == "lookup" {
				mu.Lock()
				lookups[ip]++
				n := lookups[ip]
				box, found := codes[m.ID]
				mu.Unlock()
				switch {
				case n > 30:
					p.bye("slow")
				case found:
					p.send(map[string]any{"type": "found", "box": box})
				default:
					p.send(map[string]any{"type": "unknown"})
				}
				return
			}
			if !isHex(m.Room) {
				return
			}
			if m.Type == "host" && isHex(m.Owner) {
				mu.Lock()
				old := rooms[m.Room]
				if old != nil && old.owner != m.Owner {
					mu.Unlock()
					return
				}
				var gone []*peer
				if old != nil {
					for _, v := range old.viewers {
						gone = append(gone, v)
					}
					forget(old)
				}
				role, name = "host", m.Room
				rooms[name] = &room{host: p, owner: m.Owner, viewers: map[string]*peer{}}
				mu.Unlock()
				if old != nil {
					for _, v := range gone {
						v.bye("away")
					}
					old.host.close()
				}
				p.send(map[string]any{"type": "ready"})
				continue
			}
			if m.Type == "join" {
				mu.Lock()
				rm := rooms[m.Room]
				if rm == nil || len(rm.viewers) >= maxViewers*2 {
					mu.Unlock()
					if rm == nil {
						p.bye("away")
					} else {
						p.bye("full")
					}
					return
				}
				role, name, id = "viewer", m.Room, random(8)
				rm.viewers[id] = p
				host := rm.host
				mu.Unlock()
				host.send(map[string]any{"type": "join", "id": id, "box": m.Box})
				continue
			}
			return
		}
		mu.Lock()
		rm := rooms[name]
		if rm == nil {
			mu.Unlock()
			continue
		}
		host, v := rm.host, rm.viewers[m.ID]
		if role == "host" && m.Type == "code" {
			if _, taken := codes[m.ID]; isHex(m.ID) && !taken && len(m.Box) > 0 && len(m.Box) <= 1000 {
				codes[m.ID] = m.Box
				rm.codes = append(rm.codes, m.ID)
				for len(rm.codes) > 2 {
					delete(codes, rm.codes[0])
					rm.codes = rm.codes[1:]
				}
			}
			mu.Unlock()
			continue
		}
		mu.Unlock()
		if role == "viewer" && m.Type == "signal" {
			host.send(map[string]any{"type": "signal", "id": id, "box": m.Box})
		}
		if role == "host" && v != nil {
			switch m.Type {
			case "signal":
				v.send(map[string]any{"type": "signal", "box": m.Box})
			case "close":
				v.close()
			case "unknown", "full":
				v.bye(m.Type)
			}
		}
	}
}

// passes our own window's connection on to the nearby computer
func proxy(w http.ResponseWriter, r *http.Request, to string) {
	d := websocket.Dialer{HandshakeTimeout: 6 * time.Second, Proxy: nil}
	far, _, err := d.Dial("ws://"+to+"/ws", nil)
	if err != nil {
		http.Error(w, "that computer cannot be reached", 502)
		return
	}
	near, err := upgrade.Upgrade(w, r, nil)
	if err != nil {
		far.Close()
		return
	}
	pump := func(from, into *websocket.Conn) {
		defer from.Close()
		defer into.Close()
		for {
			t, data, err := from.ReadMessage()
			if err != nil || into.WriteMessage(t, data) != nil {
				return
			}
		}
	}
	go pump(far, near)
	pump(near, far)
}
