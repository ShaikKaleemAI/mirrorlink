//go:build !windows

// used only for testing on other systems: input is written to the log instead of being performed

package main

import (
	"encoding/json"
	"fmt"
)

func apply(m input)                     { b, _ := json.Marshal(m); fmt.Println("INPUT", string(b)) }
func release()                          {}
func pointer() (float64, float64, bool) { return 0.5, 0.5, true }
func startSystem()                      {}
func install(path string) error          { fmt.Println("INSTALL", path); return nil }
func openWindow(url string) bool     { fmt.Println("OPEN", url); return false }
