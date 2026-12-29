// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

exports.priority = 10

/**
 * Normalizes X (formerly Twitter) post pages into clean readable articles so
 * navigation chrome, login dialogs, sidebar trends and scattered action bars
 * are stripped out while tweet text, author handle, timestamp, quoted tweets,
 * images and video posters are preserved cleanly.
 *
 * @returns {boolean}
 */
exports.isActive = function () {
  return /(^|\.)(x|twitter)\.com$/.test($.domain)
}

/**
 * @param {string} s
 * @returns {string}
 */
function trim(s) {
  return String(s || "").replace(/^\s+|\s+$/g, "")
}

/**
 * @param {string} s
 * @returns {string}
 */
function escapeHTML(s) {
  return String(s || "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
}

/**
 * @param {Node} doc
 * @param {string} attr
 * @param {string} key
 * @param {string} content
 */
function setMeta(doc, attr, key, content) {
  if (!content) {
    return
  }
  var nodes = doc.querySelectorAll("meta[" + attr + '="' + key + '"]')
  if (nodes && nodes.length > 0) {
    for (var i = 0; i < nodes.length; i++) {
      nodes[i].setAttribute("content", content)
    }
    return
  }
  var head = doc.querySelector("head")
  if (!head) {
    return
  }
  var meta = doc.createElement("meta")
  meta.setAttribute(attr, key)
  meta.setAttribute("content", content)
  head.appendChild(meta)
}

/**
 * @param {Node} document
 */
exports.documentLoaded = function (document) {
  // Remove obvious UI chrome that confuses readability when X pages are saved
  // via the browser extension or mobile capture WebView.
  var noiseSelectors = [
    "nav",
    "header",
    '[data-testid="sidebarColumn"]',
    '[data-testid="BottomBar"]',
    '[data-testid="TopNavBar"]',
    '[data-testid="sheetDialog"]',
    '[role="tablist"]',
    '[data-testid="reply"]',
    '[data-testid="retweet"]',
    '[data-testid="like"]',
    '[data-testid="bookmark"]',
    '[aria-label="Share post"]',
  ]
  for (var n = 0; n < noiseSelectors.length; n++) {
    var bad = document.querySelectorAll(noiseSelectors[n])
    for (var j = 0; j < bad.length; j++) {
      if (bad[j].parentNode) {
        bad[j].parentNode.removeChild(bad[j])
      }
    }
  }

  var articles = document.querySelectorAll('article[data-testid="tweet"], article')
  if (!articles || articles.length === 0) {
    return
  }

  var parts = ['<article class="x-thread">']
  var firstCover = ""
  var firstTitle = ""
  var firstDesc = ""

  for (var i = 0; i < articles.length; i++) {
    var art = articles[i]
    var userEl = art.querySelector('[data-testid="User-Name"]')
    var author = userEl ? trim(userEl.textContent).replace(/\s+/g, " ") : ""
    var timeEl = art.querySelector("time")
    var timeText = timeEl ? trim(timeEl.textContent) : ""
    var timeAttr = timeEl ? trim(timeEl.getAttribute("datetime") || "") : ""
    var textEl = art.querySelector('[data-testid="tweetText"]')
    var text = textEl ? trim(textEl.textContent) : ""

    if (!text && !art.querySelector('img[src*="pbs.twimg.com/media"], video')) {
      continue
    }

    parts.push('<section class="x-tweet">')
    var meta = []
    if (author) {
      meta.push(author)
    }
    if (timeText || timeAttr) {
      meta.push(timeText || timeAttr)
    }
    if (meta.length > 0) {
      parts.push('<p class="x-tweet-meta">' + escapeHTML(meta.join(" · ")) + "</p>")
    }

    if (text) {
      if (!firstDesc) {
        firstDesc = text
      }
      var lines = text.split(/\n+/)
      for (var l = 0; l < lines.length; l++) {
        var line = trim(lines[l])
        if (line) {
          parts.push("<p>" + escapeHTML(line) + "</p>")
        }
      }
    }

    var imgs = art.querySelectorAll('img[src*="pbs.twimg.com/media"]')
    for (var m = 0; m < imgs.length; m++) {
      var src = trim(imgs[m].getAttribute("src") || "")
      if (!src) {
        continue
      }
      // Prefer the high-resolution version on pbs.twimg.com when possible.
      if (src.indexOf("name=") >= 0) {
        src = src.replace(/name=[^&]+/, "name=large")
      }
      if (!firstCover) {
        firstCover = src
      }
      parts.push('<figure class="x-tweet-media"><img src="' + escapeHTML(src) + '" alt=""></figure>')
    }

    var videos = art.querySelectorAll("video")
    for (var v = 0; v < videos.length; v++) {
      var vsrc = trim(videos[v].getAttribute("src") || "")
      var poster = trim(videos[v].getAttribute("poster") || "")
      if (poster && !firstCover) {
        firstCover = poster
      }
      if (vsrc && /^https?:\/\//.test(vsrc)) {
        var vAttrs = ' src="' + escapeHTML(vsrc) + '" controls playsinline preload="metadata"'
        if (poster) {
          vAttrs += ' poster="' + escapeHTML(poster) + '"'
        }
        parts.push('<figure class="x-tweet-media"><video' + vAttrs + "></video></figure>")
      } else if (poster) {
        parts.push('<figure class="x-tweet-media"><img src="' + escapeHTML(poster) + '" alt=""></figure>')
      }
    }

    parts.push("</section>")

    if (!firstTitle && author) {
      firstTitle = author + (firstDesc ? ": " + firstDesc.slice(0, 60) : "")
    }
  }

  parts.push("</article>")

  if (parts.length <= 2) {
    return
  }

  var body = document.body
  if (!body) {
    return
  }
  body.innerHTML = parts.join("")

  if (firstTitle) {
    setMeta(document, "property", "og:title", firstTitle)
    $.title = firstTitle
  }
  if (firstDesc) {
    setMeta(document, "property", "og:description", firstDesc.replace(/\n+/g, " "))
  }
  if (firstCover) {
    setMeta(document, "property", "og:image", firstCover)
    setMeta(document, "name", "twitter:image", firstCover)
  }
  setMeta(document, "name", "readeck:keep-content", "1")
}
