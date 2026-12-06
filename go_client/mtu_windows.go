// SPDX-License-Identifier: GPL-3.0-only
//go:build windows

package main

import (
	"net"
	"syscall"
)

// allowFragmentation turns off path-MTU discovery for this socket, so an
// oversized datagram is fragmented instead of refused — see mtu_linux.go for
// why the tunnel needs it. On Windows the same knob is IP_DONTFRAGMENT, and
// setting it to 0 clears the "don't fragment" bit.
func allowFragmentation(conn *net.UDPConn) error {
	raw, err := conn.SyscallConn()
	if err != nil {
		return err
	}
	const (
		ipDontFragment = 14   // IP_DONTFRAGMENT
		off            = 0
	)
	var setErr error
	if err := raw.Control(func(fd uintptr) {
		setErr = syscall.SetsockoptInt(syscall.Handle(fd), syscall.IPPROTO_IP, ipDontFragment, off)
	}); err != nil {
		return err
	}
	return setErr
}
