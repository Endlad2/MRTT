// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"os"
	"strings"
	"sync"
	"time"
)

// maxTurnFileName is the file LaLune stages next to the client. It is written by
// the parent application (which owns the MAX account session) and re-read by the
// client whenever the injected TURN credentials are missing or expired, so the
// parent can refresh them by simply rewriting the file — no stdin bridge needed.
const maxTurnFileName = "max-turn.json"

// personalMaxLink is the synthetic link the client uses for the MAX session.
const personalMaxLink = "personal-max"

// maxTurnFile mirrors the JSON LaLune writes:
//
//	{"ok":true,"group_id":"-123","conversation_id":"...","username":"...",
//	 "password":"...","urls":["turn:..."],"stun":[],"expires_at":<unix-seconds>}
type maxTurnFile struct {
	Ok *bool `json:"ok"`
	// GroupID/ConversationID are informational only and may be either strings
	// or numbers, so they are kept raw to stay tolerant of the parent's format.
	GroupID        json.RawMessage `json:"group_id"`
	ConversationID json.RawMessage `json:"conversation_id"`
	Username       string          `json:"username"`
	Password       string          `json:"password"`
	URLs           []string        `json:"urls"`
	Stun           []string        `json:"stun"`
	ExpiresAt      int64           `json:"expires_at"`
}

var (
	credsPathsMu   sync.RWMutex
	maxTurnPath    string
	vkCredsPath    string
	maxTurnMinLife = 5 * time.Second
)

// resolveMaxTurnPath prefers the flag and falls back to MRTT_MAX_TURN_FILE.
func resolveMaxTurnPath(flagValue string) string {
	if path := strings.TrimSpace(flagValue); path != "" {
		return path
	}
	return strings.TrimSpace(os.Getenv("MRTT_MAX_TURN_FILE"))
}

// setMaxTurnFilePath remembers -max-turn-file / MRTT_MAX_TURN_FILE.
func setMaxTurnFilePath(path string) {
	credsPathsMu.Lock()
	maxTurnPath = strings.TrimSpace(path)
	credsPathsMu.Unlock()
}

// setVkCredsFilePath remembers -vk-creds-file so it can be re-read on demand.
func setVkCredsFilePath(path string) {
	credsPathsMu.Lock()
	vkCredsPath = strings.TrimSpace(path)
	credsPathsMu.Unlock()
}

func getMaxTurnFilePath() string {
	credsPathsMu.RLock()
	defer credsPathsMu.RUnlock()
	return maxTurnPath
}

func getVkCredsFilePath() string {
	credsPathsMu.RLock()
	defer credsPathsMu.RUnlock()
	return vkCredsPath
}

// isPersonalMaxLink reports whether link belongs to the MAX session, including
// the per-group "personal-max#N" variants used to split workers.
func isPersonalMaxLink(link string) bool {
	link = strings.TrimSpace(link)
	return link == personalMaxLink || strings.HasPrefix(link, personalMaxLink+"#")
}

// filterTurnURLs keeps only turn:/turns: URLs; stun: and anything else the
// parent may put in the same list is dropped because TURN allocations cannot be
// made through a STUN-only server.
func filterTurnURLs(urls []string) []string {
	var kept []string
	for _, raw := range urls {
		url := strings.TrimSpace(raw)
		lower := strings.ToLower(url)
		var rest string
		switch {
		case strings.HasPrefix(lower, "turns:"):
			rest = url[len("turns:"):]
		case strings.HasPrefix(lower, "turn:"):
			rest = url[len("turn:"):]
		default:
			continue
		}
		if strings.TrimSpace(strings.Split(rest, "?")[0]) == "" {
			continue
		}
		kept = append(kept, url)
	}
	return kept
}

// parseMaxTurnFile validates one max-turn.json payload. now is explicit so the
// expiry rule is testable without sleeping.
func parseMaxTurnFile(raw []byte, now time.Time) (turnCredsPayload, error) {
	var file maxTurnFile
	if err := json.Unmarshal(raw, &file); err != nil {
		return turnCredsPayload{}, fmt.Errorf("max-turn: некорректный JSON: %w", err)
	}
	if file.Ok != nil && !*file.Ok {
		return turnCredsPayload{}, errors.New("max-turn: ok=false")
	}
	user := strings.TrimSpace(file.Username)
	pass := strings.TrimSpace(file.Password)
	if user == "" || pass == "" {
		return turnCredsPayload{}, errors.New("max-turn: пустые username/password")
	}
	if file.ExpiresAt <= now.Add(maxTurnMinLife).Unix() {
		return turnCredsPayload{}, fmt.Errorf("max-turn: срок истёк (expires_at=%d)", file.ExpiresAt)
	}
	urls := filterTurnURLs(file.URLs)
	if len(turnURLsToAddresses(urls)) == 0 {
		return turnCredsPayload{}, errors.New("max-turn: нет turn:/turns: URL")
	}
	return turnCredsPayload{User: user, Pass: pass, URLs: urls}, nil
}

// loadMaxTurnFile reads and validates path. Missing or malformed files are
// reported as errors; the caller falls back to the VK_AUTH_REQUIRED flow.
func loadMaxTurnFile(path string) (turnCredsPayload, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return turnCredsPayload{}, fmt.Errorf("max-turn: чтение %s: %w", path, err)
	}
	return parseMaxTurnFile(raw, time.Now())
}

// refreshInjectedCredsFromFiles re-reads the credential files the parent app
// controls and injects what it finds. It is called only when the in-memory
// credentials are missing or expired, so a parent that rewrites
// max-turn.json / the vk-creds file is picked up without restarting the client.
func refreshInjectedCredsFromFiles(link string) bool {
	link = strings.TrimSpace(link)

	if path := getMaxTurnFilePath(); path != "" && isPersonalMaxLink(link) {
		payload, err := loadMaxTurnFile(path)
		if err != nil {
			log.Printf("[MAX] %v — файл %s не принят, жду TURN от приложения", err, path)
		} else {
			injectTurnCreds(personalMaxLink, payload.User, payload.Pass, payload.URLs)
			if link != personalMaxLink {
				injectTurnCreds(link, payload.User, payload.Pass, payload.URLs)
			}
			log.Printf("[MAX] TURN перечитан из %s (urls=%d)", path, len(turnURLsToAddresses(payload.URLs)))
			return true
		}
	}

	if path := getVkCredsFilePath(); path != "" {
		if err := loadVkCredsFile(path); err != nil {
			log.Printf("[VK Auth] Перечитывание %s не удалось: %v", path, err)
		} else if _, _, _, ok := getInjectedTurnCreds(link); ok {
			log.Printf("[VK Auth] TURN перечитан из %s", path)
			return true
		}
	}

	_, _, _, ok := getInjectedTurnCreds(link)
	return ok
}

// ensureInjectedCreds is the startup/steady-state variant: use what is already
// in memory, otherwise try the files once before giving up.
func ensureInjectedCreds(link string) bool {
	if _, _, _, ok := getInjectedTurnCreds(link); ok {
		return true
	}
	return refreshInjectedCredsFromFiles(link)
}

// awaitInjectedCreds waits for the parent app to produce the MAX credentials.
//
// The credentials do not exist when the client starts: on Android a hidden
// WebView has to load web.max.ru, authenticate, open a call and read the ICE
// servers, which takes tens of seconds; on the desktop the helper does the
// same in a browser. Failing instantly ("MAX TURN credentials missing") meant
// the tunnel never came up on a fresh start — the one case personal MAX exists
// for. Polling here instead lets the client come up as soon as the file
// appears, and gives a clear reason if it never does.
func awaitInjectedCreds(link string, timeout time.Duration) bool {
	if ensureInjectedCreds(link) {
		return true
	}
	path := getMaxTurnFilePath()
	if path == "" {
		log.Printf("[MAX] путь к max-turn.json не задан — ждать нечего")
		return false
	}
	deadline := time.Now().Add(timeout)
	waiting := false
	for time.Now().Before(deadline) {
		if _, err := os.Stat(path); err == nil {
			if ensureInjectedCreds(link) {
				return true
			}
		} else if !waiting {
			waiting = true
			log.Printf("[MAX] жду TURN от приложения в %s (до %s)", path, timeout)
		}
		time.Sleep(500 * time.Millisecond)
	}
	log.Printf("[MAX] TURN так и не появился в %s за %s", path, timeout)
	return false
}
