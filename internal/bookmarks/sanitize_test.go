// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package bookmarks

import (
	"strings"
	"testing"
)

func TestSanitizeArticleHTML(t *testing.T) {
	raw := `
		<article class="xhs-note">
			<h2>测试标题</h2>
			<p onclick="alert(1)">第一段正文，包含<a href="javascript:alert(2)">恶意链接</a>和<a href="https://example.com">正常链接</a>。</p>
			<script>fetch('/api/sitecookies')</script>
			<iframe src="https://evil.example/frame"></iframe>
			<figure>
				<img src="./_resources/pic.jpg" onerror="alert(3)" width="800" height="600">
			</figure>
			<video controls="" playsinline="" preload="metadata" poster="./_resources/cover.jpg" src="./_resources/video.mp4"></video>
		</article>
	`

	clean, text := SanitizeArticleHTML(raw)

	for _, forbidden := range []string{"<script", "<iframe", "onclick", "onerror", "javascript:"} {
		if strings.Contains(strings.ToLower(clean), forbidden) {
			t.Fatalf("sanitized HTML still contains %q:\n%s", forbidden, clean)
		}
	}

	for _, expected := range []string{
		`src="./_resources/pic.jpg"`,
		`<video`,
		`src="./_resources/video.mp4"`,
		`poster="./_resources/cover.jpg"`,
		`href="https://example.com"`,
	} {
		if !strings.Contains(clean, expected) {
			t.Fatalf("sanitized HTML missing %q:\n%s", expected, clean)
		}
	}

	if !strings.Contains(text, "测试标题") || !strings.Contains(text, "第一段正文") {
		t.Fatalf("unexpected extracted plain text: %q", text)
	}
	if strings.Contains(text, "fetch") {
		t.Fatalf("script body leaked into plain text: %q", text)
	}
}
