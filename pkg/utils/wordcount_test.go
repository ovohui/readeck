// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package utils

import "testing"

func TestCountWords(t *testing.T) {
	cases := []struct {
		name string
		in   string
		want int
	}{
		{"empty", "", 0},
		{"punctuation_only", "，。！？ — …", 0},
		{"english_sentence", "Readeck saves web articles for offline reading.", 7},
		{"contraction_and_hyphen", "Don't re-encode well-formed H264 streams", 5},
		{"pure_chinese", "热爱开源技术的你，欢迎一起研究前沿技术。", 18},
		{"mixed_cjk_latin", "使用 yt-dlp 下载 B站 1080p 视频到 Obsidian 笔记", 14},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if got := CountWords(tc.in); got != tc.want {
				t.Fatalf("CountWords(%q) = %d, want %d", tc.in, got, tc.want)
			}
		})
	}
}
