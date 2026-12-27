// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package contents

import (
	"strings"
	"testing"

	"github.com/go-shiori/dom"
	"github.com/stretchr/testify/require"
	"golang.org/x/net/html"
)

func TestProtectUnlockedForumBlocks(t *testing.T) {
	raw := `<html><body><div id="postlist"><div class="showhide" id="hide_1"><p>这是回复可见解锁后的完整隐藏内容与资源链接。</p><img src="https://example.com/a.jpg"></div></div></body></html>`
	doc, err := html.Parse(strings.NewReader(raw))
	require.NoError(t, err)

	protectUnlockedForumBlocks(doc)
	require.Nil(t, dom.QuerySelector(doc, ".showhide"), "unlocked .showhide class should be stripped so readability keeps it")
	require.Contains(t, dom.TextContent(doc), "这是回复可见解锁后的完整隐藏内容与资源链接")
}

func TestRemoveEmbedsKeepsDirectVideo(t *testing.T) {
	raw := `<div><video src="https://cdn.example.com/demo.mp4" poster="https://cdn.example.com/poster.jpg"></video><video src="blob:https://example.com/123"></video><iframe src="https://ads.example.com"></iframe></div>`
	doc, err := html.Parse(strings.NewReader(raw))
	require.NoError(t, err)

	removeEmbeds(doc)
	videos := dom.GetElementsByTagName(doc, "video")
	require.Len(t, videos, 1)
	require.Equal(t, "https://cdn.example.com/demo.mp4", dom.GetAttribute(videos[0], "src"))
	require.Equal(t, "https://cdn.example.com/poster.jpg", dom.GetAttribute(videos[0], "poster"))
	require.Empty(t, dom.GetElementsByTagName(doc, "iframe"))
}
