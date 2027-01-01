//go:build ignore

// signs releases: "sign.go public KEYFILE" prints the public key, "sign.go sign KEYFILE TEXT" signs it
package main

import (
	"crypto/ed25519"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

func main() {
	file := os.Args[2]
	raw, err := os.ReadFile(file)
	if os.IsNotExist(err) {
		seed := make([]byte, ed25519.SeedSize)
		rand.Read(seed)
		raw = []byte(hex.EncodeToString(seed))
		os.MkdirAll(filepath.Dir(file), 0o700)
		err = os.WriteFile(file, raw, 0o600)
		fmt.Fprintln(os.Stderr, "made a new update key:", file)
	}
	if err != nil {
		panic(err)
	}
	seed, err := hex.DecodeString(strings.TrimSpace(string(raw)))
	if err != nil || len(seed) != ed25519.SeedSize {
		panic("bad key file")
	}
	key := ed25519.NewKeyFromSeed(seed)
	if os.Args[1] == "public" {
		fmt.Print(hex.EncodeToString(key.Public().(ed25519.PublicKey)))
	} else {
		fmt.Print(hex.EncodeToString(ed25519.Sign(key, []byte(os.Args[3]))))
	}
}
