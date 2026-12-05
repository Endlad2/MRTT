// SPDX-License-Identifier: GPL-3.0-only
package main

import "testing"

// TestFormatRawConfLine pins the one machine-readable line a parent app parses
// in -mode packet: MRTT_RAWCONF|<ip>|<dns-csv>|<mtu>.
func TestFormatRawConfLine(t *testing.T) {
	tests := []struct {
		name string
		ip   string
		dns  string
		mtu  string
		want string
	}{
		{
			name: "ipv4 with two resolvers",
			ip:   "10.8.0.2",
			dns:  "1.1.1.1,8.8.8.8",
			mtu:  "1400",
			want: "MRTT_RAWCONF|10.8.0.2|1.1.1.1,8.8.8.8|1400",
		},
		{
			name: "ipv6",
			ip:   "fd00::2",
			dns:  "fd00::1",
			mtu:  "1280",
			want: "MRTT_RAWCONF|fd00::2|fd00::1|1280",
		},
		{
			name: "empty dns keeps the field",
			ip:   "10.8.0.2",
			dns:  "",
			mtu:  "1400",
			want: "MRTT_RAWCONF|10.8.0.2||1400",
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := formatRawConfLine(tt.ip, tt.dns, tt.mtu); got != tt.want {
				t.Fatalf("formatRawConfLine = %q, want %q", got, tt.want)
			}
		})
	}
}

// TestRawTunAvailabilityMatchesPlatform documents the platform contract: only
// Linux/Android can own a TUN in-process, everything else must use packet mode.
func TestRawTunAvailabilityMatchesPlatform(t *testing.T) {
	if !rawTunInProcess() {
		t.Skip("not a Linux/Android build")
	}
}

func TestParseRawConf(t *testing.T) {
	tests := []struct {
		name  string
		frame string
		want  rawConf
		ok    bool
	}{
		{
			name:  "ip dns mtu",
			frame: "RAWCONF:10.8.0.2|1.1.1.1,8.8.8.8|1400",
			want:  rawConf{IP: "10.8.0.2", DNSCSV: "1.1.1.1,8.8.8.8", MTU: "1400"},
			ok:    true,
		},
		{
			name:  "with routing rule",
			frame: "RAWCONF:10.8.0.2|1.1.1.1|1400|app-routing2",
			want:  rawConf{IP: "10.8.0.2", DNSCSV: "1.1.1.1", MTU: "1400", Routing: "app-routing2"},
			ok:    true,
		},
		{name: "not a rawconf", frame: "WGCONF2|0|1|x", ok: false},
		{name: "too few fields", frame: "RAWCONF:10.8.0.2|1.1.1.1", ok: false},
		{name: "too many fields", frame: "RAWCONF:a|b|c|d|e", ok: false},
		{name: "empty", frame: "", ok: false},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got, ok := parseRawConf(tt.frame)
			if ok != tt.ok {
				t.Fatalf("ok = %v, want %v", ok, tt.ok)
			}
			if ok && got != tt.want {
				t.Fatalf("got %+v, want %+v", got, tt.want)
			}
		})
	}
}
