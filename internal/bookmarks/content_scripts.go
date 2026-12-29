// SPDX-FileCopyrightText: © 2023 Olivier Meunier <olivier@neokraft.net>
//
// SPDX-License-Identifier: AGPL-3.0-only

package bookmarks

import (
	"io/fs"
	"log/slog"
	"os"
	"path"
	"path/filepath"
	"slices"

	"codeberg.org/readeck/readeck/configs"
	"codeberg.org/readeck/readeck/pkg/extract/contentscripts"
)

type contentScriptRegistry []*contentscripts.Program

func (r contentScriptRegistry) get(name string) *contentscripts.Program {
	for _, p := range r {
		if p.Name == name {
			return p
		}
	}
	return nil
}

var contentScripts = contentScriptRegistry{}

// LoadContentScripts finds the user content scripts and hot-reloadable site
// adapters under <data_dir>/adapters, compiles them and keeps a cache.
// When a script changes or is deleted, the cache refreshes automatically.
func LoadContentScripts(logger *slog.Logger) []*contentscripts.Program {
	adaptersMu.Lock()
	defer adaptersMu.Unlock()

	roots := make([]string, 0, len(configs.Config.Extractor.ContentScripts)+1)
	if err := EnsureAdaptersDir(); err == nil {
		roots = append(roots, AdaptersDir())
	}
	roots = append(roots, configs.Config.Extractor.ContentScripts...)

	seen := map[string]bool{}
	for _, root := range roots {
		if err := func(root string) error {
			rootFS, err := os.OpenRoot(root)
			if err != nil {
				return err
			}
			defer rootFS.Close() //nolint:errcheck

			return fs.WalkDir(rootFS.FS(), ".", func(name string, x fs.DirEntry, err error) error {
				if err != nil {
					return err
				}
				if x.IsDir() || path.Ext(name) != ".js" {
					return nil
				}

				pName := filepath.Join(root, name)
				seen[pName] = true

				info, err := x.Info()
				if err != nil {
					logger.Error("content script", slog.Any("err", err))
					return nil
				}

				// The file exists already in the cache, check the date
				if p := contentScripts.get(pName); p != nil {
					// No change, stop here
					if p.ModTime.Equal(info.ModTime()) {
						return nil
					}

					contentScripts = slices.DeleteFunc(contentScripts, func(a *contentscripts.Program) bool {
						return a.Name == pName
					})
					logger.Debug("refresh content script", slog.String("name", pName))
				}

				fd, err := rootFS.Open(name)
				if err != nil {
					logger.Error("content script", slog.Any("err", err))
					return nil
				}

				p, err := contentscripts.NewProgram(pName, fd)
				if err != nil {
					logger.Error("content script", slog.Any("err", err))
					return nil
				}
				p.ModTime = info.ModTime()

				contentScripts = append(contentScripts, p)
				logger.Debug("load content script", slog.String("name", pName))

				return nil
			})
		}(root); err != nil {
			logger.Error("content script", slog.Any("err", err))
		}
	}

	// Prune disabled or deleted adapters from cache so hot-reload removes them immediately.
	contentScripts = slices.DeleteFunc(contentScripts, func(a *contentscripts.Program) bool {
		return !seen[a.Name]
	})

	out := make([]*contentscripts.Program, len(contentScripts))
	copy(out, contentScripts)
	return out
}
