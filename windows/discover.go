package main

// finding other computers that run MirrorLink on the same Wi-Fi or hotspot

import (
	"net"
	"os"
	"strconv"
	"strings"
	"time"
)

const discoveryPort = 47801

type found struct {
	Name    string `json:"name"`
	Address string `json:"address"`
}

var myID = random(6)

func announce() {
	c, err := net.ListenUDP("udp4", &net.UDPAddr{Port: discoveryPort})
	if err != nil {
		return
	}
	name, _ := os.Hostname()
	buf := make([]byte, 64)
	for {
		n, from, err := c.ReadFromUDP(buf)
		if err != nil {
			return
		}
		if msg := string(buf[:n]); strings.HasPrefix(msg, "MLQ1 ") && msg[5:] != myID && (from.IP.IsPrivate() || from.IP.IsLinkLocalUnicast()) {
			c.WriteToUDP([]byte("MLA1 "+strconv.Itoa(*port)+" "+name), from)
		}
	}
}

// the "everyone" address of every network this computer is on
func broadcasts() []net.IP {
	out := []net.IP{net.IPv4bcast}
	ifs, _ := net.Interfaces()
	for _, i := range ifs {
		if i.Flags&net.FlagUp == 0 || i.Flags&net.FlagBroadcast == 0 {
			continue
		}
		as, _ := i.Addrs()
		for _, a := range as {
			if n, ok := a.(*net.IPNet); ok && n.IP.To4() != nil && n.IP.IsPrivate() {
				ip, mask := n.IP.To4(), n.Mask[len(n.Mask)-4:]
				b := make(net.IP, 4)
				for k := range b {
					b[k] = ip[k] | ^mask[k]
				}
				out = append(out, b)
			}
		}
	}
	return out
}

func discover(wait time.Duration) []found {
	out := []found{}
	c, err := net.ListenUDP("udp4", &net.UDPAddr{})
	if err != nil {
		return out
	}
	defer c.Close()
	for _, b := range broadcasts() {
		c.WriteToUDP([]byte("MLQ1 "+myID), &net.UDPAddr{IP: b, Port: discoveryPort})
	}
	c.SetReadDeadline(time.Now().Add(wait))
	seen := map[string]bool{}
	buf := make([]byte, 300)
	for len(out) < 30 {
		n, from, err := c.ReadFromUDP(buf)
		if err != nil {
			break
		}
		parts := strings.SplitN(string(buf[:n]), " ", 3)
		if len(parts) != 3 || parts[0] != "MLA1" || seen[parts[2]] {
			continue
		}
		p, err := strconv.Atoi(parts[1])
		if err != nil || p < 1 || p > 65535 {
			continue
		}
		seen[parts[2]] = true
		out = append(out, found{parts[2], net.JoinHostPort(from.IP.String(), parts[1])})
	}
	return out
}
