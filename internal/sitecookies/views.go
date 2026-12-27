// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package sitecookies

import (
	"net/http"
	"strings"

	"github.com/go-chi/chi/v5"

	"codeberg.org/readeck/readeck/components"
	"codeberg.org/readeck/readeck/internal/server"
	"codeberg.org/readeck/readeck/internal/server/urls"
)

// Views is the site cookies settings page renderer.
type Views struct{}

// newViews sets up the settings page routes.
func newViews() chi.Router {
	r := server.AuthenticatedRouter(server.WithRedirectLogin)
	v := Views{}
	r.With(server.WithPermission("web:sitecookies", "read")).Get("/", func(w http.ResponseWriter, r *http.Request) {
		tr := server.Locale(r.Context())
		ctx := components.WithBreadcrumb(r.Context(), [][2]string{
			{tr.Gettext("Settings"), urls.AbsoluteURL(r, "/profile").String()},
			{tr.Gettext("Site Cookies")},
		})
		server.RenderComponent(w, r.WithContext(ctx), http.StatusOK, v.page())
	})
	return r
}

// summarizeCookies builds a compact, masked preview of a Cookie header string
// (preserving cookie names while redacting secret values) so screenshots or
// shoulder-surfing do not expose live session tokens.
func summarizeCookies(raw string) string {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return "—"
	}
	var parts []string
	for _, pair := range strings.Split(raw, ";") {
		pair = strings.TrimSpace(pair)
		if pair == "" {
			continue
		}
		name, val, ok := strings.Cut(pair, "=")
		name = strings.TrimSpace(name)
		val = strings.TrimSpace(val)
		if !ok || name == "" {
			continue
		}
		if len(val) > 8 {
			val = val[:4] + "••••"
		} else if len(val) > 0 {
			val = "••••"
		}
		parts = append(parts, name+"="+val)
		if len(parts) >= 6 {
			parts = append(parts, "…")
			break
		}
	}
	if len(parts) == 0 {
		return "••••"
	}
	return strings.Join(parts, "; ")
}
