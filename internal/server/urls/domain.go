// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package urls

import (
	"encoding/json"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"

	"codeberg.org/readeck/readeck/configs"
)

type siteDomainSettings struct {
	PublicBaseURL string `json:"public_base_url"`
}

var (
	domainMu     sync.RWMutex
	domainLoaded bool
	publicBase   string
)

func domainSettingsPath() string {
	return filepath.Join(configs.Config.Main.DataDirectory, "site_settings.json")
}

func ensureDomainLoaded() {
	domainMu.RLock()
	if domainLoaded {
		domainMu.RUnlock()
		return
	}
	domainMu.RUnlock()

	domainMu.Lock()
	defer domainMu.Unlock()
	if domainLoaded {
		return
	}
	data, err := os.ReadFile(domainSettingsPath())
	if err == nil {
		var s siteDomainSettings
		if json.Unmarshal(data, &s) == nil {
			publicBase = normalizeBaseURL(s.PublicBaseURL)
		}
	}
	domainLoaded = true
}

func normalizeBaseURL(raw string) string {
	s := strings.TrimSpace(raw)
	if s == "" {
		return ""
	}
	if !strings.HasPrefix(s, "http://") && !strings.HasPrefix(s, "https://") {
		s = "https://" + s
	}
	u, err := url.Parse(s)
	if err != nil || u.Host == "" {
		return ""
	}
	return strings.TrimRight(u.Scheme+"://"+u.Host, "/")
}

// PublicBaseURL returns the configured custom public domain (e.g. "https://myreadeck.example.com:15351"),
// or empty string when following the incoming request host.
func PublicBaseURL() string {
	ensureDomainLoaded()
	domainMu.RLock()
	defer domainMu.RUnlock()
	return publicBase
}

// SetPublicBaseURL validates, persists, and hot-applies the public base URL used for direct links.
func SetPublicBaseURL(raw string) (string, error) {
	norm := normalizeBaseURL(raw)
	if strings.TrimSpace(raw) != "" && norm == "" {
		return "", os.ErrInvalid
	}
	p := domainSettingsPath()
	if err := os.MkdirAll(filepath.Dir(p), 0o750); err != nil {
		return "", err
	}
	data, err := json.MarshalIndent(siteDomainSettings{PublicBaseURL: norm}, "", "  ")
	if err != nil {
		return "", err
	}
	if err := os.WriteFile(p, data, 0o600); err != nil {
		return "", err
	}
	domainMu.Lock()
	publicBase = norm
	domainLoaded = true
	domainMu.Unlock()
	return norm, nil
}
