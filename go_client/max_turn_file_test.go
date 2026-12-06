// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"os"
	"path/filepath"
	"reflect"
	"strconv"
	"strings"
	"testing"
	"time"
)

func TestParseMaxTurnFile(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	valid := func(expires int64, urls, user, pass string, ok bool) string {
		return `{"ok":` + boolText(ok) + `,"group_id":"-123","conversation_id":"c1",` +
			`"username":"` + user + `","password":"` + pass + `",` +
			`"urls":[` + urls + `],"stun":[],"expires_at":` + strconv.FormatInt(expires, 10) + `}`
	}
	turnURLs := `"turn:1.2.3.4:3478?transport=udp","turns:5.6.7.8:443"`

	tests := []struct {
		name      string
		raw       string
		wantUser  string
		wantURLs  []string
		wantError string
	}{
		{
			name:     "valid file accepted",
			raw:      valid(now.Unix()+600, turnURLs, "user1", "pass1", true),
			wantUser: "user1",
			wantURLs: []string{"1.2.3.4:3478", "5.6.7.8:443"},
		},
		{
			name:     "valid file without ok field",
			raw:      `{"username":"u","password":"p","urls":["turn:1.1.1.1:3478"],"expires_at":` + strconv.FormatInt(now.Unix()+600, 10) + `}`,
			wantUser: "u",
			wantURLs: []string{"1.1.1.1:3478"},
		},
		{
			name:     "stun urls are filtered out",
			raw:      valid(now.Unix()+600, `"stun:9.9.9.9:3478","turn:1.2.3.4:3478"`, "u", "p", true),
			wantUser: "u",
			wantURLs: []string{"1.2.3.4:3478"},
		},
		{
			name:      "expired file rejected",
			raw:       valid(now.Unix()-10, turnURLs, "u", "p", true),
			wantError: "срок истёк",
		},
		{
			name:      "file expiring inside the safety window rejected",
			raw:       valid(now.Unix()+4, turnURLs, "u", "p", true),
			wantError: "срок истёк",
		},
		{
			name:      "missing expires_at rejected",
			raw:       `{"ok":true,"username":"u","password":"p","urls":["turn:1.1.1.1:3478"]}`,
			wantError: "срок истёк",
		},
		{
			name:      "ok=false rejected",
			raw:       valid(now.Unix()+600, turnURLs, "u", "p", false),
			wantError: "ok=false",
		},
		{
			name:      "malformed json rejected",
			raw:       `{"ok":true,"username":`,
			wantError: "некорректный JSON",
		},
		{
			name:      "empty username rejected",
			raw:       valid(now.Unix()+600, turnURLs, "", "p", true),
			wantError: "username/password",
		},
		{
			name:      "empty password rejected",
			raw:       valid(now.Unix()+600, turnURLs, "u", "  ", true),
			wantError: "username/password",
		},
		{
			name:      "no urls rejected",
			raw:       valid(now.Unix()+600, ``, "u", "p", true),
			wantError: "нет turn",
		},
		{
			name:      "only stun urls rejected",
			raw:       valid(now.Unix()+600, `"stun:9.9.9.9:3478"`, "u", "p", true),
			wantError: "нет turn",
		},
	}

	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			payload, err := parseMaxTurnFile([]byte(tt.raw), now)
			if tt.wantError != "" {
				if err == nil {
					t.Fatalf("expected error containing %q, got payload %+v", tt.wantError, payload)
				}
				if !strings.Contains(err.Error(), tt.wantError) {
					t.Fatalf("error %q does not contain %q", err, tt.wantError)
				}
				return
			}
			if err != nil {
				t.Fatalf("unexpected error: %v", err)
			}
			if payload.User != tt.wantUser {
				t.Fatalf("user = %q, want %q", payload.User, tt.wantUser)
			}
			got := turnURLsToAddresses(payload.URLs)
			if !reflect.DeepEqual(got, tt.wantURLs) {
				t.Fatalf("urls = %v, want %v", got, tt.wantURLs)
			}
		})
	}
}

func TestLoadMaxTurnFileMissingFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "max-turn.json")
	if _, err := loadMaxTurnFile(path); err == nil {
		t.Fatal("expected an error for a missing file")
	} else if !strings.Contains(err.Error(), "чтение") {
		t.Fatalf("unexpected error: %v", err)
	}
}

func TestFilterTurnURLs(t *testing.T) {
	tests := []struct {
		name string
		in   []string
		want []string
	}{
		{
			name: "keeps turn and turns only",
			in: []string{
				"turn:1.2.3.4:3478",
				"  TURNS:example.com:443?transport=tcp ",
				"stun:9.9.9.9:3478",
				"",
				"turn:",
				"https://example.com",
			},
			want: []string{"turn:1.2.3.4:3478", "TURNS:example.com:443?transport=tcp"},
		},
		{name: "empty list", in: nil, want: nil},
		{name: "stun only", in: []string{"stun:1.1.1.1:3478"}, want: nil},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := filterTurnURLs(tt.in); !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("filterTurnURLs(%v) = %v, want %v", tt.in, got, tt.want)
			}
		})
	}
}

func TestRefreshInjectedCredsFromMaxTurnFile(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, maxTurnFileName)
	raw := `{"ok":true,"username":"maxuser","password":"maxpass",` +
		`"urls":["turn:1.2.3.4:3478"],"expires_at":` + strconv.FormatInt(time.Now().Add(time.Hour).Unix(), 10) + `}`
	if err := os.WriteFile(path, []byte(raw), 0o600); err != nil {
		t.Fatal(err)
	}

	oldMax, oldVk := getMaxTurnFilePath(), getVkCredsFilePath()
	defer func() { setMaxTurnFilePath(oldMax); setVkCredsFilePath(oldVk) }()
	setMaxTurnFilePath(path)
	setVkCredsFilePath("")
	invalidateInjectedTurnCreds(personalMaxLink)
	invalidateInjectedTurnCreds(personalMaxLink + "#2")

	if !ensureInjectedCreds(personalMaxLink) {
		t.Fatal("max-turn.json was not injected for personal-max")
	}
	user, pass, urls, ok := getInjectedTurnCreds(personalMaxLink)
	if !ok || user != "maxuser" || pass != "maxpass" || !reflect.DeepEqual(urls, []string{"1.2.3.4:3478"}) {
		t.Fatalf("injected creds = %q/%q/%v ok=%v", user, pass, urls, ok)
	}

	// Per-group links are served from the same file.
	if !ensureInjectedCreds(personalMaxLink + "#2") {
		t.Fatal("max-turn.json was not injected for a per-group personal-max link")
	}
	if u, _, _, ok := getInjectedTurnCreds(personalMaxLink + "#2"); !ok || u != "maxuser" {
		t.Fatalf("per-group injected creds = %q ok=%v", u, ok)
	}

	// An unrelated VK link must not pick up the MAX credentials.
	if ensureInjectedCreds("somevkhash") {
		t.Fatal("max-turn.json leaked credentials to a non-MAX link")
	}
}

func TestRefreshInjectedCredsFromVkCredsFile(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "vk-creds.json")
	write := func(pass string) {
		raw := `{"hashes":{"abc":{"u":"vkuser","p":"` + pass + `","urls":["turn:1.2.3.4:3478"]}}}`
		if err := os.WriteFile(path, []byte(raw), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	write("first")

	oldMax, oldVk := getMaxTurnFilePath(), getVkCredsFilePath()
	defer func() { setMaxTurnFilePath(oldMax); setVkCredsFilePath(oldVk) }()
	setMaxTurnFilePath("")
	setVkCredsFilePath(path)
	invalidateInjectedTurnCreds("abc")

	if !ensureInjectedCreds("abc") {
		t.Fatal("vk-creds-file was not read on demand")
	}
	if _, pass, _, ok := getInjectedTurnCreds("abc"); !ok || pass != "first" {
		t.Fatalf("creds = %q ok=%v, want first", pass, ok)
	}

	// The parent rewrites the file: the next refresh must pick up the new secret.
	invalidateInjectedTurnCreds("abc")
	write("second")
	if !ensureInjectedCreds("abc") {
		t.Fatal("rewritten vk-creds-file was not re-read")
	}
	if _, pass, _, ok := getInjectedTurnCreds("abc"); !ok || pass != "second" {
		t.Fatalf("creds = %q ok=%v, want second", pass, ok)
	}
}

func TestResolveMaxTurnPath(t *testing.T) {
	tests := []struct {
		name string
		flag string
		env  string
		want string
	}{
		{name: "flag wins", flag: "/tmp/flag.json", env: "/tmp/env.json", want: "/tmp/flag.json"},
		{name: "env fallback", flag: "", env: "/tmp/env.json", want: "/tmp/env.json"},
		{name: "flag trimmed", flag: "  /tmp/flag.json  ", env: "", want: "/tmp/flag.json"},
		{name: "env trimmed", flag: "   ", env: "  /tmp/env.json ", want: "/tmp/env.json"},
		{name: "neither", flag: "", env: "", want: ""},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			t.Setenv("MRTT_MAX_TURN_FILE", tt.env)
			if got := resolveMaxTurnPath(tt.flag); got != tt.want {
				t.Fatalf("resolveMaxTurnPath(%q) with env %q = %q, want %q", tt.flag, tt.env, got, tt.want)
			}
		})
	}
}

func boolText(v bool) string {
	if v {
		return "true"
	}
	return "false"
}

// The Android bridge writes max-turn.json tens of seconds after the client
// starts, so the client has to wait for it instead of dying on a fresh start.
func TestAwaitInjectedCredsPicksUpAFileWrittenLater(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "max-turn.json")
	t.Setenv("MRTT_MAX_TURN_FILE", path)
	setMaxTurnFilePath(path)
	t.Cleanup(func() { setMaxTurnFilePath("") })

	now := time.Now()
	body := `{"ok":true,"group_id":"-123","conversation_id":"c1",` +
		`"username":"u1","password":"p1","urls":["turn:1.2.3.4:3478"],"stun":[],` +
		`"expires_at":` + strconv.FormatInt(now.Unix()+600, 10) + `}`
	go func() {
		time.Sleep(700 * time.Millisecond)
		_ = os.WriteFile(path, []byte(body), 0o600)
	}()

	if !awaitInjectedCreds(personalMaxLink, 10*time.Second) {
		t.Fatal("awaitInjectedCreds gave up while the file was on its way")
	}
}

func TestAwaitInjectedCredsGivesUpWithAReason(t *testing.T) {
	// The previous test injected credentials into the in-memory store, and
	// ensureInjectedCreds rightly prefers those over any file.
	injectedCredsMu.Lock()
	injectedCredsByLink = make(map[string]injectedTurnCreds)
	injectedCredsMu.Unlock()

	dir := t.TempDir()
	path := filepath.Join(dir, "absent.json")
	t.Setenv("MRTT_MAX_TURN_FILE", path)
	setMaxTurnFilePath(path)
	t.Cleanup(func() { setMaxTurnFilePath("") })

	started := time.Now()
	if awaitInjectedCreds(personalMaxLink, 300*time.Millisecond) {
		t.Fatal("awaitInjectedCreds accepted a file that does not exist")
	}
	if elapsed := time.Since(started); elapsed < 300*time.Millisecond {
		t.Fatalf("gave up after %s, expected to use the whole timeout", elapsed)
	}
}
