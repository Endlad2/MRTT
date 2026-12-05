//go:build windows

package main

// setReuseAddr is intentionally a no-op on Windows. UDP sockets have no
// TIME_WAIT there, so a restarted client can rebind immediately anyway, while
// SO_REUSEADDR on Windows would instead let a second process silently steal
// the port from the client that is already running.
func setReuseAddr(uintptr) error { return nil }
