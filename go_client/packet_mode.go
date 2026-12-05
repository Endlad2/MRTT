// SPDX-License-Identifier: GPL-3.0-only
package main

import (
	"fmt"
	"strings"
)

// In -mode packet the client does not open a TUN: the parent application owns
// it and exchanges raw IPv4/IPv6 packets with the client as UDP datagrams on
// -listen, one IP packet per datagram, through the plain NewDispatcher path.
//
// The server still assigns the address, so packet mode requests the raw config
// exactly like rawtun (TurnParams.RawMode) and receives RAWCONF over configCh.
// When it arrives, the human banner is printed as usual plus this single
// machine-readable line, which is the parent's only way to learn the assigned
// address, resolvers and MTU:
//
//	MRTT_RAWCONF|<ip>|<dns-csv>|<mtu>
func formatRawConfLine(ip, dnsCSV, mtu string) string {
	return fmt.Sprintf("MRTT_RAWCONF|%s|%s|%s", ip, dnsCSV, mtu)
}

// rawConf is the server-assigned raw-IP configuration, as sent in the
// "RAWCONF:ip|dns|mtu[|routing]" frame from server/raw.go.
type rawConf struct {
	IP      string
	DNSCSV  string
	MTU     string
	Routing string
}

// parseRawConf splits a RAWCONF frame. ok is false for anything the client
// cannot act on, so callers can log the original frame unchanged.
func parseRawConf(frame string) (rawConf, bool) {
	if !strings.HasPrefix(frame, "RAWCONF:") {
		return rawConf{}, false
	}
	parts := strings.Split(strings.TrimPrefix(frame, "RAWCONF:"), "|")
	if len(parts) != 3 && len(parts) != 4 {
		return rawConf{}, false
	}
	conf := rawConf{IP: parts[0], DNSCSV: parts[1], MTU: parts[2]}
	if len(parts) == 4 {
		conf.Routing = parts[3]
	}
	return conf, true
}
