// SPDX-License-Identifier: GPL-3.0-only
//go:build !linux && !windows

package main

import "net"

// allowFragmentation is a no-op here.
//
// On these platforms the socket already fragments oversized UDP datagrams
// instead of refusing them, so there is nothing to turn off. The function
// exists so the TURN dial path is the same everywhere — see mtu_linux.go for
// what it prevents.
func allowFragmentation(conn *net.UDPConn) error {
	_ = conn
	return nil
}
