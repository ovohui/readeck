// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package bookmarks

import (
	"crypto/rand"
	"encoding/json"
	"errors"
	"math/big"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"codeberg.org/readeck/readeck/configs"
)

const accessCodeAlphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

// ShareRecord represents one managed public share link (cloud-drive style).
type ShareRecord struct {
	Code        string     `json:"code"`
	BookmarkID  int        `json:"bookmark_id"`
	BookmarkUID string     `json:"bookmark_uid"`
	UserID      int        `json:"user_id"`
	Title       string     `json:"title"`
	URL         string     `json:"url"`
	WithNotes   bool       `json:"with_notes"`
	AccessCode  string     `json:"access_code,omitempty"`
	CreatedAt   time.Time  `json:"created_at"`
	ExpiresAt   *time.Time `json:"expires_at,omitempty"`
	Revoked     bool       `json:"revoked"`
	Views       int        `json:"views"`
}

// IsExpired reports whether the share link has passed its expiration time.
func (s *ShareRecord) IsExpired(now time.Time) bool {
	if s.ExpiresAt == nil {
		return false
	}
	return s.ExpiresAt.Before(now)
}

// Status returns a human-readable status token: "active", "expired", or "revoked".
func (s *ShareRecord) Status(now time.Time) string {
	if s.Revoked {
		return "revoked"
	}
	if s.IsExpired(now) {
		return "expired"
	}
	return "active"
}

// ShareManager persists ShareRecord entries in <data_dir>/shares.json with atomic writes.
type ShareManager struct {
	mu      sync.RWMutex
	loaded  bool
	records map[string]*ShareRecord
}

// Shares is the global share manager.
var Shares = &ShareManager{
	records: make(map[string]*ShareRecord),
}

func (m *ShareManager) filePath() string {
	return filepath.Join(configs.Config.Main.DataDirectory, "shares.json")
}

func (m *ShareManager) ensureLoadedLocked() error {
	if m.loaded {
		return nil
	}
	m.records = make(map[string]*ShareRecord)
	data, err := os.ReadFile(m.filePath())
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			m.loaded = true
			return nil
		}
		return err
	}
	var list []*ShareRecord
	if err := json.Unmarshal(data, &list); err != nil {
		m.loaded = true
		return nil
	}
	for _, item := range list {
		if item != nil && item.Code != "" {
			m.records[item.Code] = item
		}
	}
	m.loaded = true
	return nil
}

func (m *ShareManager) saveLocked() error {
	list := make([]*ShareRecord, 0, len(m.records))
	for _, item := range m.records {
		list = append(list, item)
	}
	sort.Slice(list, func(i, j int) bool {
		return list[i].CreatedAt.After(list[j].CreatedAt)
	})

	data, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return err
	}
	p := m.filePath()
	if err := os.MkdirAll(filepath.Dir(p), 0o750); err != nil {
		return err
	}
	tmp := p + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, p)
}

// RandomAccessCode generates a 4-character alphanumeric access code without confusing characters.
func RandomAccessCode() string {
	var b strings.Builder
	max := big.NewInt(int64(len(accessCodeAlphabet)))
	for i := 0; i < 4; i++ {
		n, err := rand.Int(rand.Reader, max)
		if err != nil {
			b.WriteByte(accessCodeAlphabet[i])
			continue
		}
		b.WriteByte(accessCodeAlphabet[n.Int64()])
	}
	return b.String()
}

// Save inserts or updates a share record.
func (m *ShareManager) Save(rec *ShareRecord) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := m.ensureLoadedLocked(); err != nil {
		return err
	}
	if rec.CreatedAt.IsZero() {
		rec.CreatedAt = time.Now().UTC()
	}
	cp := *rec
	m.records[rec.Code] = &cp
	return m.saveLocked()
}

// Get retrieves a copy of a share record by code.
func (m *ShareManager) Get(code string) (*ShareRecord, bool) {
	m.mu.RLock()
	if !m.loaded {
		m.mu.RUnlock()
		m.mu.Lock()
		_ = m.ensureLoadedLocked()
		m.mu.Unlock()
		m.mu.RLock()
	}
	defer m.mu.RUnlock()
	rec, ok := m.records[code]
	if !ok {
		return nil, false
	}
	cp := *rec
	return &cp, true
}

// ListByUser returns all share records belonging to userID, newest first.
func (m *ShareManager) ListByUser(userID int) ([]*ShareRecord, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := m.ensureLoadedLocked(); err != nil {
		return nil, err
	}
	res := make([]*ShareRecord, 0)
	for _, rec := range m.records {
		if rec.UserID == userID {
			cp := *rec
			res = append(res, &cp)
		}
	}
	sort.Slice(res, func(i, j int) bool {
		return res[i].CreatedAt.After(res[j].CreatedAt)
	})
	return res, nil
}

// Revoke marks a share record as revoked (immediately invalidating public access).
func (m *ShareManager) Revoke(userID int, code string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := m.ensureLoadedLocked(); err != nil {
		return err
	}
	rec, ok := m.records[code]
	if !ok || rec.UserID != userID {
		return os.ErrNotExist
	}
	rec.Revoked = true
	return m.saveLocked()
}

// Delete removes a share record permanently.
func (m *ShareManager) Delete(userID int, code string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := m.ensureLoadedLocked(); err != nil {
		return err
	}
	rec, ok := m.records[code]
	if !ok || rec.UserID != userID {
		return os.ErrNotExist
	}
	delete(m.records, code)
	return m.saveLocked()
}

// DeleteByBookmarkID deletes all share records pointing to a deleted bookmark.
func (m *ShareManager) DeleteByBookmarkID(bookmarkID int) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := m.ensureLoadedLocked(); err != nil {
		return
	}
	changed := false
	for code, rec := range m.records {
		if rec.BookmarkID == bookmarkID {
			delete(m.records, code)
			changed = true
		}
	}
	if changed {
		_ = m.saveLocked()
	}
}

// RewriteBaseURL rewrites the scheme/host prefix of every stored share link URL.
func (m *ShareManager) RewriteBaseURL(newBase string) int {
	base := strings.TrimRight(strings.TrimSpace(newBase), "/")
	if base == "" {
		return 0
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := m.ensureLoadedLocked(); err != nil {
		return 0
	}
	updated := 0
	for _, rec := range m.records {
		if rec.Code == "" {
			continue
		}
		target := base + "/@b/" + rec.Code
		if rec.URL != target {
			rec.URL = target
			updated++
		}
	}
	if updated > 0 {
		_ = m.saveLocked()
	}
	return updated
}

// IncrementViews increments the view counter for a share record.
func (m *ShareManager) IncrementViews(code string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if err := m.ensureLoadedLocked(); err != nil {
		return
	}
	if rec, ok := m.records[code]; ok {
		rec.Views++
		_ = m.saveLocked()
	}
}
