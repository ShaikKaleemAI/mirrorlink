package main

// A small video relay (TURN) inside the program, for this computer's own window.
//
// The picture is sent by the browser engine, which Windows Firewall does not let other devices contact,
// least of all on a phone hotspot (a "public" network to Windows). MirrorLink itself is allowed through
// by the installer, so the window can also offer a path that runs through MirrorLink.
// Only programs on this computer can open such a path. A direct connection is still preferred.

import (
	"bytes"
	"crypto/hmac"
	"crypto/md5"
	"crypto/sha1"
	"encoding/binary"
	"errors"
	"net"
	"strconv"
	"sync"
	"time"
)

const (
	mediaPort        = 47802
	firstPath        = 47810
	lastPath         = 47999
	cookie    uint32 = 0x2112A442
)

var (
	mediaMu sync.Mutex
	media   = map[string]*net.UDPConn{} // one listener for each network address of this computer
)

// the ICE servers to hand to our own window: one for every local network it is on
func mediaRelays() []any {
	mediaMu.Lock()
	defer mediaMu.Unlock()
	out := []any{}
	for _, a := range addresses() {
		host, _, _ := net.SplitHostPort(a)
		if media[host] == nil {
			c, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.ParseIP(host), Port: mediaPort})
			if err != nil {
				continue
			}
			media[host] = c
			go serveMedia(c, net.ParseIP(host).To4())
		}
		out = append(out, map[string]any{"urls": "turn:" + host + ":" + strconv.Itoa(mediaPort) + "?transport=udp",
			"username": "app", "credential": "app"})
		if len(out) == 4 {
			break
		}
	}
	return out
}

// The browser engine insists on a signed conversation. The password is no secret: what keeps others out
// is that only programs on this computer are served.
var mediaKey = md5.Sum([]byte("app:mirrorlink:app"))

func signed(msg []byte) []byte {
	binary.BigEndian.PutUint16(msg[2:], uint16(len(msg)-20+24))
	h := hmac.New(sha1.New, mediaKey[:])
	h.Write(msg)
	return append(append(msg, 0, 8, 0, 20), h.Sum(nil)...)
}

// is this one of our own addresses?
func thisComputer(ip net.IP) bool {
	if ip.IsLoopback() {
		return true
	}
	as, _ := net.InterfaceAddrs()
	for _, a := range as {
		if n, ok := a.(*net.IPNet); ok && n.IP.Equal(ip) {
			return true
		}
	}
	return false
}

type path struct {
	sock     *net.UDPConn // what the other device talks to
	mu       sync.Mutex
	byNumber map[uint16]*net.UDPAddr // channels the window has set up
	byPeer   map[string]uint16
	expires  time.Time
}

type attr struct {
	kind  uint16
	value []byte
}

func stun(kind uint16, id []byte, attrs ...attr) []byte {
	var body bytes.Buffer
	for _, a := range attrs {
		binary.Write(&body, binary.BigEndian, [2]uint16{a.kind, uint16(len(a.value))})
		body.Write(a.value)
		body.Write(make([]byte, (4-len(a.value)%4)%4))
	}
	out := make([]byte, 20, 20+body.Len())
	binary.BigEndian.PutUint16(out, kind)
	binary.BigEndian.PutUint16(out[2:], uint16(body.Len()))
	binary.BigEndian.PutUint32(out[4:], cookie)
	copy(out[8:], id)
	return append(out, body.Bytes()...)
}

// STUN's way of writing an IPv4 address
func xorAddr(ip net.IP, port int) []byte {
	v := make([]byte, 8)
	v[1] = 1
	binary.BigEndian.PutUint16(v[2:], uint16(port)^uint16(cookie>>16))
	binary.BigEndian.PutUint32(v[4:], binary.BigEndian.Uint32(ip.To4())^cookie)
	return v
}

func readAddr(v []byte) *net.UDPAddr {
	if len(v) != 8 || v[1] != 1 {
		return nil
	}
	ip := make(net.IP, 4)
	binary.BigEndian.PutUint32(ip, binary.BigEndian.Uint32(v[4:])^cookie)
	return &net.UDPAddr{IP: ip, Port: int(binary.BigEndian.Uint16(v[2:]) ^ uint16(cookie>>16))}
}

func attributes(b []byte) map[uint16][]byte {
	out := map[uint16][]byte{}
	for len(b) >= 4 {
		kind, n := binary.BigEndian.Uint16(b), int(binary.BigEndian.Uint16(b[2:]))
		if 4+n > len(b) {
			break
		}
		if _, seen := out[kind]; !seen {
			out[kind] = b[4 : 4+n]
		}
		next := 4 + (n+3)&^3
		if next > len(b) {
			break
		}
		b = b[next:]
	}
	return out
}

func newPath(ip net.IP) *path {
	for port := firstPath; port <= lastPath; port++ {
		if s, err := net.ListenUDP("udp4", &net.UDPAddr{IP: ip, Port: port}); err == nil {
			return &path{sock: s, byNumber: map[uint16]*net.UDPAddr{}, byPeer: map[string]uint16{}, expires: time.Now().Add(10 * time.Minute)}
		}
	}
	return nil
}

// what arrives from the other device goes back to the window
func (p *path) back(server *net.UDPConn, window *net.UDPAddr, closed func()) {
	defer closed()
	defer p.sock.Close()
	buf := make([]byte, 65536)
	for {
		p.sock.SetReadDeadline(time.Now().Add(30 * time.Second))
		n, from, err := p.sock.ReadFromUDP(buf)
		p.mu.Lock()
		old := time.Now().After(p.expires)
		number, bound := uint16(0), false
		if err == nil {
			number, bound = p.byPeer[from.String()]
		}
		p.mu.Unlock()
		if old {
			return
		}
		if err != nil {
			if e, ok := err.(net.Error); ok && e.Timeout() {
				continue
			}
			// Windows reports an unreachable peer as a read error; only a closed socket ends the path
			if errors.Is(err, net.ErrClosed) {
				return
			}
			continue
		}
		if bound {
			out := make([]byte, 4+n)
			binary.BigEndian.PutUint16(out, number)
			binary.BigEndian.PutUint16(out[2:], uint16(n))
			copy(out[4:], buf[:n])
			server.WriteToUDP(out, window)
		} else {
			server.WriteToUDP(stun(0x0017, []byte("mirrorlink00"), attr{0x0012, xorAddr(from.IP, from.Port)}, attr{0x0013, buf[:n]}), window)
		}
	}
}

func serveMedia(c *net.UDPConn, ip net.IP) {
	var mu sync.Mutex
	paths := map[string]*path{}
	buf := make([]byte, 65536)
	for {
		n, from, err := c.ReadFromUDP(buf)
		if err != nil {
			if errors.Is(err, net.ErrClosed) {
				return
			}
			continue
		}
		if n < 4 || !thisComputer(from.IP) {
			continue
		}
		who := from.String()
		mu.Lock()
		p := paths[who]
		mu.Unlock()

		if first := binary.BigEndian.Uint16(buf); first >= 0x4000 && first <= 0x7fff { // channel data
			size := int(binary.BigEndian.Uint16(buf[2:]))
			if p == nil || 4+size > n {
				continue
			}
			p.mu.Lock()
			to := p.byNumber[first]
			p.mu.Unlock()
			if to != nil {
				p.sock.WriteToUDP(buf[4:4+size], to)
			}
			continue
		}
		if n < 20 || binary.BigEndian.Uint32(buf[4:]) != cookie {
			continue
		}
		kind, id := binary.BigEndian.Uint16(buf), append([]byte{}, buf[8:20]...)
		a := attributes(buf[20:n])
		reply := func(attrs ...attr) { c.WriteToUDP(signed(stun(kind|0x0100, id, attrs...)), from) }
		if kind != 0x0001 && kind != 0x0016 && a[0x0008] == nil { // not signed yet: say how to
			c.WriteToUDP(stun(kind|0x0110, id, attr{0x0009, append([]byte{0, 0, 4, 1}, "Unauthorized"...)},
				attr{0x0014, []byte("mirrorlink")}, attr{0x0015, []byte("mirrorlink")}), from)
			continue
		}
		lifetime := func(seconds uint32) attr {
			v := make([]byte, 4)
			binary.BigEndian.PutUint32(v, seconds)
			return attr{0x000D, v}
		}
		switch {
		case kind == 0x0001: // binding
			reply(attr{0x0020, xorAddr(from.IP, from.Port)})
		case kind == 0x0003: // open a path
			if p == nil {
				if p = newPath(ip); p == nil {
					continue
				}
				mu.Lock()
				paths[who] = p
				mu.Unlock()
				go p.back(c, from, func() {
					mu.Lock()
					if paths[who] == p {
						delete(paths, who)
					}
					mu.Unlock()
				})
			}
			reply(attr{0x0016, xorAddr(ip, p.sock.LocalAddr().(*net.UDPAddr).Port)}, lifetime(600), attr{0x0020, xorAddr(from.IP, from.Port)})
		case p == nil:
		case kind == 0x0004: // keep it open, or close it
			if v := a[0x000D]; len(v) == 4 && binary.BigEndian.Uint32(v) == 0 {
				p.sock.Close()
				mu.Lock()
				delete(paths, who)
				mu.Unlock()
				reply(lifetime(0))
				continue
			}
			p.mu.Lock()
			p.expires = time.Now().Add(10 * time.Minute)
			p.mu.Unlock()
			reply(lifetime(600))
		case kind == 0x0008: // permission: nothing to record, the window itself checks who it talks to
			reply()
		case kind == 0x0009: // channel
			to, num := readAddr(a[0x0012]), a[0x000C]
			if to == nil || len(num) != 4 {
				continue
			}
			number := binary.BigEndian.Uint16(num)
			p.mu.Lock()
			p.byNumber[number], p.byPeer[to.String()] = to, number
			p.mu.Unlock()
			reply()
		case kind == 0x0016: // send
			if to := readAddr(a[0x0012]); to != nil {
				p.sock.WriteToUDP(a[0x0013], to)
			}
		}
	}
}
