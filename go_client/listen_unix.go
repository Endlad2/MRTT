//go:build !windows

package main

import "syscall"

// setReuseAddr allows a restarted client to rebind the same UDP port even if
// the previous socket is still in the kernel's TIME_WAIT/late-close state.
func setReuseAddr(fd uintptr) error {
	return syscall.SetsockoptInt(int(fd), syscall.SOL_SOCKET, syscall.SO_REUSEADDR, 1)
}
