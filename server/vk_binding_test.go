package main

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestVKBindingUsesAuthenticatedCalls(t *testing.T) {
	dir := t.TempDir()
	if err := os.Chmod(dir, 0700); err != nil {
		t.Fatal(err)
	}
	key := filepath.Join(dir, "key")
	if err := os.WriteFile(key, []byte(base64.StdEncoding.EncodeToString(make([]byte, 32))), 0600); err != nil {
		t.Fatal(err)
	}
	store, err := openMAXAccountStore(dir, key)
	if err != nil {
		t.Fatal(err)
	}
	if err := store.importAccount("vk-owner", strings.NewReader(
		`{"transport":"vk","token":"owner-vk-token","device_id":"owner-device"}`,
	)); err != nil {
		t.Fatal(err)
	}
	var starts atomic.Int32
	fake := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.ParseForm()
		if r.URL.Path == "/token" {
			if r.Form.Get("access_token") != "owner-vk-token" {
				t.Error("wrong VK account")
				w.WriteHeader(http.StatusBadRequest)
				return
			}
			io.WriteString(w, `{"response":{"token":"signed-vk-call-token"}}`)
			return
		}
		switch r.Form.Get("method") {
		case "auth.anonymLogin":
			var data map[string]any
			if json.Unmarshal([]byte(r.Form.Get("session_data")), &data) != nil ||
				data["auth_token"] != "signed-vk-call-token" || data["device_id"] != "owner-device" {
				t.Error("missing authorized VK account context")
			}
			io.WriteString(w, `{"session_key":"vk-call-session"}`)
		case "vchat.startConversation":
			starts.Add(1)
			io.WriteString(w, `{"id":"0e99a16f-d56b-403e-ad5e-a5387514bc58"}`)
		case "vchat.getConversationParams":
			if r.Form.Get("conversationId") != "0e99a16f-d56b-403e-ad5e-a5387514bc58" ||
				r.Form.Get("session_key") != "vk-call-session" {
				t.Error("incorrect VK Calls context")
			}
			io.WriteString(w, `{"turn_server":{"url":"turn:relay.example.test:3478","username":"vk-relay","password":"temporary"}}`)
		default:
			w.WriteHeader(http.StatusBadRequest)
		}
	}))
	defer fake.Close()
	p := newAccountBindingProvider(store)
	p.vkAPI, p.calls = fake.URL+"/token", fake.URL+"/calls"
	grant := bindingGrant{"vk", "vk-owner", "vpn.example.test:56000", time.Now().Add(time.Hour).Unix()}
	for range 2 {
		lease, err := p.lease(context.Background(), grant)
		if err != nil || lease.Username != "vk-relay" || !validBindingLease(lease, grant) {
			t.Fatalf("VK lease failed: %v", err)
		}
	}
	if starts.Load() != 1 {
		t.Fatalf("VK started %d conversations, want one", starts.Load())
	}
	grant.Provider = "max"
	if _, err := p.lease(context.Background(), grant); err == nil {
		t.Fatal("MAX accepted a VK account")
	}
	for _, invalid := range []string{"http://ok.ru/fb.do", "https://ok.ru.example.test/fb.do", "https://ok.ru@else.test/fb.do"} {
		if _, err := verifiedVKCallsEndpoint(invalid); err == nil {
			t.Fatal("accepted invalid VK Calls address")
		}
	}
}
