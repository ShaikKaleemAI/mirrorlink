package main

// Old versions do not run: when the website has a newer one, this copy shows only the update screen,
// downloads the installer, checks the release signature and starts it.

import (
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"time"
)

// set when the program is built
var build, version, built, site, updateKey = "0", "dev", "", "", ""

var update struct {
	sync.Mutex
	latest  int
	busy    bool
	message string
	note    string    // the answer to "is there anything newer?"
	checked time.Time // when we last asked
}

func current() int { n, _ := strconv.Atoi(build); return n }

// remembered, so that going offline does not bring the old version back
func requiredFile() string {
	dir, err := os.UserConfigDir()
	if err != nil {
		dir = os.TempDir()
	}
	return filepath.Join(dir, "MirrorLink", "latest")
}

func outdated() bool {
	update.Lock()
	defer update.Unlock()
	return current() > 0 && update.latest > current()
}

func updateState() map[string]any {
	required := outdated()
	update.Lock()
	defer update.Unlock()
	return map[string]any{"required": required, "busy": update.busy, "message": update.message, "note": update.note}
}

func setNote(note string) {
	update.Lock()
	update.note = note
	update.Unlock()
}

// called while the window is open, so a new release is noticed within minutes and not only at the next start
func checkIfStale() {
	update.Lock()
	stale := site != "" && !update.busy && update.latest <= current() && time.Since(update.checked) > 2*time.Minute
	update.Unlock()
	if stale {
		go checkForUpdate()
	}
}

func setUpdate(busy bool, message string) {
	update.Lock()
	update.busy, update.message = busy, message
	update.Unlock()
	fmt.Println(message)
}

func fetch(url string, limit int64) ([]byte, error) {
	client := http.Client{Timeout: 3 * time.Minute}
	r, err := client.Get(url)
	if err != nil {
		return nil, err
	}
	defer r.Body.Close()
	if r.StatusCode != 200 {
		return nil, errors.New(r.Status)
	}
	return io.ReadAll(io.LimitReader(r.Body, limit))
}

func checkForUpdate() {
	update.Lock()
	if update.busy {
		update.Unlock()
		return
	}
	update.busy, update.checked, update.note = true, time.Now(), "Checking…"
	update.Unlock()
	defer func() { update.Lock(); update.busy = false; update.Unlock() }()

	var release struct {
		Windows struct {
			Code      int    `json:"code"`
			SHA256    string `json:"sha256"`
			Signature string `json:"signature"`
		} `json:"windows"`
	}
	data, err := fetch(site+"/version.json", 1<<16)
	if err != nil || json.Unmarshal(data, &release) != nil {
		setNote("Could not check for updates. Connect to the internet.")
		if outdated() {
			setUpdate(true, "A new version is out. Connect to the internet, then choose Update now.")
		}
		return
	}
	w := release.Windows
	// only a release signed with our key counts, whatever the website says
	key, _ := hex.DecodeString(updateKey)
	sig, _ := hex.DecodeString(w.Signature)
	if w.Code <= current() || len(key) != ed25519.PublicKeySize ||
		!ed25519.Verify(key, []byte(fmt.Sprintf("mirrorlink-windows:%d:%s", w.Code, w.SHA256)), sig) {
		setNote("You have the latest version.")
		return
	}
	setNote("")
	update.Lock()
	update.latest = w.Code
	update.Unlock()
	os.MkdirAll(filepath.Dir(requiredFile()), 0o700)
	os.WriteFile(requiredFile(), []byte(strconv.Itoa(w.Code)), 0o600)
	setUpdate(true, "Downloading the new version…")
	setup, err := fetch(site+"/MirrorLink-Setup.exe", 200<<20)
	sum := sha256.Sum256(setup)
	if err != nil || hex.EncodeToString(sum[:]) != w.SHA256 {
		setUpdate(true, "The update could not be downloaded. Check the internet and choose Update now.")
		return
	}
	dir, err := os.MkdirTemp("", "mirrorlink-update")
	path := filepath.Join(dir, "MirrorLink-Setup.exe")
	if err == nil {
		err = os.WriteFile(path, setup, 0o700)
	}
	if err == nil {
		setUpdate(true, "Installing. Choose Yes when Windows asks.")
		err = install(path)
	}
	if err != nil {
		setUpdate(true, "Windows did not run the update. Choose Update now, then Yes.")
	}
}

func watchForUpdates() {
	if raw, err := os.ReadFile(requiredFile()); err == nil {
		n, _ := strconv.Atoi(string(raw))
		update.Lock()
		update.latest = n
		update.message = "A new version is out. Connect to the internet, then choose Update now."
		update.Unlock()
	}
	if site == "" {
		return
	}
	for {
		checkForUpdate()
		// after a refused or failed update, do not ask Windows again every few minutes
		if outdated() {
			time.Sleep(30 * time.Minute)
		} else {
			time.Sleep(5 * time.Minute)
		}
	}
}
