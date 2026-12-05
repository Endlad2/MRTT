//go:build linux || android

package main

// rawTunInProcess reports whether this platform can own a TUN device inside the
// client process. Only Linux (and therefore Android) can: the rawtun mode hands
// a TUN file descriptor over a unix socket, which the other platforms do not
// have. Everywhere else the parent application owns the TUN and talks to the
// client in -mode packet.
func rawTunInProcess() bool { return true }
