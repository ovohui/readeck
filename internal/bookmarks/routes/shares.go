// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes

import (
	"crypto/sha256"
	"encoding/hex"
	"net/http"
	"strings"
	"time"

	"codeberg.org/readeck/readeck/internal/auth"
	"codeberg.org/readeck/readeck/internal/bookmarks"
	"codeberg.org/readeck/readeck/internal/bookmarks/converter"
	"codeberg.org/readeck/readeck/internal/server"
	"codeberg.org/readeck/readeck/internal/server/urls"
)

func (h *viewsRouter) shareList(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	items, err := bookmarks.Shares.ListByUser(u.ID)
	if err != nil {
		server.Err(w, r, err)
		return
	}
	server.RenderComponent(w, r, http.StatusOK, Views{}.shareList(items))
}

func (h *viewsRouter) shareCreateManaged(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	b := getBookmark(r.Context())
	if b.State != bookmarks.StateLoaded {
		http.Redirect(w, r, urls.AbsoluteURL(r, "/bookmarks", b.UID).String(), http.StatusSeeOther)
		return
	}
	_ = r.ParseForm()

	duration := strings.TrimSpace(r.FormValue("duration"))
	now := time.Now().UTC()
	var expiresAt *time.Time
	encodeExpires := now.AddDate(10, 0, 0) // 10 years for "permanent" links in EncodeID

	switch duration {
	case "1h":
		t := now.Add(time.Hour)
		expiresAt = &t
		encodeExpires = t
	case "1d":
		t := now.Add(24 * time.Hour)
		expiresAt = &t
		encodeExpires = t
	case "7d":
		t := now.Add(7 * 24 * time.Hour)
		expiresAt = &t
		encodeExpires = t
	case "30d":
		t := now.Add(30 * 24 * time.Hour)
		expiresAt = &t
		encodeExpires = t
	default:
		// permanent
		expiresAt = nil
	}

	withNotes := r.FormValue("with_notes") == "1" || r.FormValue("with_notes") == "on"
	var flags converter.SharingFlag
	if withNotes {
		flags = converter.SharingWithHighlights | converter.SharingWithNotes
	}

	accessMode := strings.TrimSpace(r.FormValue("access_mode"))
	accessCode := ""
	switch accessMode {
	case "random":
		accessCode = bookmarks.RandomAccessCode()
	case "custom":
		accessCode = strings.TrimSpace(r.FormValue("access_code"))
	}

	code, err := bookmarks.EncodeID(uint64(b.ID), encodeExpires, byte(flags))
	if err != nil {
		server.Err(w, r, err)
		return
	}

	rec := &bookmarks.ShareRecord{
		Code:        code,
		BookmarkID:  b.ID,
		BookmarkUID: b.UID,
		UserID:      u.ID,
		Title:       b.Title,
		URL:         urls.AbsoluteURL(r, "/@b", code).String(),
		WithNotes:   withNotes,
		AccessCode:  accessCode,
		CreatedAt:   now,
		ExpiresAt:   expiresAt,
	}
	if err := bookmarks.Shares.Save(rec); err != nil {
		server.Err(w, r, err)
		return
	}

	http.Redirect(w, r, urls.AbsoluteURL(r, "/bookmarks/shares").String(), http.StatusSeeOther)
}

func (h *viewsRouter) shareRevoke(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	_ = r.ParseForm()
	code := strings.TrimSpace(r.FormValue("code"))
	if code != "" {
		_ = bookmarks.Shares.Revoke(u.ID, code)
	}
	http.Redirect(w, r, urls.AbsoluteURL(r, "/bookmarks/shares").String(), http.StatusSeeOther)
}

func (h *viewsRouter) shareDelete(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	_ = r.ParseForm()
	code := strings.TrimSpace(r.FormValue("code"))
	if code != "" {
		_ = bookmarks.Shares.Delete(u.ID, code)
	}
	http.Redirect(w, r, urls.AbsoluteURL(r, "/bookmarks/shares").String(), http.StatusSeeOther)
}

func sharePassCookieName(code string) string {
	sum := sha256.Sum256([]byte("rd-share-" + code))
	return "rd_share_" + hex.EncodeToString(sum[:6])
}

func sharePassCookieValue(code, accessCode string) string {
	sum := sha256.Sum256([]byte(code + ":" + accessCode))
	return hex.EncodeToString(sum[:12])
}
