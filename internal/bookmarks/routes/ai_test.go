// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes

import (
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"codeberg.org/readeck/readeck/internal/ai"
	"codeberg.org/readeck/readeck/internal/bookmarks"
	"codeberg.org/readeck/readeck/internal/bookmarks/dataset"
)

func TestBuildAIOutlineKeepsImages(t *testing.T) {
	outline, images := buildAIOutline(`<section><p>第一段</p><figure><img src="/bm/x/a.gif" alt="动图" width="400" height="300"></figure><p>第二段</p></section>`)
	require.Len(t, images, 1)
	assert.Equal(t, "/bm/x/a.gif", images[0].URL)
	assert.Contains(t, outline, "第一段")
	assert.Contains(t, outline, "[IMG 0]")
	assert.Contains(t, outline, "第二段")
}

func TestRenderAIBlocksKeepsOmittedPictures(t *testing.T) {
	images := []ai.Image{
		{URL: "/bm/x/a.gif", Alt: "a"},
		{URL: "/bm/x/b.jpg", Alt: "b"},
	}
	body := renderAIBlocks([]ai.Block{
		{Type: "p", Text: "保留的正文"},
		{Type: "img", Index: 0},
	}, images)

	assert.Contains(t, body, "保留的正文")
	assert.Equal(t, 2, strings.Count(body, "<img"))
	assert.Contains(t, body, "/bm/x/b.jpg")
}

func TestArticleTagsFilterNoise(t *testing.T) {
	item := &dataset.Bookmark{
		Labels: []string{"自定义标签"},
		Bookmark: &bookmarks.Bookmark{
			Text: "正文 #美食探店# 参考 #239）颜色 #fff 和 #1a2b3c，还有 https://example.com/page#section 以及 #Go语言 #2025年度总结",
		},
	}
	got := articleTags(item)
	for _, want := range []string{"自定义标签", "美食探店", "Go语言", "2025年度总结"} {
		assert.Contains(t, got, want)
	}
	for _, bad := range []string{"239", "239）", "fff", "1a2b3c", "section"} {
		assert.NotContains(t, got, bad)
	}
}
