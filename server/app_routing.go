package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"errors"
	"regexp"
)

type appRouting struct {
	Mode            string   `json:"apps_mode,omitempty"`
	Packages        []string `json:"packages,omitempty"`
	DomainsMode     string   `json:"domains_mode,omitempty"`
	Domains         []string `json:"domains,omitempty"`
	IPsMode         string   `json:"ips_mode,omitempty"`
	IPs             []string `json:"ips,omitempty"`
	TemplateDomains bool     `json:"template_domains,omitempty"`
}

var androidPackagePattern = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$`)

func appRoutingOptions(raw json.RawMessage, inherited *appRouting) (*appRouting, error) {
	raw = bytes.TrimSpace(raw)
	if len(raw) == 0 || bytes.Equal(raw, []byte("null")) {
		return inherited, nil
	}
	var rule appRouting
	if err := json.Unmarshal(raw, &rule); err != nil {
		return nil, errors.New("неверный объект app_routing")
	}
	if len(rule.Domains) != 0 || len(rule.IPs) != 0 || rule.TemplateDomains ||
		(rule.DomainsMode != "" && rule.DomainsMode != "direct") || (rule.IPsMode != "" && rule.IPsMode != "direct") {
		return nil, errors.New("app_routing: маршруты доменов и IP пока не поддерживаются")
	}
	switch rule.Mode {
	case "", "all":
		return nil, nil
	case "except", "only":
		if len(rule.Packages) == 0 {
			if rule.Mode == "except" {
				return nil, nil
			}
			return nil, errors.New("app_routing: пустой список в режиме only")
		}
	default:
		return nil, errors.New("app_routing: неизвестный режим приложений")
	}
	for _, name := range rule.Packages {
		if len(name) > 255 || !androidPackagePattern.MatchString(name) {
			return nil, errors.New("app_routing: неверное имя пакета Android")
		}
	}
	// GETCONF has to fit in one application datagram even at the configured DTLS MTU.
	if len(rule.wireComment()) > 490 {
		return nil, errors.New("app_routing: список приложений слишком велик для одного пакета")
	}
	return &rule, nil
}

func (a *appRouting) wireComment() string {
	if a == nil {
		return ""
	}
	body, _ := json.Marshal(a)
	return "\n# MRTT-APP-ROUTING " + base64.RawStdEncoding.EncodeToString(body)
}
