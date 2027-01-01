package main

// the control helper (what helper/agent.py does), built in: it moves the mouse and types when the sharing page says so

import (
	"crypto/subtle"
	"encoding/json"
	"net"
	"net/http"
	"strconv"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

type input struct {
	T    string  `json:"t"`
	X    float64 `json:"x"`
	Y    float64 `json:"y"`
	DX   float64 `json:"dx"`
	DY   float64 `json:"dy"`
	B    string  `json:"b"`
	K    string  `json:"k"`
	V    string  `json:"v"`
	Code string  `json:"code"`
}

var (
	inputMu sync.Mutex
	wrong   int
)

func serveHelper() error {
	l, err := net.Listen("tcp4", "127.0.0.1:"+strconv.Itoa(*helperPort))
	if err != nil {
		return err
	}
	up := websocket.Upgrader{CheckOrigin: sameOrigin} // only our own sharing page
	return http.Serve(l, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		c, err := up.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer c.Close()
		c.SetReadLimit(8192)
		var first input
		c.SetReadDeadline(time.Now().Add(10 * time.Second))
		if c.ReadJSON(&first) != nil {
			return
		}
		inputMu.Lock()
		ok := !outdated() && wrong < 5 && subtle.ConstantTimeCompare([]byte(first.Code), []byte(code)) == 1
		if !ok {
			wrong++
		}
		inputMu.Unlock()
		if !ok {
			c.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(4001, "wrong code"), time.Now().Add(time.Second))
			return
		}
		c.SetReadDeadline(time.Time{})
		var write sync.Mutex
		c.WriteJSON(map[string]string{"t": "ok"})
		done := make(chan struct{})
		defer close(done)
		defer release()
		go func() { // tell the page where the pointer really is
			var lx, ly float64 = -1, -1
			for {
				select {
				case <-done:
					return
				case <-time.After(time.Second / 30):
				}
				if x, y, ok := pointer(); ok && (x != lx || y != ly) {
					lx, ly = x, y
					write.Lock()
					err := c.WriteJSON(map[string]any{"t": "pos", "x": x, "y": y})
					write.Unlock()
					if err != nil {
						return
					}
				}
			}
		}()
		for {
			_, raw, err := c.ReadMessage()
			if err != nil {
				return
			}
			var m input
			if json.Unmarshal(raw, &m) == nil {
				inputMu.Lock()
				apply(m)
				inputMu.Unlock()
			}
		}
	}))
}

func clamp(v, lo, hi float64) float64 {
	if !(v > lo) { // also catches not-a-number
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}
