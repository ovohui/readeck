// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes

import (
	"fmt"
	"net/http"

	"codeberg.org/readeck/readeck/internal/bookmarks"
	"codeberg.org/readeck/readeck/internal/server"
)

func (h *viewsRouter) storageView(w http.ResponseWriter, r *http.Request) {
	rep, err := bookmarks.ScanStorage()
	if err != nil {
		server.Err(w, r, err)
		return
	}
	server.RenderComponent(w, r, http.StatusOK, Views{}.storageView(rep))
}

func (h *viewsRouter) storageClean(w http.ResponseWriter, r *http.Request) {
	removedFiles, freedBytes, removedDirs, err := bookmarks.CleanOrphanStorage()
	if err != nil {
		_ = server.AddFlash(w, r, "error", "空间清理失败："+err.Error())
	} else {
		_ = server.AddFlash(w, r, "success", fmt.Sprintf(
			"清理完成：移除 %d 个孤儿/临时文件、%d 个空目录，释放 %.2f MB。",
			removedFiles, removedDirs, float64(freedBytes)/(1024*1024),
		))
	}
	server.Redirect(w, r, "/bookmarks/storage")
}
