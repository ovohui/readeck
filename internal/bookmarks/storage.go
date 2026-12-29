// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package bookmarks

import (
	"io/fs"
	"os"
	"path/filepath"
	"strings"

	"github.com/doug-martin/goqu/v9"

	"codeberg.org/readeck/readeck/internal/db"
)

// StorageReport summarizes bookmark archive disk usage and orphaned files.
type StorageReport struct {
	StorageRoot    string
	BookmarkCount  int
	ActiveZipCount int
	ActiveZipBytes int64
	OrphanCount    int
	OrphanBytes    int64
	TempCount      int
	TempBytes      int64
	EmptyDirCount  int
	TotalBytes     int64
	OrphanSamples  []string
}

func activeBookmarkPaths() (map[string]bool, int, error) {
	rows := []struct {
		FilePath string `db:"file_path"`
	}{}
	err := db.Q().From(db.TableBookmark).Select(goqu.C("file_path")).ScanStructs(&rows)
	if err != nil {
		return nil, 0, err
	}
	base := filepath.Clean(StoragePath())
	active := make(map[string]bool, len(rows))
	for _, r := range rows {
		if r.FilePath == "" {
			continue
		}
		full := filepath.Clean(filepath.Join(base, filepath.FromSlash(r.FilePath)+".zip"))
		active[full] = true
	}
	return active, len(rows), nil
}

// ScanStorage inspects StoragePath for orphaned bookmark archives, temp files, and empty directories.
func ScanStorage() (*StorageReport, error) {
	base := filepath.Clean(StoragePath())
	rep := &StorageReport{StorageRoot: base}
	active, count, err := activeBookmarkPaths()
	if err != nil {
		return nil, err
	}
	rep.BookmarkCount = count

	if _, err := os.Stat(base); err != nil {
		if os.IsNotExist(err) {
			return rep, nil
		}
		return nil, err
	}

	var dirs []string
	err = filepath.WalkDir(base, func(p string, d fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			return nil
		}
		clean := filepath.Clean(p)
		if d.IsDir() {
			if clean != base {
				dirs = append(dirs, clean)
			}
			return nil
		}
		info, err := d.Info()
		if err != nil {
			return nil
		}
		sz := info.Size()
		rep.TotalBytes += sz
		name := strings.ToLower(d.Name())
		switch {
		case strings.HasPrefix(name, "cover-") || strings.HasPrefix(name, "rotate-") || strings.HasSuffix(name, ".tmp"):
			rep.TempCount++
			rep.TempBytes += sz
		case strings.HasSuffix(name, ".zip"):
			if active[clean] {
				rep.ActiveZipCount++
				rep.ActiveZipBytes += sz
			} else {
				rep.OrphanCount++
				rep.OrphanBytes += sz
				if len(rep.OrphanSamples) < 12 {
					rel, _ := filepath.Rel(base, clean)
					rep.OrphanSamples = append(rep.OrphanSamples, filepath.ToSlash(rel))
				}
			}
		default:
			rep.OrphanCount++
			rep.OrphanBytes += sz
			if len(rep.OrphanSamples) < 12 {
				rel, _ := filepath.Rel(base, clean)
				rep.OrphanSamples = append(rep.OrphanSamples, filepath.ToSlash(rel))
			}
		}
		return nil
	})
	if err != nil {
		return nil, err
	}

	for _, dir := range dirs {
		entries, err := os.ReadDir(dir)
		if err == nil && len(entries) == 0 {
			rep.EmptyDirCount++
		}
	}
	return rep, nil
}

// CleanOrphanStorage removes orphaned archives, temp files, and empty directories.
func CleanOrphanStorage() (removedFiles int, freedBytes int64, removedDirs int, err error) {
	base := filepath.Clean(StoragePath())
	active, _, err := activeBookmarkPaths()
	if err != nil {
		return 0, 0, 0, err
	}
	if _, statErr := os.Stat(base); statErr != nil {
		return 0, 0, 0, nil
	}

	var dirs []string
	var toDelete []struct {
		path string
		size int64
	}
	_ = filepath.WalkDir(base, func(p string, d fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			return nil
		}
		clean := filepath.Clean(p)
		if d.IsDir() {
			if clean != base {
				dirs = append(dirs, clean)
			}
			return nil
		}
		info, iErr := d.Info()
		if iErr != nil {
			return nil
		}
		name := strings.ToLower(d.Name())
		if strings.HasPrefix(name, "cover-") || strings.HasPrefix(name, "rotate-") || strings.HasSuffix(name, ".tmp") {
			toDelete = append(toDelete, struct {
				path string
				size int64
			}{clean, info.Size()})
			return nil
		}
		if !active[clean] {
			toDelete = append(toDelete, struct {
				path string
				size int64
			}{clean, info.Size()})
		}
		return nil
	})

	for _, f := range toDelete {
		if rmErr := os.Remove(f.path); rmErr == nil {
			removedFiles++
			freedBytes += f.size
		}
	}

	// Remove empty directories bottom-up.
	for i := len(dirs) - 1; i >= 0; i-- {
		if rmErr := os.Remove(dirs[i]); rmErr == nil {
			removedDirs++
		}
	}
	return removedFiles, freedBytes, removedDirs, nil
}
