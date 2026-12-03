package main

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"time"

	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
	"github.com/klauspost/compress/zstd"
	"github.com/pierrec/lz4/v4"
	"github.com/vmihailenco/msgpack/v5"
)

const (
	maxWebOrigin  = "https://web.max.ru"
	maxWebSocket  = "wss://api.oneme.ru/websocket"
	maxAppAddress = "api.oneme.ru:443"
	maxFrameLimit = 4 << 20
	maxDecoded    = 8 << 20
)

const maxDesktopAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36"

var maxWebAgent = map[string]string{
	"deviceType": "WEB", "pushDeviceType": "WEBPUSH", "locale": "ru", "deviceLocale": "ru",
	"osVersion": "Windows", "deviceName": "Chrome", "headerUserAgent": maxDesktopAgent,
	"appVersion": "26.10.3", "screen": "1920x1080 1.0x", "timezone": "Europe/Moscow",
}

var maxWebMirrors =[]string{"wss://ws-api.oneme.ru/websocket", "wss://ws-api.max.ru/websocket"}

var errMAXLogin = errors.New("MAX: session refused; reconnect the account")
var errMAXSocket = errors.New("MAX websocket unavailable")
var errMAXInit = errors.New("MAX INIT failed")
var errMAXSession = errors.New("MAX LOGIN failed")
var errMAXCallToken = errors.New("MAX call token missing")

type maxAuthTransport struct {
	webURL  string
	http    *http.Client
	dialApp func(context.Context) (net.Conn, error)
}

func dialMAXApp(ctx context.Context) (net.Conn, error) {
	dialer := tls.Dialer{Config: &tls.Config{MinVersion: tls.VersionTLS12}}
	return dialer.DialContext(ctx, "tcp", maxAppAddress)
}

type maxWSMessage struct {
	Version int            `json:"ver"`
	Command int            `json:"cmd"`
	Seq     uint16         `json:"seq"`
	Opcode  uint16         `json:"opcode"`
	Payload map[string]any `json:"payload"`
}

// The provider binds the session to its original device; the account supplies
// the same device ID and client metadata on each exchange.
func (t maxAuthTransport) callToken(ctx context.Context, account maxAccount, rotate func(string) error) (string, error) {
	hello := map[string]any{"deviceId": account.DeviceID, "userAgent": account.UserAgent}
	if account.Transport == "web" {
		// MAX refuses INIT with the phone WebView profile (ru-RU, Android screen);
		// the session is bound to deviceId only, so send the desktop web profile.
		hello["userAgent"] = maxWebAgent
	}
	login := map[string]any{
		"token": account.Token, "interactive": true, "chatsCount": 0,
		"chatsSync": 0, "contactsSync": 0, "presenceSync": 0, "draftsSync": 0,
	}
	var exchange func(uint16, map[string]any) (map[string]any, error)
	switch account.Transport {
	case "web":
		options := &websocket.DialOptions{
			HTTPClient: t.http,
			HTTPHeader: http.Header{"Origin": []string{maxWebOrigin}},
		}
		options.HTTPHeader.Set("User-Agent", maxDesktopAgent)
		urls := []string{t.webURL}
		if t.webURL == maxWebSocket {
			urls = append(urls, maxWebMirrors...)
		}
		var conn *websocket.Conn
		var err error
		for _, address := range urls {
			dialContext, cancel := context.WithTimeout(ctx, 6*time.Second)
			conn, _, err = websocket.Dial(dialContext, address, options)
			cancel()
			if err == nil {
				break
			}
		}
		if err != nil {
			return "", fmt.Errorf("%w: %w", errMAXSocket, err)
		}
		defer conn.CloseNow()
		conn.SetReadLimit(maxDecoded)
		var seq uint16
		exchange = func(op uint16, body map[string]any) (map[string]any, error) {
			seq++
			err := wsjson.Write(ctx, conn, maxWSMessage{11, 0, seq, op, body})
			if err != nil {
				return nil, err
			}
			for i := 0; i < 64; i++ {
				_, raw, err := conn.Read(ctx)
				if err != nil {
					return nil, err
				}
				// Pushes and frames of other shapes are skipped, not fatal; answers match by opcode.
				var response struct {
					Command int64           `json:"cmd"`
					Opcode  int64           `json:"opcode"`
					Payload json.RawMessage `json:"payload"`
				}
				if json.Unmarshal(raw, &response) != nil || response.Opcode != int64(op) {
					continue
				}
				switch response.Command {
				case 1:
					payload := map[string]any{}
					_ = json.Unmarshal(response.Payload, &payload)
					return payload, nil
				case 3:
					var refusal struct {
						Error string `json:"error"`
					}
					_ = json.Unmarshal(response.Payload, &refusal)
					if op == 6 || (refusal.Error != "" && !strings.HasPrefix(refusal.Error, "login.")) {
						return nil, fmt.Errorf("MAX refused opcode %d: %s", op, refusal.Error)
					}
					return nil, errMAXLogin
				}
			}
			return nil, errors.New("MAX: expected web response did not arrive")
		}
	case "app":
		conn, err := t.dialApp(ctx)
		if err != nil {
			return "", fmt.Errorf("%w: %w", errMAXSocket, err)
		}
		defer conn.Close()
		stop := context.AfterFunc(ctx, func() { conn.Close() })
		defer stop()
		if deadline, ok := ctx.Deadline(); ok {
			if err := conn.SetDeadline(deadline); err != nil {
				return "", err
			}
		}
		hello["clientSessionId"] = time.Now().UnixMilli()
		session := &maxAppSession{conn: conn}
		exchange = session.exchange
	default:
		return "", errors.New("MAX: unknown account transport")
	}
	if _, err := exchange(6, hello); err != nil {
		return "", fmt.Errorf("%w: %w", errMAXInit, err)
	}
	response, err := exchange(19, login)
	if err != nil {
		return "", fmt.Errorf("%w: %w", errMAXSession, err)
	}
	tokenAttrs, _ := response["tokenAttrs"].(map[string]any)
	attrs, _ := tokenAttrs["LOGIN"].(map[string]any)
	next, _ := attrs["token"].(string)
	if next == "" {
		next, _ = response["token"].(string)
	}
	if next != "" && next != account.Token {
		if err := rotate(next); err != nil {
			return "", fmt.Errorf("MAX: save rotated account session: %w", err)
		}
	}
	if account.Transport == "app" {
		if _, err := exchange(8, map[string]any{}); err != nil {
			return "", fmt.Errorf("%w: %w", errMAXSession, err)
		}
	}
	response, err = exchange(158, map[string]any{})
	if err != nil {
		return "", fmt.Errorf("%w: %w", errMAXCallToken, err)
	}
	token, _ := response["token"].(string)
	if len(token) == 0 || len(token) > 8192 || token == account.Token || token == next {
		return "", errMAXCallToken
	}
	return token, nil
}

type maxAppSession struct {
	conn net.Conn
	seq  uint16
}

func (s *maxAppSession) exchange(op uint16, request map[string]any) (map[string]any, error) {
	body, err := msgpack.Marshal(request)
	if err != nil {
		return nil, err
	}
	s.seq++
	frame := make([]byte, 10, 10+len(body))
	frame[0] = 10
	binary.BigEndian.PutUint16(frame[2:4], s.seq)
	binary.BigEndian.PutUint16(frame[4:6], op)
	binary.BigEndian.PutUint32(frame[6:10], uint32(len(body)))
	frame = append(frame, body...)
	if _, err := io.Copy(s.conn, bytes.NewReader(frame)); err != nil {
		return nil, err
	}
	for i := 0; i < 32; i++ {
		var header [10]byte
		if _, err := io.ReadFull(s.conn, header[:]); err != nil {
			return nil, err
		}
		length := binary.BigEndian.Uint32(header[6:10]) & 0xFFFFFF
		if header[0] != 10 || length > maxFrameLimit {
			return nil, errors.New("MAX: invalid application frame")
		}
		body := make([]byte, length)
		if _, err := io.ReadFull(s.conn, body); err != nil {
			return nil, err
		}
		if binary.BigEndian.Uint16(header[4:6]) != op || binary.BigEndian.Uint16(header[2:4]) != s.seq {
			continue
		}
		switch header[1] {
		case 1:
			return decodeMAXAppBody(header[6], body)
		case 3:
			return nil, errMAXLogin
		}
	}
	return nil, errors.New("MAX: expected application response did not arrive")
}

func decodeMAXAppBody(flag byte, data []byte) (map[string]any, error) {
	if len(data) == 0 {
		return map[string]any{}, nil
	}
	switch flag {
	case 0:
	case 0xff:
		decoder, err := zstd.NewReader(nil, zstd.WithDecoderConcurrency(1), zstd.WithDecoderMaxMemory(maxDecoded))
		if err != nil {
			return nil, err
		}
		defer decoder.Close()
		data, err = decoder.DecodeAll(data, nil)
		if err != nil {
			return nil, err
		}
	default:
		output := make([]byte, maxDecoded)
		for _, offset := range []int{0, 4, 2} {
			if len(data) <= offset {
				continue
			}
			n, err := lz4.UncompressBlock(data[offset:], output)
			if err == nil && n > 0 {
				var payload map[string]any
				if msgpack.Unmarshal(output[:n], &payload) == nil {
					return payload, nil
				}
			}
		}
		return nil, errors.New("MAX: cannot decode application LZ4 response")
	}
	var payload map[string]any
	if err := msgpack.Unmarshal(data, &payload); err != nil {
		return nil, errors.New("MAX: invalid application response body")
	}
	return payload, nil
}
