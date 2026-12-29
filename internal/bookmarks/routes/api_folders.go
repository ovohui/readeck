// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes

import (
	"encoding/json"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/doug-martin/goqu/v9"
	"github.com/go-chi/chi/v5"

	"codeberg.org/readeck/readeck/internal/auth"
	"codeberg.org/readeck/readeck/internal/bookmarks"
	"codeberg.org/readeck/readeck/internal/db"
	"codeberg.org/readeck/readeck/internal/server"
)

var (
	apiUnlockedMu      sync.RWMutex
	apiUnlockedFolders = map[int]map[int]bool{} // userID -> folderID -> unlocked
)

func isAPIUnlocked(userID, folderID int) bool {
	apiUnlockedMu.RLock()
	defer apiUnlockedMu.RUnlock()
	m := apiUnlockedFolders[userID]
	return m != nil && m[folderID]
}

func apiUnlockedIDs(userID int) []int {
	apiUnlockedMu.RLock()
	defer apiUnlockedMu.RUnlock()
	m := apiUnlockedFolders[userID]
	if len(m) == 0 {
		return nil
	}
	out := make([]int, 0, len(m))
	for id, ok := range m {
		if ok {
			out = append(out, id)
		}
	}
	return out
}

func setAPIUnlocked(userID, folderID int, unlocked bool) {
	apiUnlockedMu.Lock()
	defer apiUnlockedMu.Unlock()
	if unlocked {
		if apiUnlockedFolders[userID] == nil {
			apiUnlockedFolders[userID] = map[int]bool{}
		}
		apiUnlockedFolders[userID][folderID] = true
		return
	}
	if apiUnlockedFolders[userID] != nil {
		delete(apiUnlockedFolders[userID], folderID)
	}
}

func markSessionUnlocked(w http.ResponseWriter, r *http.Request, id int) {
	sess := server.GetSession(r)
	if sess == nil {
		return
	}
	for _, x := range sess.Payload.UnlockedFolders {
		if x == id {
			return
		}
	}
	sess.Payload.UnlockedFolders = append(sess.Payload.UnlockedFolders, id)
	_ = sess.Save(w, r)
}

type apiFolderItem struct {
	ID             int       `json:"id"`
	ParentID       *int      `json:"parent_id"`
	Name           string    `json:"name"`
	CoverURL       string    `json:"cover_url"`
	Depth          int       `json:"depth"`
	IsLocked       bool      `json:"is_locked"`
	IsUnlocked     bool      `json:"is_unlocked"`
	SubfolderCount int       `json:"subfolder_count"`
	BookmarkCount  int       `json:"bookmark_count"`
	Updated        time.Time `json:"updated"`
}

func flattenFolderTree(nodes []*bookmarks.FolderNode, r *http.Request, userID int, counts map[int]int, out *[]apiFolderItem) {
	blocked := map[int]bool{}
	for _, bid := range blockedFolderIDs(r) {
		blocked[bid] = true
	}
	var walk func([]*bookmarks.FolderNode)
	walk = func(list []*bookmarks.FolderNode) {
		for _, n := range list {
			isBlocked := blocked[n.ID]
			cover := n.CoverURL
			cnt := counts[n.ID]
			if isBlocked {
				// Never leak cover image or item count while encrypted & locked.
				cover = ""
				cnt = 0
			}
			*out = append(*out, apiFolderItem{
				ID:             n.ID,
				ParentID:       n.ParentID,
				Name:           n.Name,
				CoverURL:       cover,
				Depth:          n.Depth,
				IsLocked:       n.IsLocked || isBlocked,
				IsUnlocked:     !isBlocked,
				SubfolderCount: len(n.Children),
				BookmarkCount:  cnt,
				Updated:        n.Updated,
			})
			if len(n.Children) > 0 && !isBlocked {
				walk(n.Children)
			}
		}
	}
	walk(nodes)
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func (api *apiRouter) folderListJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	tree, err := bookmarks.Folders.Tree(u.ID)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": err.Error()})
		return
	}
	counts := map[int]int{}
	var rows []struct {
		FolderID *int `db:"folder_id"`
		Count    int  `db:"cnt"`
	}
	_ = db.Q().From(db.TableBookmark).
		Select(goqu.C("folder_id"), goqu.COUNT(goqu.C("id")).As("cnt")).
		Where(goqu.C("user_id").Eq(u.ID), goqu.C("folder_id").IsNotNull()).
		GroupBy(goqu.C("folder_id")).
		ScanStructs(&rows)
	for _, row := range rows {
		if row.FolderID != nil {
			counts[*row.FolderID] = row.Count
		}
	}
	out := make([]apiFolderItem, 0)
	flattenFolderTree(tree, r, u.ID, counts, &out)
	writeJSON(w, http.StatusOK, out)
}

func (api *apiRouter) folderCreateJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	var body struct {
		Name     string `json:"name"`
		ParentID *int   `json:"parent_id"`
		CoverURL string `json:"cover_url"`
		Password string `json:"password"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式错误"})
		return
	}
	var parent *int
	if body.ParentID != nil && *body.ParentID > 0 {
		parent = body.ParentID
	}
	f, err := bookmarks.Folders.CreateFull(u.ID, parent, strings.TrimSpace(body.Name), strings.TrimSpace(body.CoverURL))
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	if pw := strings.TrimSpace(body.Password); pw != "" {
		if err := bookmarks.Folders.SetLock(u.ID, f.ID, pw); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		setAPIUnlocked(u.ID, f.ID, false)
	}
	writeJSON(w, http.StatusCreated, map[string]any{"ok": true, "id": f.ID, "name": f.Name, "cover_url": f.CoverURL})
}

func (api *apiRouter) folderUpdateJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	id, _ := strconv.Atoi(chi.URLParam(r, "id"))
	f, err := bookmarks.Folders.GetOne(u.ID, id)
	if err != nil {
		writeJSON(w, http.StatusNotFound, map[string]any{"error": err.Error()})
		return
	}
	if isFolderBlocked(r, &id) {
		writeJSON(w, http.StatusForbidden, map[string]any{"error": "请先解锁该文件夹再编辑"})
		return
	}

	var body struct {
		Name            *string `json:"name"`
		CoverURL        *string `json:"cover_url"`
		LockAction      string  `json:"lock_action"` // "", "lock", "relock", "clear"
		Password        string  `json:"password"`
		CurrentPassword string  `json:"current_password"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式错误"})
		return
	}
	if body.Name != nil && strings.TrimSpace(*body.Name) != "" && strings.TrimSpace(*body.Name) != f.Name {
		if err := bookmarks.Folders.Rename(u.ID, id, strings.TrimSpace(*body.Name)); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
	}
	if body.CoverURL != nil {
		if err := bookmarks.Folders.SetCover(u.ID, id, strings.TrimSpace(*body.CoverURL)); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
	}
	switch body.LockAction {
	case "lock":
		if err := bookmarks.Folders.SetLock(u.ID, id, body.Password); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		setAPIUnlocked(u.ID, id, false)
		removeUnlocked(w, r, id)
	case "relock":
		setAPIUnlocked(u.ID, id, false)
		removeUnlocked(w, r, id)
	case "clear":
		pw := body.CurrentPassword
		if pw == "" {
			pw = body.Password
		}
		if err := bookmarks.Folders.CheckPassword(u.ID, id, pw); err != nil {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "当前密码错误"})
			return
		}
		if err := bookmarks.Folders.ClearLock(u.ID, id); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		setAPIUnlocked(u.ID, id, false)
		removeUnlocked(w, r, id)
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (api *apiRouter) folderCoverJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	id, _ := strconv.Atoi(chi.URLParam(r, "id"))
	if isFolderBlocked(r, &id) {
		writeJSON(w, http.StatusForbidden, map[string]any{"error": "请先解锁文件夹"})
		return
	}
	var body struct {
		CoverURL string `json:"cover_url"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式错误"})
		return
	}
	if err := bookmarks.Folders.SetCover(u.ID, id, strings.TrimSpace(body.CoverURL)); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (api *apiRouter) folderAssignBookmarksJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	id, _ := strconv.Atoi(chi.URLParam(r, "id"))
	var target *int
	if id > 0 {
		if isFolderBlocked(r, &id) {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "目标文件夹处于锁定状态"})
			return
		}
		target = &id
	}
	var body struct {
		BookmarkIDs []string `json:"bookmark_ids"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式错误"})
		return
	}
	moved, err := bookmarks.Folders.AssignBookmarks(u.ID, target, body.BookmarkIDs)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "moved": moved})
}

func (api *apiRouter) folderRenameJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	id, _ := strconv.Atoi(chi.URLParam(r, "id"))
	var body struct {
		Name string `json:"name"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式错误"})
		return
	}
	if err := bookmarks.Folders.Rename(u.ID, id, strings.TrimSpace(body.Name)); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (api *apiRouter) folderLockJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	id, _ := strconv.Atoi(chi.URLParam(r, "id"))
	var body struct {
		Password string `json:"password"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式错误"})
		return
	}
	if err := bookmarks.Folders.SetLock(u.ID, id, body.Password); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	setAPIUnlocked(u.ID, id, false)
	removeUnlocked(w, r, id)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (api *apiRouter) folderUnlockJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	id, _ := strconv.Atoi(chi.URLParam(r, "id"))
	var body struct {
		Password string `json:"password"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式错误"})
		return
	}
	if err := bookmarks.Folders.CheckPassword(u.ID, id, body.Password); err != nil {
		writeJSON(w, http.StatusForbidden, map[string]any{"error": "密码错误"})
		return
	}
	setAPIUnlocked(u.ID, id, true)
	markSessionUnlocked(w, r, id)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (api *apiRouter) folderRelockJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	id, _ := strconv.Atoi(chi.URLParam(r, "id"))
	setAPIUnlocked(u.ID, id, false)
	removeUnlocked(w, r, id)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (api *apiRouter) folderClearLockJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	id, _ := strconv.Atoi(chi.URLParam(r, "id"))
	var body struct {
		Password string `json:"password"`
	}
	if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式错误"})
		return
	}
	if err := bookmarks.Folders.CheckPassword(u.ID, id, body.Password); err != nil {
		writeJSON(w, http.StatusForbidden, map[string]any{"error": "密码错误"})
		return
	}
	if err := bookmarks.Folders.ClearLock(u.ID, id); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	setAPIUnlocked(u.ID, id, false)
	removeUnlocked(w, r, id)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (api *apiRouter) folderDeleteJSON(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	id, _ := strconv.Atoi(chi.URLParam(r, "id"))
	if f, err := bookmarks.Folders.GetOne(u.ID, id); err == nil && f.IsLocked && isFolderBlocked(r, &id) {
		writeJSON(w, http.StatusForbidden, map[string]any{"error": "请先解锁文件夹再删除"})
		return
	}
	if err := bookmarks.Folders.Delete(u.ID, id); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	setAPIUnlocked(u.ID, id, false)
	removeUnlocked(w, r, id)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}
