//go:build !linux && !android

package main

// rawTunInProcess reports whether this platform can own a TUN device inside the
// client process. Windows and macOS cannot: the rawtun mode requires passing a
// TUN file descriptor over a unix socket, so those platforms must use
// -mode packet and let the parent application own the TUN.
func rawTunInProcess() bool { return false }
