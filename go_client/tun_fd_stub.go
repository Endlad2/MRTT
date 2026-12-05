//go:build !linux && !android

package main

import (
	"errors"
	"os"
)

// recvTunFD заглушка для Windows/macOS: передача файлового дескриптора через
// SCM_RIGHTS реализована только для Linux/Android (см. tun_fd.go). На
// остальных платформах TUN принадлежит родительскому приложению, поэтому
// используется -mode packet, а не -tun-fd-sock.
func recvTunFD(string) (*os.File, error) {
	return nil, errors.New("приём TUN fd через unix-сокет поддерживается только на Linux/Android — используйте -mode packet")
}
