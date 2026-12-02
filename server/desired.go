package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"strings"
	"unicode"

	"golang.zx2c4.com/wireguard/device"
)

type desiredFile struct {
	path string
	last *[sha256.Size]byte
}

func parseDesiredPasswords(data []byte) (map[string]*PasswordEntry, error) {
	type row struct {
		Password      string          `json:"password"`
		Name          string          `json:"name"`
		ExpiresAt     int64           `json:"expires_at"`
		VkHash        string          `json:"vk_hash"`
		IsDeactivated bool            `json:"is_deactivated"`
		Routing       json.RawMessage `json:"app_routing"`
	}
	var body struct {
		Passwords []row           `json:"passwords"`
		Routing   json.RawMessage `json:"app_routing"`
	}
	if err := json.Unmarshal(data, &body); err != nil || body.Passwords == nil {
		return nil, errors.New("ожидается JSON с массивом passwords")
	}
	hasRouting := func(value json.RawMessage) bool {
		value = bytes.TrimSpace(value)
		return len(value) != 0 && !bytes.Equal(value, []byte("null")) && !bytes.Equal(value, []byte("{}"))
	}
	if hasRouting(body.Routing) {
		return nil, errors.New("глобальный app_routing пока не поддерживается")
	}
	passwords := make(map[string]*PasswordEntry, len(body.Passwords))
	for i, row := range body.Passwords {
		if hasRouting(row.Routing) {
			return nil, fmt.Errorf("запись %d: app_routing пока не поддерживается", i+1)
		}
		if row.Password == "" || len(row.Password) > 256 || strings.TrimSpace(row.Password) != row.Password ||
			strings.ContainsRune(row.Password, '|') || strings.IndexFunc(row.Password, unicode.IsControl) != -1 ||
			row.ExpiresAt < 0 {
			return nil, fmt.Errorf("запись %d: неверный пароль или срок действия", i+1)
		}
		if _, exists := passwords[row.Password]; exists {
			return nil, fmt.Errorf("запись %d: повтор пароля", i+1)
		}
		passwords[row.Password] = &PasswordEntry{
			Label: row.Name, ExpiresAt: row.ExpiresAt, VkHash: row.VkHash, IsDeactivated: row.IsDeactivated,
		}
	}
	return passwords, nil
}

func (d *desiredFile) reload(wgDev *device.Device) error {
	const maxDesiredSize = 4 << 20
	file, err := os.Open(d.path)
	if err != nil {
		return err
	}
	defer file.Close()
	if info, err := file.Stat(); err != nil || !info.Mode().IsRegular() {
		return errors.New("нужен обычный файл --desired")
	}
	data, err := io.ReadAll(io.LimitReader(file, maxDesiredSize+1))
	if err != nil {
		return err
	}
	if len(data) > maxDesiredSize {
		return errors.New("файл --desired больше 4 МиБ")
	}
	sum := sha256.Sum256(data)
	if d.last != nil && sum == *d.last {
		return nil
	}
	passwords, err := parseDesiredPasswords(data)
	if err != nil {
		return err
	}

	dbMutex.Lock()
	defer dbMutex.Unlock()
	if _, exists := passwords[db.MainPassword]; exists {
		return errors.New("пароль владельца нельзя задавать через --desired")
	}
	next := *db
	next.Passwords = passwords
	next.Devices = make(map[string]*ClientDevice, len(db.Devices))
	for id, dev := range db.Devices {
		next.Devices[id] = dev
	}
	for password, old := range db.Passwords {
		if old == nil {
			continue
		}
		if desired := passwords[password]; desired != nil {
			updated := *old
			updated.Label = desired.Label
			updated.ExpiresAt = desired.ExpiresAt
			updated.VkHash = desired.VkHash
			updated.IsDeactivated = desired.IsDeactivated
			passwords[password] = &updated
			continue
		}
		for _, id := range entryDeviceIDs(old) {
			owner, consistent := deviceOwnerIDLocked(id)
			if consistent && owner == wrapKeyID(password) {
				delete(next.Devices, id)
			}
		}
	}
	if err := saveDatabase(&next); err != nil {
		return err
	}
	old := db
	db = &next
	if err := refreshWrapKeysFromDBLocked(); err != nil {
		return err
	}
	for password, previous := range old.Passwords {
		entry := passwords[password]
		if isPasswordExpired(entry) || entry.IsDeactivated {
			disconnectCredentialConnections(password)
			for _, id := range entryDeviceIDs(entry) {
				if owner, consistent := deviceOwnerIDLocked(id); consistent && owner == wrapKeyID(password) {
					removePeerFromWG(wgDev, db.Devices[id])
				}
			}
		} else if isPasswordExpired(previous) || previous.IsDeactivated {
			for _, id := range entryDeviceIDs(entry) {
				if owner, consistent := deviceOwnerIDLocked(id); consistent && owner == wrapKeyID(password) {
					upsertPeerInWG(wgDev, db.Devices[id])
				}
			}
		}
	}
	for id, dev := range old.Devices {
		if next.Devices[id] == nil {
			removePeerFromWG(wgDev, dev)
		}
	}
	d.last = &sum
	return nil
}
