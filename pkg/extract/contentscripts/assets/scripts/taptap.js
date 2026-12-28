// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

exports.priority = 10

/**
 * TapTap (taptap.cn / taptap.io) moment & forum topic pages.
 *
 * TapTap renders a split layout with a swipeable `.finder-gallery__slide` image
 * gallery separate from the post text, so go-readability keeps only the text
 * and drops images 2..N (leaving only the og:image cover).
 *
 * @returns {boolean}
 */
exports.isActive = function () {
  return /(^|\.)taptap\.(cn|io|com)$/.test($.domain)
}

function escapeHTML(s) {
  return String(s || "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
}

function normalizeURL(u) {
  u = String(u || "").trim()
  if (!u) return ""
  if (u.indexOf("//") === 0) return "https:" + u
  return u.replace(/^http:\/\//i, "https://")
}

function pickTapImage(img) {
  // Prefer the 2x original URL from srcset if present, otherwise strip /_tap_ugc.jpg
  var srcset = String(img.getAttribute("srcset") || "")
  if (srcset) {
    var parts = srcset.split(",")
    for (var i = parts.length - 1; i >= 0; i--) {
      var candidate = parts[i].trim().split(/\s+/)[0]
      if (candidate && /tapimg\.com\/moment\//i.test(candidate)) {
        return normalizeURL(candidate)
      }
    }
  }
  var src = normalizeURL(img.getAttribute("data-src") || img.getAttribute("src"))
  if (src) {
    return src.replace(/\/_tap_ugc\.jpg$/i, "")
  }
  return ""
}

function setMeta(doc, attr, key, content) {
  if (!content) return
  var nodes = doc.querySelectorAll("meta[" + attr + '="' + key + '"]')
  if (nodes && nodes.length > 0) {
    for (var i = 0; i < nodes.length; i++) {
      nodes[i].setAttribute("content", content)
    }
    return
  }
  var head = doc.querySelector("head")
  if (!head) return
  var meta = doc.createElement("meta")
  meta.setAttribute(attr, key)
  meta.setAttribute("content", content)
  head.appendChild(meta)
}

function readLDJson(doc) {
  var scripts = doc.querySelectorAll('script[type="application/ld+json"]')
  for (var i = 0; i < scripts.length; i++) {
    try {
      var obj = JSON.parse(scripts[i].textContent || "")
      if (obj && (obj.text || obj.articleBody || obj.headline)) {
        return obj
      }
    } catch (e) {
      // ignore invalid json-ld
    }
  }
  return null
}

function cleanTapTitle(raw) {
  return String(raw || "")
    .replace(/\s*[-_|]\s*TapTap\s*$/i, "")
    .replace(/\s*[-_|]\s*[^-_|]{1,30}的动态\s*$/, "")
    .trim()
}

exports.documentLoaded = function (document) {
  if ($.readability === false) {
    return
  }

  var path = String($.url).replace(/^https?:\/\/[^/]+/, "")
  if (!/^\/(?:moment|topic)\/\d+/i.test(path)) {
    return
  }

  var galleryImgs = document.querySelectorAll(
    ".finder-gallery__slide img.tap-image, .finder-gallery__image img, .moment-detail img, .bbcode-body img",
  )
  var ld = readLDJson(document)

  var images = []
  var seen = {}
  for (var i = 0; i < galleryImgs.length; i++) {
    var img = galleryImgs[i]
    var url = pickTapImage(img)
    if (!url || !/tapimg\.com/i.test(url)) continue
    if (/avatar|pendant|badge|emoji|icon/i.test(url)) continue
    var key = url.split("?")[0]
    if (seen[key]) continue
    seen[key] = true
    images.push({
      url: url,
      alt: img.getAttribute("alt") || "",
      w: img.getAttribute("width") || "",
      h: img.getAttribute("height") || "",
    })
  }

  var text = ""
  if (ld && (ld.text || ld.articleBody)) {
    text = String(ld.text || ld.articleBody).trim()
  }
  if (!text) {
    var rows = document.querySelectorAll(".tap-rich-content__wrapper .tap-rich-content__row")
    if (rows && rows.length > 0) {
      var rLines = []
      for (var r = 0; r < rows.length; r++) {
        var rt = String(rows[r].textContent || "").trim()
        if (rt) rLines.push(rt)
      }
      text = rLines.join("\n")
    }
  }
  if (!text) {
    var bodyEl = document.querySelector(
      '.tap-rich-content__wrapper, [itemprop="text"], .moment-detail__content, .bbcode-body, .tap-rich-text',
    )
    if (bodyEl) {
      text = String(bodyEl.textContent || "").trim()
    }
  }

  if (!text && images.length === 0) {
    return
  }

  var h1El = document.querySelector("h1.moment-head__title, h1")
  var title = cleanTapTitle((ld && ld.headline) || (h1El && h1El.textContent) || document.title || "")
  var author = ""
  if (ld && ld.author && ld.author.name) {
    author = String(ld.author.name).trim()
  }

  var parts = ['<article class="taptap-moment">']
  if (author) {
    parts.push('<p class="taptap-meta">作者：' + escapeHTML(author) + "</p>")
  }
  if (text) {
    var lines = text.replace(/\r\n/g, "\n").split(/\n+/)
    for (var k = 0; k < lines.length; k++) {
      var line = lines[k].trim()
      if (line) {
        parts.push("<p>" + escapeHTML(line) + "</p>")
      }
    }
  }
  for (var m = 0; m < images.length; m++) {
    var it = images[m]
    var attrs = 'src="' + escapeHTML(it.url) + '" alt="' + escapeHTML(it.alt || title) + '"'
    if (it.w && it.h) {
      attrs += ' width="' + escapeHTML(it.w) + '" height="' + escapeHTML(it.h) + '"'
    }
    parts.push("<figure><img " + attrs + "></figure>")
  }
  parts.push("</article>")

  var body = document.body
  if (!body) return
  body.innerHTML = parts.join("\n")

  if (title) {
    $.title = title
    setMeta(document, "property", "og:title", title)
  }
  if (author) {
    $.authors = [author]
  }
  if (images.length > 0) {
    setMeta(document, "property", "og:image", images[0].url)
  }
  setMeta(document, "name", "readeck:no-readability", "1")
}
