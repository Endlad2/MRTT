// SPDX-License-Identifier: GPL-3.0-only
//go:build linux

package main

import (
	"net"
	"syscall"

	"golang.org/x/sys/unix"
)

// allowFragmentation turns off path-MTU discovery for this socket, so the
// kernel fragments an oversized datagram instead of refusing it.
//
// ⚠️ This is what makes the tunnel work on a link narrower than 1500. The
// client wraps every TUN packet in RTP + AEAD (+80 bytes) and sends it as ONE
// datagram, so a full-size packet of a 1300-MTU tunnel is ~1386 bytes on the
// wire. With PMTU discovery left on (the default for UDP), the kernel tracks
// the path MTU and returns EMSGSIZE — "write: message too long" — for anything
// above it, and the writer goroutine dies: the tunnel is up, the workers read
// "ready", and the uplink stops entirely.
//
// Fragmentation costs a little efficiency on a narrow link and nothing at all
// on a wide one, where the datagram never needs splitting. A tunnel that
// carries traffic beats an optimal one that carries none.
func allowFragmentation(conn *net.UDPConn) error {
	raw, err := conn.SyscallConn()
	if err != nil {
		return err
	}
	var setErr error
	if err := raw.Control(func(fd uintptr) {
		setErr = unix.SetsockoptInt(int(fd), unix.IPPROTO_IP, unix.IP_MTU_DISCOVER, unix.IP_PMTUDISC_DONT)
	}); err != nil {
		return err
	}
	return setErr
}

var _ = syscall.IPPROTO_IP
