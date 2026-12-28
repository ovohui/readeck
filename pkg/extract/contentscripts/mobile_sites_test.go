// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package contentscripts

import (
	"testing"

	"github.com/jarcoal/httpmock"
	"github.com/stretchr/testify/require"

	"codeberg.org/readeck/readeck/pkg/extract"
	"codeberg.org/readeck/readeck/pkg/extract/meta"
)

func TestCoolapkFeedExtraction(t *testing.T) {
	assert := require.New(t)
	httpmock.Activate()
	defer httpmock.DeactivateAndReset()

	pageURL := "https://www.coolapk.com/feed/75803086?s=abc"
	page := `<!DOCTYPE html><html><head><title>酷安 - 发现科技新生活</title></head><body>
<div class="userinfo-name">酷友测试</div>
<div class="feed-message"><p>第一段图文分享<br>第二行细节说明</p></div>
<div class="message-image-group">
  <div class="message-image-item" style="overflow:hidden;width:31%;height:0;margin:1%;">
    <img class="message-image" src="//image.coolapk.com/feed/2026/1227/a.jpg.m.jpg">
  </div>
  <div class="message-image-item" style="overflow:hidden;width:31%;height:0;margin:1%;">
    <img class="message-image" src="https://image.coolapk.com/feed/2026/1227/b.png.s.jpg">
  </div>
</div>
</body></html>`
	httpmock.RegisterResponder("GET", pageURL, httpmock.NewStringResponder(200, page))

	ex, _ := extract.New(pageURL)
	ex.AddProcessors(
		LoadScripts(),
		ProcessDom("documentLoaded"),
		meta.ExtractMeta,
		meta.SetDropProperties,
	)
	ex.Run()
	assert.Empty(ex.Errors())

	html := string(ex.HTML)
	assert.Contains(html, `<article class="coolapk-feed">`)
	assert.Contains(html, "作者：酷友测试")
	assert.Contains(html, "第一段图文分享")
	assert.Contains(html, "第二行细节说明")
	assert.Contains(html, "https://image.coolapk.com/feed/2026/1227/a.jpg")
	assert.NotContains(html, ".m.jpg")
	assert.Contains(html, "https://image.coolapk.com/feed/2026/1227/b.png")
	assert.NotContains(html, ".s.jpg")
	assert.Equal("https://image.coolapk.com/feed/2026/1227/a.jpg", ex.Drop().Meta.LookupGet("graph.image"))
	assert.Equal([]string{"酷友测试"}, ex.Drop().Authors)
}

func TestTapTapMomentGalleryExtraction(t *testing.T) {
	assert := require.New(t)
	httpmock.Activate()
	defer httpmock.DeactivateAndReset()

	pageURL := "https://www.taptap.cn/moment/868123777299382562?share_id=7175cf5977dc"
	page := `<!DOCTYPE html><html><head>
<title>做饭烧菜小妙招～ - 小丸几的动态 - TapTap</title>
<script type="application/ld+json">{"@type":"SocialMediaPosting","headline":"做饭烧菜小妙招～ - 小丸几的动态 - TapTap","author":{"name":"小丸几"},"text":"中间有好几款糖醋汁调配比例。\n敲重点！"}</script>
</head><body>
<div class="finder-gallery__slide"><img class="tap-image" src="https://img2-tc.tapimg.com/moment/etag/img1.jpg/_tap_ugc.jpg" srcset="https://img2-tc.tapimg.com/moment/etag/img1.jpg/_tap_ugc.jpg 1x, https://img2-tc.tapimg.com/moment/etag/img1.jpg 2x" width="1080" height="1440" alt="图1"></div>
<div class="finder-gallery__slide"><img class="tap-image" src="https://img2-tc.tapimg.com/moment/etag/img2.jpg/_tap_ugc.jpg" srcset="https://img2-tc.tapimg.com/moment/etag/img2.jpg/_tap_ugc.jpg 1x, https://img2-tc.tapimg.com/moment/etag/img2.jpg 2x" width="1080" height="1440" alt="图2"></div>
<div class="finder-gallery__slide"><img class="tap-image" src="https://img2-tc.tapimg.com/moment/etag/img3.jpg/_tap_ugc.jpg" width="1080" height="1440" alt="图3"></div>
<div class="comment-list"><p>评论区干扰内容不应出现</p></div>
</body></html>`
	httpmock.RegisterResponder("GET", pageURL, httpmock.NewStringResponder(200, page))

	ex, _ := extract.New(pageURL)
	ex.AddProcessors(
		LoadScripts(),
		ProcessDom("documentLoaded"),
		meta.ExtractMeta,
		meta.SetDropProperties,
	)
	ex.Run()
	assert.Empty(ex.Errors())

	html := string(ex.HTML)
	assert.Contains(html, `<article class="taptap-moment">`)
	assert.Contains(html, "作者：小丸几")
	assert.Contains(html, "<p>中间有好几款糖醋汁调配比例。</p>")
	assert.Contains(html, "<p>敲重点！</p>")
	assert.Contains(html, "https://img2-tc.tapimg.com/moment/etag/img1.jpg")
	assert.Contains(html, "https://img2-tc.tapimg.com/moment/etag/img2.jpg")
	assert.Contains(html, "https://img2-tc.tapimg.com/moment/etag/img3.jpg")
	assert.NotContains(html, "/_tap_ugc.jpg")
	assert.NotContains(html, "评论区干扰内容不应出现")
	assert.Equal("做饭烧菜小妙招～", ex.Drop().Title)
	assert.Equal([]string{"小丸几"}, ex.Drop().Authors)
	assert.Equal("https://img2-tc.tapimg.com/moment/etag/img1.jpg", ex.Drop().Meta.LookupGet("graph.image"))
}

func TestBilibiliOpusCoverExtraction(t *testing.T) {
	assert := require.New(t)
	httpmock.Activate()
	defer httpmock.DeactivateAndReset()

	pageURL := "https://www.bilibili.com/opus/807718271319015528"
	page := `<!DOCTYPE html><html><head>
<title>僵尸毁灭工程萌新需要知道的那些事 - 哔哩哔哩</title>
</head><body>
<div class="opus-module-top">
  <div class="opus-module-top__album__cover">
    <img src="//i0.hdslb.com/bfs/article/992b4f5b784de294a2ee7ef1071262a0e8143316.jpg@1416w_798h_1c" class="b-img__inner">
  </div>
</div>
<div class="opus-module-title"><span class="opus-module-title__text">僵尸毁灭工程萌新需要知道的那些事</span></div>
<div class="opus-module-author__name">生存攻略UP</div>
<div class="opus-module-content">
  <p>萌新第一天最重要的事情是找武器和水源。</p>
  <p><img src="//i0.hdslb.com/bfs/article/body1.jpg@1192w.webp"></p>
</div>
</body></html>`
	httpmock.RegisterResponder("GET", pageURL, httpmock.NewStringResponder(200, page))

	ex, _ := extract.New(pageURL)
	ex.AddProcessors(
		LoadScripts(),
		ProcessDom("documentLoaded"),
		meta.ExtractMeta,
		meta.SetDropProperties,
	)
	ex.Run()
	assert.Empty(ex.Errors())

	html := string(ex.HTML)
	assert.Contains(html, `<article class="bili-opus">`)
	assert.Contains(html, "UP：生存攻略UP")
	assert.Contains(html, "https://i0.hdslb.com/bfs/article/992b4f5b784de294a2ee7ef1071262a0e8143316.jpg@1416w_798h_1c")
	assert.Contains(html, "https://i0.hdslb.com/bfs/article/body1.jpg@1192w.webp")
	assert.Contains(html, "萌新第一天最重要的事情是找武器和水源。")
	assert.Equal("僵尸毁灭工程萌新需要知道的那些事", ex.Drop().Title)
	assert.Equal([]string{"生存攻略UP"}, ex.Drop().Authors)
	assert.Equal("https://i0.hdslb.com/bfs/article/992b4f5b784de294a2ee7ef1071262a0e8143316.jpg@1416w_798h_1c", ex.Drop().Meta.LookupGet("graph.image"))
}
