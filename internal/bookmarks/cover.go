// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package bookmarks

import (
	"archive/zip"
	"bytes"
	"context"
	"image"
	_ "image/jpeg" // JPEG config decoder
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"

	"codeberg.org/readeck/readeck/pkg/archiver"
	"codeberg.org/readeck/readeck/pkg/img"
)

// CoverFile is one picture of a custom cover. The map passed to [SetCover]
// uses the resource keys "image" and "thumbnail".
type CoverFile struct {
	Name string
	Type string
	Data []byte
	Size [2]int
}

// SetCover replaces the bookmark's cover. Passing an empty map removes it.
//
// The cover lives inside the bookmark archive, under img/, exactly like a
// cover found by the extractor. Keeping it there means the media route, the
// card, exports and backups need no special case, and deleting the bookmark
// deletes the picture with it.
func (b *Bookmark) SetCover(files map[string]CoverFile) error {
	p := b.GetFilePath()
	if p == "" {
		return os.ErrNotExist
	}
	if b.Files == nil {
		b.Files = BookmarkFiles{}
	}

	zr, err := zip.OpenReader(p)
	if err != nil {
		return err
	}

	oldNames := map[string]bool{}
	for _, key := range []string{"image", "thumbnail"} {
		if f, ok := b.Files[key]; ok && f != nil {
			oldNames[f.Name] = true
		}
	}
	newNames := map[string]bool{}
	for _, f := range files {
		newNames[f.Name] = true
	}

	tmpName, err := b.writeCoverArchive(zr, oldNames, newNames, files)
	// The original archive must be closed before it can be replaced (Windows
	// keeps the file locked while a handle is open).
	if cErr := zr.Close(); err == nil {
		err = cErr
	}
	if err != nil {
		if tmpName != "" {
			os.Remove(tmpName) //nolint:errcheck
		}
		return err
	}

	if err := os.Rename(tmpName, p); err != nil {
		os.Remove(tmpName) //nolint:errcheck
		return err
	}

	// Only update the model once the new archive is in place.
	for _, key := range []string{"image", "thumbnail"} {
		delete(b.Files, key)
	}
	for key, f := range files {
		b.Files[key] = &BookmarkFile{
			Name: f.Name,
			Type: f.Type,
			Size: f.Size,
		}
	}

	return b.Update(map[string]any{"files": b.Files})
}

// RemoveCover deletes the bookmark's cover pictures.
func (b *Bookmark) RemoveCover() error {
	return b.SetCover(nil)
}

// EnsureVideoCover extracts a frame from the first archived local video when
// the bookmark has no cover image yet (e.g. video-only pages without og:image).
func (b *Bookmark) EnsureVideoCover(ctx context.Context) error {
	if b == nil || b.GetFilePath() == "" {
		return nil
	}
	if f, ok := b.Files["image"]; ok && f != nil && f.Name != "" {
		return nil
	}

	p := b.GetFilePath()
	zr, err := zip.OpenReader(p)
	if err != nil {
		return err
	}

	var videoEntry *zip.File
	for _, entry := range zr.File {
		lower := strings.ToLower(entry.Name)
		if !strings.HasPrefix(lower, ResourceDirName()+"/") {
			continue
		}
		if strings.HasSuffix(lower, ".mp4") || strings.HasSuffix(lower, ".webm") ||
			strings.HasSuffix(lower, ".m4v") || strings.HasSuffix(lower, ".mov") {
			videoEntry = entry
			break
		}
	}
	if videoEntry == nil {
		_ = zr.Close()
		return nil
	}

	ext := filepath.Ext(videoEntry.Name)
	tmpVideo, err := os.CreateTemp("", "readeck-vcover-*"+ext)
	if err != nil {
		_ = zr.Close()
		return err
	}
	tmpPath := tmpVideo.Name()
	defer os.Remove(tmpPath) //nolint:errcheck

	rc, err := videoEntry.Open()
	if err != nil {
		_ = tmpVideo.Close()
		_ = zr.Close()
		return err
	}
	_, copyErr := io.Copy(tmpVideo, rc)
	_ = rc.Close()
	_ = tmpVideo.Close()
	_ = zr.Close()
	if copyErr != nil {
		return copyErr
	}

	jpegBytes, err := archiver.ExtractVideoCover(ctx, tmpPath)
	if err != nil {
		return err
	}

	cfg, _, err := image.DecodeConfig(bytes.NewReader(jpegBytes))
	if err != nil || cfg.Width <= 0 || cfg.Height <= 0 {
		return err
	}

	files := map[string]CoverFile{
		"image": {
			Name: "img/image.jpg",
			Type: "image/jpeg",
			Data: jpegBytes,
			Size: [2]int{cfg.Width, cfg.Height},
		},
	}

	// Also build a scaled thumbnail (best-effort; falls back to full frame).
	thumbData := jpegBytes
	thumbSize := [2]int{cfg.Width, cfg.Height}
	if im, err := img.New("image/jpeg", bytes.NewReader(jpegBytes)); err == nil {
		defer im.Close() //nolint:errcheck
		if err := img.Pipeline(
			im,
			func(im img.Image) error { return im.SetQuality(75) },
			func(im img.Image) error { return img.Fit(im, 640, 0) },
		); err == nil {
			var tb bytes.Buffer
			if _, encErr := im.Encode(&tb); encErr == nil && tb.Len() > 0 {
				thumbData = tb.Bytes()
				thumbSize = [2]int{int(im.Width()), int(im.Height())}
			}
		}
	}
	files["thumbnail"] = CoverFile{
		Name: "img/thumbnail.jpg",
		Type: "image/jpeg",
		Data: thumbData,
		Size: thumbSize,
	}

	return b.SetCover(files)
}

// writeCoverArchive copies the archive to a temporary file, dropping the old
// cover entries and writing the new ones.
func (b *Bookmark) writeCoverArchive(zr *zip.ReadCloser, oldNames, newNames map[string]bool, files map[string]CoverFile) (string, error) {
	p := b.GetFilePath()

	tmp, err := os.CreateTemp(filepath.Dir(p), "cover-*.zip")
	if err != nil {
		return "", err
	}
	tmpName := tmp.Name()

	zw := zip.NewWriter(tmp)
	for _, entry := range zr.File {
		if oldNames[entry.Name] || newNames[entry.Name] {
			continue
		}

		// Copy the entry without recompressing it.
		rc, err := entry.OpenRaw()
		if err != nil {
			tmp.Close() //nolint:errcheck
			return tmpName, err
		}
		hdr := entry.FileHeader
		w, err := zw.CreateRaw(&hdr)
		if err != nil {
			tmp.Close() //nolint:errcheck
			return tmpName, err
		}
		if _, err = io.Copy(w, rc); err != nil {
			tmp.Close() //nolint:errcheck
			return tmpName, err
		}
	}

	for _, f := range files {
		w, err := zw.CreateHeader(&zip.FileHeader{
			Name:     f.Name,
			Method:   zip.Deflate,
			Modified: time.Now(),
		})
		if err != nil {
			tmp.Close() //nolint:errcheck
			return tmpName, err
		}
		if _, err = w.Write(f.Data); err != nil {
			tmp.Close() //nolint:errcheck
			return tmpName, err
		}
	}

	if err := zw.Close(); err != nil {
		tmp.Close() //nolint:errcheck
		return tmpName, err
	}
	if err := tmp.Close(); err != nil {
		return tmpName, err
	}

	return tmpName, nil
}
