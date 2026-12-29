// SPDX-FileCopyrightText: © 2021 Olivier Meunier <olivier@neokraft.net>
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes

import (
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/url"
	"os"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/doug-martin/goqu/v9"
	"github.com/go-chi/chi/v5"
	"github.com/go-shiori/dom"
	"golang.org/x/net/html"

	"codeberg.org/readeck/readeck/components"
	"codeberg.org/readeck/readeck/internal/auth"
	"codeberg.org/readeck/readeck/internal/auth/users"
	"codeberg.org/readeck/readeck/internal/bookmarks"
	"codeberg.org/readeck/readeck/internal/bookmarks/converter"
	"codeberg.org/readeck/readeck/internal/bookmarks/dataset"
	"codeberg.org/readeck/readeck/internal/bookmarks/tasks"
	"codeberg.org/readeck/readeck/internal/db"
	"codeberg.org/readeck/readeck/internal/server"
	"codeberg.org/readeck/readeck/internal/server/urls"
	"codeberg.org/readeck/readeck/pkg/forms"
	"codeberg.org/readeck/readeck/pkg/http/csp"
	"codeberg.org/readeck/readeck/pkg/utils"
)

const listDefaultLimit = 36

func (h *viewsRouter) withBaseContext(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		count, err := bookmarks.Bookmarks.CountAll(auth.GetUser(r.Context()), blockedFolderIDs(r)...)
		if err != nil {
			server.Err(w, r, err)
			return
		}

		ctx := withCounters(r.Context(), count)
		next.ServeHTTP(w, r.WithContext(ctx))
	})
}

func (h *viewsRouter) bookmarkList(w http.ResponseWriter, r *http.Request) {
	f := forms.New[createForm](r.Context())

	switch r.Method {
	case http.MethodGet:
		// prepopulate the URL, no validation takes place at this point
		_ = forms.UnmarshalValues(r.URL.Query()["url"], &f.URL)
	case http.MethodPost:
		// POST => create a new bookmark
		forms.Bind(r, f)
		if f.IsValid() {
			f.Created.Set(time.Time{})
			f.FindMain.Set(false)
			f.Resources.Set(nil)

			if b, err := f.createBookmark(r); err != nil {
				server.Log(r).Error("", slog.Any("err", err))
			} else {
				redir := []string{"/bookmarks"}
				if server.IsTurboRequest(r) {
					redir = append(redir, "unread")
				} else {
					redir = append(redir, b.UID)
				}
				if f.To.Value() != "" {
					redir = []string{f.To.Value()}
				}
				server.Redirect(w, r, redir...)
				return
			}
		}
		w.WriteHeader(http.StatusUnprocessableEntity)
	}

	// Retrieve the bookmark list
	bl := getBookmarkList(r.Context())

	tr := server.Locale(r.Context())
	title := tr.Gettext("All your Bookmarks")
	filters := newContextFilterForm(r.Context())

	if filters.IsActive.Value() {
		title = tr.Gettext("Bookmark Search")
	} else {
		switch filters.title {
		case filtersTitleUnread:
			title = tr.Gettext("Unread Bookmarks")
		case filtersTitleArchived:
			title = tr.Gettext("Archived Bookmarks")
		case filtersTitleFavorites:
			title = tr.Gettext("Favorite Bookmarks")
		case filtersTitleArticles:
			title = tr.Gettext("Articles")
		case filtersTitlePictures:
			title = tr.Gettext("Pictures")
		case filtersTitleVideos:
			title = tr.Gettext("Videos")
		}
	}

	server.RenderComponent(w, r, http.StatusOK, Views{}.bookmarkList(
		title, bl, f, filters,
	))
}

func (h *viewsRouter) bookmarkInfo(w http.ResponseWriter, r *http.Request) {
	b := getBookmark(r.Context())
	item := dataset.NewBookmark(r.Context(), b)
	if err := item.SetEmbed(); err != nil {
		server.Log(r).Error("", slog.Any("err", err))
	}
	item.Errors = b.Errors

	if server.IsTurboRequest(r) {
		server.RenderTurboStreamComponent(w, r,
			http.StatusOK,
			Components{}.card(item),
			"replace", "bookmark-card-"+b.UID, nil)
		return
	}

	html, err := item.GetArticle()
	if err != nil {
		server.Log(r).Error("", slog.Any("err", err))
	}

	// Set CSP for video playback
	if item.Type == "video" && item.EmbedHostname != "" {
		policy := server.GetCSPHeader(r.Context())
		policy.Add("frame-src", item.EmbedHostname)
		policy.Write(w.Header())
	}

	// Auto refresh when bookmark is not loaded
	if !item.Loaded {
		w.Header().Set("Refresh", "3")
	}

	server.RenderComponent(w, r, http.StatusOK, Views{}.bookmarkInfo(item, html))
}

func (h *viewsRouter) bookmarkCard(w http.ResponseWriter, r *http.Request) {
	if !server.IsTurboRequest(r) {
		server.TextMsg(w, r, http.StatusBadRequest, "not a turbo request")
		return
	}
	w.WriteHeader(http.StatusOK)

	b := getBookmark(r.Context())
	item := dataset.NewBookmark(r.Context(), b)

	server.RenderTurboStreamComponent(w, r,
		http.StatusOK,
		Components{}.card(item),
		"replace", "bookmark-card-"+b.UID, nil)
}

func (h *viewsRouter) diagnosis(w http.ResponseWriter, r *http.Request) {
	if !server.IsTurboRequest(r) {
		server.TextMsg(w, r, http.StatusBadRequest, "not a turbo request")
		return
	}

	b := getBookmark(r.Context())

	d, err := dataset.NewBokmarkDiagnosis(b)
	if err != nil {
		server.Err(w, r, err)
		return
	}

	server.RenderTurboStreamComponent(
		w, r,
		http.StatusOK,
		Components{}.diagnosis(d),
		"replace", "diagnosis-info", nil,
	)
}

func (h *viewsRouter) bookmarkUpdate(w http.ResponseWriter, r *http.Request) {
	tr := server.Locale(r.Context())
	b := getBookmark(r.Context())
	f := forms.New[updateForm](r.Context())

	status := http.StatusOK

	switch r.Method {
	case http.MethodGet:
		// Fields the user can update on the UI
		f.Title.Set(b.Title)
		f.Description.Set(b.Description)
		f.Note.Set(b.Note)
		f.SiteName.Set(b.SiteName)
		f.Authors.Set([]string(b.Authors))
		f.Lang.Set(b.Lang)
		f.TextDirection.Set(b.TextDirection)
		if b.Published != nil {
			f.Published.Set(*b.Published)
		}

	case http.MethodPost:
		forms.Bind(r, f)

		if !f.IsValid() {
			status = http.StatusUnprocessableEntity
			break
		}

		before := new(bookmarks.Bookmark)
		*before = *b

		updated, err := f.update(b)
		if err != nil {
			server.Log(r).Error("bookmark update", slog.Any("err", err))
			break
		}

		// On a turbo request, we'll return the updated components.
		if server.IsTurboRequest(r) {
			item := dataset.NewBookmark(r.Context(), b)

			_, withTitle := updated["title"]
			_, withDescription := updated["description"]
			_, withNote := updated["note"]
			_, withMarked := updated["is_marked"]
			_, withArchived := updated["is_archived"]
			_, withDeleted := updated["is_deleted"]
			_, withProgress := updated["read_progress"]

			if withTitle || withDescription || withNote {
				server.RenderTurboStreamComponent(
					w, r,
					http.StatusOK,
					Components{}.titleBlock(item),
					"replace", "bookmark-title-"+b.UID, nil,
				)
			}

			var beforeP, afterP time.Time
			if before.Published != nil {
				beforeP = *before.Published
			}
			if b.Published != nil {
				afterP = *b.Published
			}

			if before.SiteName != b.SiteName || beforeP != afterP || !slices.Equal(before.Authors, b.Authors) {
				server.RenderTurboStreamComponent(w, r,
					http.StatusOK,
					SidebarComponent{}.sidebar(item),
					"replace", "bookmark-sidebar-"+b.UID, nil)
			}

			if before.Lang != b.Lang || before.TextDirection != b.TextDirection {
				buf, err := item.GetArticle()
				if err != nil {
					server.Log(r).Error("", slog.Any("err", err))
				}
				server.RenderTurboStreamComponent(w, r,
					http.StatusOK,
					Components{}.articleContent(item, buf),
					"replace", "bookmark-content-"+b.UID,
					map[string]string{
						"method": "morph",
					})
			}

			if !slices.Equal(before.Labels, b.Labels) {
				server.RenderTurboStreamComponent(w, r,
					http.StatusOK,
					SidebarComponent{}.labelList(item),
					"replace", "bookmark-label-list-"+b.UID, nil)
			}

			if withMarked || withArchived || withDeleted || withProgress {
				server.RenderTurboStreamComponent(w, r,
					http.StatusOK,
					SidebarComponent{}.actions(item),
					"replace", "bookmark-actions-"+b.UID, nil)
				server.RenderTurboStreamComponent(w, r,
					http.StatusOK,
					Components{}.card(item),
					"replace", "bookmark-card-"+b.UID, nil)
			}
			if withMarked || withArchived {
				server.RenderTurboStreamComponent(
					w, r,
					http.StatusOK,
					Components{}.bookmarkInfoBottomActions(item),
					"replace", "bookmark-bottom-actions-"+b.UID, nil,
				)
			}

			return
		}

		server.AddFlash(w, r, "success", tr.Gettext("Bookmark updated"))

		redir := "/bookmarks/" + b.UID + "/update"
		if f.To.Value() != "" {
			redir = f.To.Value()
		}
		server.Redirect(w, r, redir)
		return
	}

	if server.IsTurboRequest(r) {
		server.RenderTurboStreamComponent(
			w, r,
			status,
			Components{}.bookmarkUpdate(b, f),
			"replace", "bookmark-update-"+b.UID, nil,
		)
		return
	}

	ctx := components.WithBreadcrumb(r.Context(), [][2]string{
		{tr.Gettext("Bookmarks"), urls.AbsoluteURL(r, "/bookmarks").String()},
		{utils.ShortText(b.Title, 50), urls.AbsoluteURL(r, "/bookmarks", b.UID).String()},
		{tr.Gettext("Update")},
	})

	server.RenderComponent(w, r.WithContext(ctx), status, Views{}.bookmarkUpdate(b, f))
}

// bookmarkContent lets the user edit the archived article's HTML body.
func (h *viewsRouter) bookmarkContent(w http.ResponseWriter, r *http.Request) {
	b := getBookmark(r.Context())
	tr := server.Locale(r.Context())

	if r.Method == http.MethodPost {
		if err := r.ParseForm(); err != nil {
			server.Err(w, r, err)
			return
		}

		cleanHTML, plainText := bookmarks.SanitizeArticleHTML(b.StoredArticle(r.PostFormValue("content")))
		if err := b.RewriteArticle(cleanHTML); err != nil {
			server.Log(r).Error("bookmark content", slog.Any("err", err))
			server.AddFlash(w, r, "error", tr.Gettext("Unable to save the content"))
		} else {
			b.Text = utils.NormalizeSpaces(plainText)
			b.WordCount = utils.CountWords(b.Text)
			b.Updated = time.Now().UTC()
			if b.Files == nil {
				b.Files = bookmarks.BookmarkFiles{}
			}
			if _, ok := b.Files["article"]; !ok {
				b.Files["article"] = &bookmarks.BookmarkFile{Name: "index.html"}
			}
			if err := b.Save(); err != nil {
				server.Log(r).Error("bookmark content metadata", slog.Any("err", err))
			}
			server.AddFlash(w, r, "success", tr.Gettext("Content updated"))
		}

		server.Redirect(w, r, "/bookmarks/"+b.UID)
		return
	}

	content, err := b.ArticleBody()
	if err != nil {
		if !errors.Is(err, os.ErrNotExist) {
			server.Err(w, r, err)
			return
		}
		content = ""
	}

	ctx := components.WithBreadcrumb(r.Context(), [][2]string{
		{tr.Gettext("Bookmarks"), urls.AbsoluteURL(r, "/bookmarks").String()},
		{utils.ShortText(b.Title, 50), urls.AbsoluteURL(r, "/bookmarks", b.UID).String()},
		{tr.Gettext("Edit content")},
	})

	server.RenderComponent(w, r.WithContext(ctx), http.StatusOK, Views{}.bookmarkContent(b, b.ServedArticle(content)))
}

func (h *viewsRouter) bookmarkShareLink(w http.ResponseWriter, r *http.Request) {
	link := getSharedLink(r.Context())
	if server.IsTurboRequest(r) {
		server.RenderTurboStreamComponent(w, r,
			http.StatusOK,
			Components{}.shareByLink(link),
			"replace", "bookmark-share-"+link.ID, nil)

		return
	}

	tr := server.Locale(r.Context())
	ctx := components.WithBreadcrumb(r.Context(), [][2]string{
		{tr.Gettext("Bookmarks"), urls.AbsoluteURL(r, "/bookmarks").String()},
		{utils.ShortText(link.Title, 50), urls.AbsoluteURL(r, "/bookmarks", link.ID).String()},
		{tr.Gettext("Share link")},
	})
	server.RenderComponent(w, r.WithContext(ctx), http.StatusOK, Views{}.shareByLink(link))
}

func (h *viewsRouter) bookmarkShareEmail(w http.ResponseWriter, r *http.Request) {
	info := getSharedEmail(r.Context())
	f := info.Form.(*shareForm)

	// Get format from query string
	if format := r.URL.Query().Get("format"); format != "" {
		f.Format.Set(format)
	}

	// Set default email address when sending an EPUB
	if u := auth.GetUser(r.Context()); u != nil && f.Format.Value() == "epub" && f.Email.Value() == "" {
		f.Email.Set(u.Settings.EmailSettings.EpubTo)
	}

	if server.IsTurboRequest(r) {
		server.RenderTurboStreamComponent(w, r,
			http.StatusOK,
			Components{}.shareByEmail(info), "replace",
			"bookmark-share-"+info.ID, nil)
		return
	}

	tr := server.Locale(r.Context())
	ctx := components.WithBreadcrumb(r.Context(), [][2]string{
		{tr.Gettext("Bookmarks"), urls.AbsoluteURL(r, "/bookmarks").String()},
		{utils.ShortText(info.Title, 50), urls.AbsoluteURL(r, "/bookmarks", info.ID).String()},
		{tr.Gettext("Share by email")},
	})
	server.RenderComponent(w, r.WithContext(ctx), http.StatusOK, Views{}.shareByEmail(info))
}

func (h *viewsRouter) labelList(w http.ResponseWriter, r *http.Request) {
	server.RenderComponent(
		w, r, http.StatusOK,
		Views{}.labelList(getLabelList(r.Context())),
	)
}

func (h *viewsRouter) labelInfo(w http.ResponseWriter, r *http.Request) {
	bl := getBookmarkList(r.Context())
	label := getLabel(r.Context())

	if bl.Pagination.TotalCount == 0 {
		server.Status(w, r, http.StatusNotFound)
		return
	}

	// POST, update label name
	if r.Method == http.MethodPost {
		f := forms.BindAs[labelForm](r)

		if f.IsValid() {
			_, err := bookmarks.Bookmarks.RenameLabel(auth.GetUser(r.Context()), label, f.Name.Value())
			if err != nil {
				server.Err(w, r, err)
				return
			}

			redir := urls.AbsoluteURL(r, "/bookmarks/labels")
			redir.RawQuery = url.Values{"name": []string{f.Name.Value()}}.Encode()
			w.Header().Set("Location", redir.String())
			w.WriteHeader(http.StatusSeeOther)
			return
		}
		w.WriteHeader(http.StatusUnprocessableEntity)
	}

	isDeleted := tasks.DeleteLabelTask.IsRunning(fmt.Sprintf("%d@%s", auth.GetUser(r.Context()).ID, label))
	server.RenderComponent(w, r, http.StatusOK, Views{}.labelInfo(
		label, bl, isDeleted,
	))
}

func (h *viewsRouter) labelDelete(w http.ResponseWriter, r *http.Request) {
	bl := getBookmarkList(r.Context())
	label := getLabel(r.Context())

	if bl.Pagination.TotalCount == 0 {
		server.Status(w, r, http.StatusNotFound)
		return
	}

	f := forms.BindAs[labelDeleteForm](r)
	if err := f.trigger(auth.GetUser(r.Context()), label); err != nil {
		server.Err(w, r, err)
		return
	}

	// We can't use redirect here, since we must escape the label
	redir := urls.AbsoluteURL(r, "/bookmarks/labels")
	redir.RawQuery = url.Values{"name": []string{label}}.Encode()
	w.Header().Set("Location", redir.String())
	w.WriteHeader(http.StatusSeeOther)
}

func (h *viewsRouter) annotationList(w http.ResponseWriter, r *http.Request) {
	server.RenderComponent(
		w, r, http.StatusOK,
		Views{}.annotationList(getAnnotationList(r.Context())),
	)
}

func (h *publicViewsRouter) get(w http.ResponseWriter, r *http.Request) {
	// This uses custom error handlers so we can fail with [server.Status]
	// when we need to.
	// Status codes can be 404 or 410 (when expired).

	data := chi.URLParam(r, "id")
	id, expires, flags, err := bookmarks.DecodeID(data)
	if err != nil {
		server.Log(r).Warn("shared bookmark", slog.Any("err", err))
		server.Status(w, r, http.StatusNotFound)
		return
	}

	var item *dataset.Bookmark
	var user *users.User
	now := time.Now().UTC()
	expired := expires.Before(now)
	if rec, ok := bookmarks.Shares.Get(data); ok {
		if rec.Revoked || rec.IsExpired(now) {
			server.Status(w, r, http.StatusGone)
			return
		}
		if rec.AccessCode != "" {
			cookieName := sharePassCookieName(data)
			expected := sharePassCookieValue(data, rec.AccessCode)
			c, cErr := r.Cookie(cookieName)
			authed := cErr == nil && c.Value == expected
			errMsg := ""
			if !authed && r.Method == http.MethodPost {
				_ = r.ParseForm()
				input := strings.TrimSpace(r.FormValue("access_code"))
				if strings.EqualFold(input, rec.AccessCode) {
					http.SetCookie(w, &http.Cookie{
						Name:     cookieName,
						Value:    expected,
						Path:     "/",
						HttpOnly: true,
						SameSite: http.SameSiteLaxMode,
						MaxAge:   86400,
					})
					authed = true
				} else {
					errMsg = "访问码不正确，请重试。"
				}
			}
			if !authed {
				w.Header().Set("Content-Type", "text/html; charset=utf-8")
				w.WriteHeader(http.StatusOK)
				errHTML := ""
				if errMsg != "" {
					errHTML = `<p style="color:#d7191a;font-size:13px;margin:0 0 12px;">` + errMsg + `</p>`
				}
				_, _ = w.Write([]byte(`<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>输入访问码</title><style>body{font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;background:#f2f2f7;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;padding:16px}.card{background:#fff;border-radius:16px;padding:28px 24px;width:100%;max-width:340px;box-shadow:0 8px 30px rgba(0,0,0,.08);text-align:center}h1{font-size:18px;margin:0 0 8px;color:#111}p{font-size:13px;color:#666;margin:0 0 18px}input{width:100%;box-sizing:border-box;padding:12px 14px;border:1px solid #d1d1d6;border-radius:10px;font-size:16px;text-align:center;letter-spacing:.2em;margin-bottom:14px}button{width:100%;padding:12px;border:0;border-radius:10px;background:#007aff;color:#fff;font-size:15px;font-weight:600;cursor:pointer}</style></head><body><form class="card" method="post"><h1>该分享已加密</h1><p>请输入访问码以查看书签内容</p>` + errHTML + `<input type="text" name="access_code" placeholder="输入访问码" autofocus required><button type="submit">提取查看</button></form></body></html>`))
				return
			}
		}
		bookmarks.Shares.IncrementViews(data)
		expired = false
	}
	if expired {
		server.Status(w, r, http.StatusGone)
		return
	}

	var bu struct {
		User     *users.User         `db:"u"`
		Bookmark *bookmarks.Bookmark `db:"b"`
	}
	ds := bookmarks.Bookmarks.
		Query().
		Join(goqu.T(db.TableUser).As("u"), goqu.On(goqu.I("u.id").Eq(goqu.I("b.user_id")))).
		Where(
			goqu.I("b.id").Eq(id),
			goqu.I("b.state").Eq(bookmarks.StateLoaded),
		)
	found, err := ds.ScanStruct(&bu)

	if !found || err != nil {
		server.Status(w, r, http.StatusNotFound)
		return
	}

	// Notes and highlight flags
	ctx := converter.WithSharingFlags(r.Context(), converter.SharingFlag(flags))
	notes := []string{}

	if flags&byte(converter.SharingWithHighlights) > 0 {
		ctx = dataset.WithAnnotationTag(
			ctx,
			dataset.AnnotationTag,
			func(a *bookmarks.BookmarkAnnotation, n *html.Node, index, ln int) {
				dataset.AnnotationCallback(false)(a, n, index, ln)

				if flags&byte(converter.SharingWithNotes) > 0 && a.Note != "" && index+1 == ln {
					notes = append(notes, a.Note)
					link := dom.CreateElement("a")
					sup := dom.CreateElement("sup")
					sup.AppendChild(link)

					link.Attr = []html.Attribute{
						{Key: "id", Val: "noteref" + strconv.Itoa(len(notes))},
						{Key: "href", Val: "#note" + strconv.Itoa(len(notes))},
					}
					dom.AppendChild(link, dom.CreateTextNode(strconv.Itoa(len(notes))))
					n.Parent.InsertBefore(sup, n.NextSibling)
					n.Parent.InsertBefore(dom.CreateTextNode("\u00A0"), n.NextSibling)
				}
			},
		)
	} else {
		ctx = dataset.WithAnnotationTag(ctx, "", nil)
	}

	item = dataset.NewBookmark(ctx, bu.Bookmark)
	if err := item.SetEmbed(); err != nil {
		server.Err(w, r, err)
		return
	}
	user = bu.User

	w.Header().Add("readeck-original", item.URL)
	server.NewLink(item.URL).WithRel("original").Write(w)
	server.NewLink(item.URL).WithRel("cite-as").Write(w)
	server.WriteLastModified(w, r, bu.Bookmark)
	server.WriteEtag(w, r, bu.Bookmark)

	server.WithCaching(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var html io.Reader

		if html, err = item.GetArticle(); err != nil {
			server.Err(w, r, err)
			return
		}

		// Harden CSP
		policy := server.GetCSPHeader(r.Context())
		policy.Set("connect-src", csp.None)
		policy.Set("form-action", csp.None)

		// Relax CSP for video playback
		if item.Type == "video" && item.EmbedHostname != "" {
			policy.Add("frame-src", item.EmbedHostname)
		}

		policy.Write(w.Header())

		server.RenderComponent(w, r.WithContext(ctx), http.StatusOK, converter.PublicViews{}.Bookmark(user, item, notes, html))
	})).ServeHTTP(w, r)
}
