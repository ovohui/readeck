// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

exports.priority = 10

/**
 * Coolapk (酷安) feed / dynamic pages.
 *
 * A Coolapk feed puts a short caption in `.feed-message` and all pictures in
 * `.message-image-group` with `height: 0` wrapper divs. go-readability drops
 * the short text and zero-height image grid, leaving an empty archive.
 *
 * @returns {boolean}
 */
exports.isActive = function () {
  return /(^|\.)coolapk\.com$/.test($.domain)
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

exports.documentLoaded = function (document) {
  if ($.readability === false) {
    return
  }

  var msgEl = document.querySelector(".feed-message")
  var imgNodes = document.querySelectorAll(".message-image-group img.message-image, img.message-image")
  if (!msgEl && (!imgNodes || imgNodes.length === 0)) {
    return
  }

  var authorEl = document.querySelector(".userinfo-name, .feed-author-name, .user-name")
  var author = authorEl ? String(authorEl.textContent || "").trim() : ""
  var rawText = msgEl ? String(msgEl.textContent || "").trim() : ""

  var title = rawText.replace(/\s+/g, " ").trim()
  if (title.length > 50) {
    title = title.substring(0, 50) + "…"
  }
  if (!title) {
    title = String(document.title || "").replace(/\s*[-_|]\s*酷安\s*$/, "").trim()
  }

  var parts = ['<article class="coolapk-feed">']
  if (author) {
    parts.push('<p class="coolapk-meta">作者：' + escapeHTML(author) + "</p>")
  }
  if (rawText) {
    var lines = rawText.replace(/\r\n/g, "\n").split(/\n+/)
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].trim()
      if (line) {
        parts.push("<p>" + escapeHTML(line) + "</p>")
      }
    }
  }

  var seen = {}
  var firstImg = ""
  for (var j = 0; j < imgNodes.length; j++) {
    var el = imgNodes[j]
    var src = normalizeURL(el.getAttribute("data-original") || el.getAttribute("data-src") || el.getAttribute("src"))
    if (!src || seen[src]) continue
    // Strip Coolapk's small thumbnail suffix (.m.jpg / .s.jpg) to get the crisp image.
    var fullSrc = src.replace(/\.(?:m|s|xs)\.jpg$/i, "")
    if (!/\.(?:jpe?g|png|gif|webp)$/i.test(fullSrc)) {
      fullSrc = src
    }
    seen[src] = true
    if (!firstImg) firstImg = fullSrc
    parts.push('<figure><img src="' + escapeHTML(fullSrc) + '" alt="' + escapeHTML(title) + '"></figure>')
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
  if (rawText) {
    setMeta(document, "property", "og:description", rawText.substring(0, 280))
    setMeta(document, "name", "description", rawText.substring(0, 280))
  }
  if (firstImg) {
    setMeta(document, "property", "og:image", firstImg)
  }
  setMeta(document, "name", "readeck:no-readability", "1")
}
