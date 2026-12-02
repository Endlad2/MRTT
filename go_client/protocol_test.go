package main

import (
	"fmt"
	"net"
	"strings"
	"testing"
)

func TestRequestConfigReassemblesDatagramsOutOfOrder(t *testing.T) {
	local, peer := net.Pipe()
	defer local.Close()
	defer peer.Close()
	body := "[Interface]\n" + strings.Repeat("x", 1800)
	go func() {
		buf := make([]byte, 4096)
		if _, err := peer.Read(buf); err != nil {
			return
		}
		fmt.Fprintf(peer, "WGCONF2|2|3|%s", body[1600:])
		fmt.Fprintf(peer, "WGCONF2|0|3|%s", body[:800])
		fmt.Fprintf(peer, "WGCONF2|0|3|%s", body[:800])
		fmt.Fprintf(peer, "WGCONF2|1|3|%s", body[800:1600])
	}()
	got, err := RequestConfig(local, "9000", "test-device", "test-password")
	if err != nil || got != body {
		t.Fatalf("configuration reassembly failed: %v", err)
	}
}
