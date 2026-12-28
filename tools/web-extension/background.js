// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only
//
// Service worker: 后台剪藏与图片转 data URL。
// 全部抓页、内嵌与上传都在 Service Worker 中执行，用户点击保存后立刻关闭弹窗或切换标签页也不会中断。

const MAX_SIZE = 32 * 1024 * 1024
const ByteView = globalThis["Uint8" + "Array"]

function toBase64(buffer) {
  const bytes = new ByteView(buffer)
  let binary = ""
  const chunk = 0x8000
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk))
  }
  return btoa(binary)
}

async function setTaskStatus(state, text, url) {
  await chrome.storage.local.set({
    lastTask: {
      state,
      text,
      url: url || "",
      updatedAt: Date.now(),
    },
  })
  try {
    if (state === "running") {
      await chrome.action.setBadgeBackgroundColor({color: "#0b8fae"})
      await chrome.action.setBadgeText({text: "..."})
    } else if (state === "ok") {
      await chrome.action.setBadgeBackgroundColor({color: "#15803d"})
      await chrome.action.setBadgeText({text: "OK"})
      setTimeout(() => {
        chrome.action.setBadgeText({text: ""}).catch(() => {})
      }, 5000)
    } else if (state === "err") {
      await chrome.action.setBadgeBackgroundColor({color: "#b91c1c"})
      await chrome.action.setBadgeText({text: "ERR"})
    }
  } catch (e) {
    // ignore badge errors
  }
}

async function xhsProbe() {
  const out = {note: null}
  const slimImage = (item) => {
    if (!item) return null
    return {
      urlDefault: item.urlDefault,
      urlPre: item.urlPre,
      infoList: item.infoList,
      width: item.width,
      height: item.height,
    }
  }
  try {
    const state = window.__INITIAL_STATE__
    const map = state && state.note && state.note.noteDetailMap
    if (map) {
      const hit = (location.pathname.match(/\/(?:explore|discovery\/item)\/([0-9a-zA-Z]+)/) || [])[1]
      let note = hit && map[hit] && map[hit].note
      if (!note) {
        const keys = Object.keys(map)
        if (keys.length === 1 && map[keys[0]] && map[keys[0]].note) {
          note = map[keys[0]].note
        }
      }
      if (note) {
        out.note = {
          type: note.type,
          title: note.title,
          desc: note.desc,
          time: note.time,
          ipLocation: note.ipLocation,
          user: note.user ? {nickname: note.user.nickname} : null,
          imageList: (note.imageList || []).map(slimImage),
        }
      }
    }
  } catch (e) {
    // fall back to DOM
  }
  return out
}

async function capturePage(opts) {
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
  const isXhs = /(^|\.)xiaohongshu\.com$/i.test(location.hostname)
  const isYouTube = /(^|\.)youtube\.com$/i.test(location.hostname) || /^youtu\.be$/i.test(location.hostname)
  const isTieba = /(^|\.)tieba\.baidu\.com$/i.test(location.hostname)
  let titleOverride = ""
  let skipReadability = !!opts.keepFull
  let keepMediaContent = !!opts.keepFull
  const inlineStats = {inlined: 0, skipped: 0}

  function cleanTitle(raw) {
    let t = String(raw || "").trim()
    if (!t) return t
    const banner = t.match(/^[(\[（【][^)\]）】]{1,60}[)\]）】]\s*/)
    if (banner) {
      const inner = banner[0].replace(/[()[\]（）【】\s]/g, "")
      const rest = t.slice(banner[0].length).trim()
      const digits = (inner.match(/\d/g) || []).length
      const named = /私信|消息|未读|通知|条新|inbox|unread|messages|notifications/i.test(inner)
      const bare = digits > 0 && digits <= 3 && /^[\d+/,.kK百千万]*$/.test(inner)
      if (rest && (named || bare)) t = rest
    }
    for (let i = 0; i < 2; i++) {
      const m = t.match(/^(.+?)(?:\s+[-–—]\s*|\s*[_|·]\s*)([^-–—|_·\s]{1,20})$/)
      if (!m) break
      if (/[.。,，!！?？:：;；]/.test(m[2]) || m[2].length * 2 > t.length) break
      t = m[1].trim()
    }
    const labels = [
      "哔哩哔哩", "bilibili", "财新网", "界面新闻", "网易政务", "澎湃新闻",
      "中国政库", "the paper", "oschina", "ithome", "少数派", "什么值得买",
      "36氪", "虎扑社区", "开源中国", "腾讯新闻", "微信公众平台", "小红书",
      "smzdm", "sspai", "infoq", "cnblogs", "juejin", "douban", "hupu",
    ]
    for (let pass = 0; pass < 3; pass++) {
      const lower = t.toLowerCase()
      let best = -1
      for (const label of labels) {
        const at = lower.lastIndexOf(label)
        if (at <= best) continue
        const prev = t[at - 1] || ""
        const after = t.slice(at + label.length)
        if (!/[\s_|·\-–—:]/.test(prev)) continue
        if (after && !/^[\s_|·\-–—:]/.test(after)) continue
        if (Array.from(after).length > 48) continue
        best = at
      }
      if (best <= 0) break
      t = t.slice(0, best).replace(/[\s_|·\-–—:]+$/, "").trim()
    }
    return t.trim()
  }

  if (document.readyState !== "complete") {
    await Promise.race([
      new Promise((resolve) => window.addEventListener("load", resolve, {once: true})),
      sleep(4000),
    ])
  }

  // Expand safe folded content buttons before scrolling.
  if (opts.scroll && !isXhs && !isYouTube) {
    const expandRe = /^(展开全文|阅读全文|展开阅读全文|查看全部|展开剩余|显示全部|点击展开|Read more|Show more)$/i
    const denyRe = /登录|注册|下载|购买|回复|评论|App|关注|打开/i
    document.querySelectorAll("button, span[role='button'], div[role='button']").forEach((btn) => {
      const txt = (btn.textContent || "").trim()
      if (!txt || txt.length > 16 || denyRe.test(txt)) return
      if (expandRe.test(txt) && !btn.closest("a[href]")) {
        try {
          btn.click()
        } catch (e) {}
      }
    })
    await sleep(300)
  }

  if (opts.scroll && !isXhs && !isYouTube) {
    const step = Math.max(Math.floor(window.innerHeight * 0.8), 600)
    const max = Math.min(document.body.scrollHeight, 120000)
    for (let y = 0; y < max; y += step) {
      window.scrollTo(0, y)
      await sleep(70)
    }
    window.scrollTo(0, 0)
    await sleep(900)
  }

  if (!isXhs && !isYouTube) {
    const pending = Array.from(document.images)
      .filter((img) => !img.complete)
      .map(
        (img) =>
          new Promise((resolve) => {
            img.addEventListener("load", resolve, {once: true})
            img.addEventListener("error", resolve, {once: true})
          }),
      )
    await Promise.race([Promise.all(pending), sleep(5000)])
  }

  const escapeHTML = (s) =>
    String(s == null ? "" : s)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")

  const toDataURL = async (url) => {
    try {
      const rsp = await fetch(url, {
        credentials: "include",
        cache: "force-cache",
        headers: {Accept: "image/gif,image/png,image/jpeg,image/*;q=0.8"},
      })
      if (rsp.ok) {
        const blob = await rsp.blob()
        if (blob.size <= 32 * 1024 * 1024) {
          return await new Promise((resolve, reject) => {
            const fr = new FileReader()
            fr.onload = () => resolve(fr.result)
            fr.onerror = reject
            fr.readAsDataURL(blob)
          })
        }
      }
    } catch (e) {}

    const resp = await chrome.runtime.sendMessage({
      type: "fetchDataURL",
      url,
      referrer: location.href,
    })
    if (!resp || !resp.dataURL) {
      throw new Error(resp && resp.error ? resp.error : "image fetch failed")
    }
    return resp.dataURL
  }

  const lazyImageAttrs = [
    "data-src", "data-original", "data-lazy-src", "data-lazy",
    "data-actualsrc", "data-actual-src", "data-real-src", "data-echo",
    "data-tb-lazyload", "bpic", "origin_src", "data-file",
    "file", "zoomfile",
  ]

  const resolveImageURL = (el) => {
    const src = el.getAttribute("src") || ""
    if (/^data:/i.test(src)) return src
    const absolute = (v) => {
      try {
        return new URL(v, location.href).href
      } catch (e) {
        return ""
      }
    }
    for (const attr of lazyImageAttrs) {
      const v = el.getAttribute(attr)
      if (v && !/^data:/i.test(v)) return absolute(v)
    }
    return src ? absolute(src) : ""
  }

  const MAX_INLINE_SINGLE = 5 * 1024 * 1024
  const MAX_INLINE_TOTAL = 15 * 1024 * 1024

  const inlineImages = async (root) => {
    const nodes = Array.from(root.querySelectorAll("img"))
    let totalBytes = 0
    let index = 0
    const worker = async () => {
      while (index < nodes.length) {
        const el = nodes[index++]
        const src = resolveImageURL(el)
        if (!src) continue
        if (/^data:/i.test(src)) {
          el.setAttribute("src", src)
        } else if (totalBytes >= MAX_INLINE_TOTAL) {
          el.setAttribute("src", src)
          inlineStats.skipped++
        } else {
          try {
            const dataURL = await toDataURL(src)
            const approxBytes = dataURL.length
            if (approxBytes > MAX_INLINE_SINGLE || totalBytes + approxBytes > MAX_INLINE_TOTAL) {
              el.setAttribute("src", src)
              inlineStats.skipped++
            } else {
              totalBytes += approxBytes
              el.setAttribute("data-readeck-orig-src", src)
              el.setAttribute("src", dataURL)
              inlineStats.inlined++
            }
          } catch (e) {
            el.setAttribute("src", src)
            inlineStats.skipped++
          }
        }
        for (const attr of lazyImageAttrs) el.removeAttribute(attr)
        el.removeAttribute("srcset")
      }
    }
    await Promise.all([worker(), worker(), worker(), worker()])
    root.querySelectorAll("picture source").forEach((s) => s.remove())
  }

  // --- Xiaohongshu ---
  const secureURL = (u) => String(u || "").replace(/^http:\/\//i, "https://")
  const bestImageURL = (item) => {
    if (!item) return ""
    if (item.urlDefault) return secureURL(item.urlDefault)
    if (item.urlPre) return secureURL(item.urlPre)
    const list = item.infoList || []
    for (let i = 0; i < list.length; i++) {
      if (list[i] && list[i].url) return secureURL(list[i].url)
    }
    return ""
  }
  const xhsIsVideoNote = (note) => {
    if (note && /^video/i.test(String(note.type || ""))) return true
    const meta = document.querySelector('meta[property="og:type"]')
    return !!meta && /video/i.test(meta.getAttribute("content") || "")
  }
  const markVideoCover = (img) => {
    const src = img.getAttribute("src") || ""
    if (!/^https?:/i.test(src)) return
    const params = new URLSearchParams()
    params.set("src", location.href)
    params.set("w", img.getAttribute("width") || "0")
    params.set("h", img.getAttribute("height") || "0")
    img.setAttribute("data-iframe-params", params.toString())
    img.setAttribute("poster", src)
  }
  const pad = (n) => (n < 10 ? "0" + n : String(n))
  const formatTime = (ms) => {
    const t = Number(ms)
    if (!t || !isFinite(t)) return ""
    const d = new Date(t + 8 * 3600 * 1000)
    return d.getUTCFullYear() + "-" + pad(d.getUTCMonth() + 1) + "-" + pad(d.getUTCDate()) + " " + pad(d.getUTCHours()) + ":" + pad(d.getUTCMinutes())
  }

  if (isXhs) {
    const note = (opts.xhs && opts.xhs.note) || null
    let root = null
    let xhsTitle = ""
    if (note) {
      xhsTitle = (note.title || "").trim() || cleanTitle(document.title)
      root = document.createElement("article")
      root.className = "xhs-note"
      if (xhsTitle) {
        const h1 = document.createElement("h1")
        h1.textContent = xhsTitle
        root.appendChild(h1)
      }
      const meta = []
      if (note.user && note.user.nickname) meta.push("作者：" + note.user.nickname)
      const when = formatTime(note.time)
      if (when) meta.push(when)
      if (note.ipLocation) meta.push(note.ipLocation)
      if (meta.length) {
        const p = document.createElement("p")
        p.className = "xhs-meta"
        p.textContent = meta.join(" · ")
        root.appendChild(p)
      }
      String(note.desc || "").replace(/\[话题\]#/g, "").trim().split(/\n+/).forEach((line) => {
        const text = line.trim()
        if (!text) return
        const p = document.createElement("p")
        p.textContent = text
        root.appendChild(p)
      })
      const images = note.imageList || []
      const videoNote = xhsIsVideoNote(note)
      for (let i = 0; i < images.length; i++) {
        const url = bestImageURL(images[i])
        if (!url) continue
        const fig = document.createElement("figure")
        const img = document.createElement("img")
        img.setAttribute("src", url)
        img.setAttribute("alt", xhsTitle)
        if (images[i].width && images[i].height) {
          img.setAttribute("width", images[i].width)
          img.setAttribute("height", images[i].height)
        }
        fig.appendChild(img)
        root.appendChild(fig)
        if (videoNote && i === 0) markVideoCover(img)
      }
    }
    if (root && root.querySelector("img")) {
      if (opts.inline) await inlineImages(root)
      return {
        html:
          '<!DOCTYPE html>\n<html><head><meta charset="utf-8">' +
          '<meta name="readeck:keep-content" content="1">' +
          '<meta name="readeck:no-readability" content="1">' +
          "<title>" + escapeHTML(xhsTitle) + "</title></head><body>" +
          root.outerHTML +
          "</body></html>",
        url: location.href,
        title: xhsTitle,
        stats: inlineStats,
      }
    }
  }

  // --- YouTube ---
  if (isYouTube) {
    let vid = ""
    try {
      const u = new URL(location.href)
      if (/^youtu\.be$/i.test(u.hostname)) {
        vid = u.pathname.replace(/^\/+/, "").split("/")[0] || ""
      } else {
        vid = u.searchParams.get("v") || (u.pathname.match(/^\/(?:shorts|embed|live|v)\/([a-zA-Z0-9_-]{6,})/) || [])[1] || ""
      }
    } catch (e) {}
    if (vid) {
      const watchURL = "https://www.youtube.com/watch?v=" + vid
      const coverURL = "https://i.ytimg.com/vi/" + vid + "/hqdefault.jpg"
      const h1 = document.querySelector("h1.ytd-watch-metadata yt-formatted-string, ytd-watch-metadata h1, h1")
      const ytTitle = (h1 && h1.textContent ? h1.textContent.trim() : "") || cleanTitle(document.title.replace(/\s*-\s*YouTube\s*$/i, ""))
      const channelEl = document.querySelector("ytd-channel-name a, #owner #channel-name a")
      const channel = channelEl ? (channelEl.textContent || "").trim() : ""
      const descEl = document.querySelector("ytd-text-inline-expander #expanded, ytd-text-inline-expander, #description-inline-expander")
      const descText = descEl ? (descEl.innerText || descEl.textContent || "").trim() : ""

      const root = document.createElement("article")
      root.className = "yt-video"
      const fig = document.createElement("figure")
      const img = document.createElement("img")
      img.setAttribute("src", coverURL)
      img.setAttribute("poster", coverURL)
      img.setAttribute("alt", ytTitle)
      img.setAttribute("width", "1280")
      img.setAttribute("height", "720")
      img.setAttribute("data-iframe-params", "src=" + encodeURIComponent(watchURL) + "&w=1280&h=720")
      fig.appendChild(img)
      root.appendChild(fig)
      if (channel) {
        const p = document.createElement("p")
        p.className = "yt-meta"
        p.textContent = channel
        root.appendChild(p)
      }
      if (descText) {
        descText.split(/\n+/).forEach((line) => {
          const t = line.trim()
          if (!t) return
          const p = document.createElement("p")
          p.textContent = t
          root.appendChild(p)
        })
      }
      return {
        html:
          '<!DOCTYPE html>\n<html><head><meta charset="utf-8">' +
          '<meta name="readeck:keep-content" content="1">' +
          '<meta name="readeck:no-readability" content="1">' +
          '<meta property="og:type" content="video.other">' +
          '<meta property="og:image" content="' + escapeHTML(coverURL) + '">' +
          "<title>" + escapeHTML(ytTitle) + "</title></head><body>" +
          root.outerHTML +
          "</body></html>",
        url: watchURL,
        title: ytTitle || cleanTitle(document.title),
        stats: inlineStats,
      }
    }
  }

  // --- Baidu Tieba: keep ONLY the main post (floor 1 / OP), exclude comment replies ---
  if (isTieba) {
    const firstPost = document.querySelector(".l_post, .j_l_post")
    const contentEl = firstPost && firstPost.querySelector(".d_post_content.j_d_post_content, .d_post_content")
    if (contentEl) {
      const titleEl = document.querySelector(".core_title_txt, h1, h3")
      const tbTitle = (titleEl && titleEl.textContent ? titleEl.textContent.trim() : "") || cleanTitle(document.title)
      const root = document.createElement("article")
      root.className = "tieba-thread"
      const authorEl = firstPost.querySelector(".p_author_name")
      const author = authorEl ? (authorEl.textContent || "").trim() : ""
      if (author) {
        const p = document.createElement("p")
        p.textContent = "作者：" + author
        root.appendChild(p)
      }
      const contentClone = contentEl.cloneNode(true)
      contentClone.querySelectorAll("script, style, .share_btn_wrapper, .post_bubble_top, .post_bubble_bottom, .core_reply, .lzl_cnt").forEach((n) => n.remove())
      contentClone.querySelectorAll("img").forEach((img) => {
        const real = resolveImageURL(img)
        if (real) img.setAttribute("src", real)
      })
      root.appendChild(contentClone)
      if (opts.inline) await inlineImages(root)
      return {
        html:
          '<!DOCTYPE html>\n<html><head><meta charset="utf-8">' +
          '<meta name="readeck:no-readability" content="1">' +
          "<title>" + escapeHTML(tbTitle) + "</title></head><body>" +
          root.outerHTML +
          "</body></html>",
        url: location.href,
        title: tbTitle,
        stats: inlineStats,
      }
    }
  }

  // --- Generic page ---
  const clone = document.documentElement.cloneNode(true)
  clone.querySelectorAll("script:not([type='application/ld+json']), link[rel='preload'], link[rel='modulepreload'], link[rel='manifest']").forEach((el) => el.remove())
  clone.querySelectorAll("[loading='lazy']").forEach((el) => el.removeAttribute("loading"))
  clone.querySelectorAll("img[srcset]").forEach((el) => {
    const ss = String(el.getAttribute("srcset") || "")
    const parts = ss.split(",")
    const last = parts.length ? parts[parts.length - 1].trim().split(/\s+/)[0] : ""
    if (last && /tapimg\.com\/moment\//i.test(last)) {
      el.setAttribute("src", last)
    }
    el.removeAttribute("srcset")
  })

  // Discuz forum: keep ONLY the main post (floor 1) + its unlocked .showhide blocks; strip comment replies!
  const firstDiscuz = clone.querySelector("td.t_f, div.t_f, [id^='postmessage_']")
  if (firstDiscuz && clone.querySelector("#postlist, .plhin, .showhide")) {
    const forumArticle = document.createElement("article")
    forumArticle.className = "forum-thread"
    const postClone = firstDiscuz.cloneNode(true)
    postClone.querySelectorAll(".jammer, font.jammer, span[style*='display:none'], .aimg_tip, .attach_nopermission").forEach((n) => n.remove())
    postClone.querySelectorAll(".showhide, [class*='showhide']").forEach((n) => {
      n.removeAttribute("class")
      n.removeAttribute("id")
    })
    forumArticle.appendChild(postClone)
    const bodyEl = clone.querySelector("body")
    if (bodyEl) {
      bodyEl.innerHTML = ""
      bodyEl.appendChild(forumArticle)
    }
    skipReadability = true
  } else {
    // Strip common comment sections on generic forums/blogs so replies are not saved into the article.
    clone
      .querySelectorAll("#comments, .comments, .comment-list, .comments-area, .reply-list, .Comments-container, [data-testid='comments']")
      .forEach((n) => n.remove())
  }

  const lazyAttrs = [
    "data-src", "data-original", "data-lazy-src", "data-lazy",
    "data-actualsrc", "data-actual-src", "data-tb-lazyload",
    "bpic", "origin_src", "data-url", "file", "zoomfile",
  ]
  clone.querySelectorAll("img, source, video").forEach((el) => {
    if (!el.getAttribute("src") || /^data:image\/(gif|svg)/i.test(el.getAttribute("src") || "")) {
      for (const attr of lazyAttrs) {
        const v = el.getAttribute(attr)
        if (v) {
          el.setAttribute("src", v)
          break
        }
      }
    }
    el.removeAttribute("loading")
  })

  const restoreOriginal = (url) =>
    url.replace(/(\.(?:gif|png|jpe?g|bmp|webp)(?:@[^/]*?)?)\.webp$/i, "$1")
  clone.querySelectorAll("img[src], source[src], video[src]").forEach((el) => {
    if (/\.webp$/i.test(el.getAttribute("src"))) {
      el.setAttribute("src", restoreOriginal(el.getAttribute("src")))
    }
  })

  if (opts.inline) {
    await inlineImages(clone)
  }

  if (opts.keepFull && !skipReadability) {
    clone.querySelectorAll("nav, header, footer, aside, [role='navigation'], [role='banner'], [role='complementary']").forEach((el) => {
      if (!el.closest("article, main")) el.remove()
    })
    skipReadability = true
  }

  const head = clone.querySelector("head")
  if (head) {
    head.querySelectorAll("meta[charset], meta[http-equiv='Content-Type']").forEach((el) => el.remove())
    const charset = document.createElement("meta")
    charset.setAttribute("charset", "utf-8")
    head.insertBefore(charset, head.firstChild)
    if (keepMediaContent) {
      const m = document.createElement("meta")
      m.setAttribute("name", "readeck:keep-content")
      m.setAttribute("content", "1")
      head.appendChild(m)
    }
    if (skipReadability) {
      const m = document.createElement("meta")
      m.setAttribute("name", "readeck:no-readability")
      m.setAttribute("content", "1")
      head.appendChild(m)
    }
  }

  const comment = document.createComment(" Saved by Readeck 剪藏助手 — source: " + location.href + " ")
  clone.insertBefore(comment, clone.firstChild)

  return {
    html: "<!DOCTYPE html>\n" + clone.outerHTML,
    url: location.href,
    title: cleanTitle(titleOverride || document.title),
    stats: inlineStats,
  }
}

function stripInlinedDataImages(htmlText) {
  // Pure regex replacement in Service Worker (DOMParser is not available in MV3 SW)
  return htmlText.replace(
    /<img\b([^>]*?)\bdata-readeck-orig-src="([^"]+)"([^>]*?)>/gi,
    (match, before, orig, after) => {
      const combined = (before + " " + after).replace(/\bsrc="data:[^"]*"/i, 'src="' + orig + '"')
      return "<img" + combined + ">"
    },
  )
}

async function runClipInBackground(msg) {
  const {tabId, tabUrl, server, token, inline, scroll, keepFull} = msg
  try {
    await setTaskStatus("running", "后台正在抓取页面（可关闭弹窗）…", tabUrl)

    let xhs = null
    if (/:\/\/[^/]*xiaohongshu\.com/i.test(tabUrl || "")) {
      try {
        const [probe] = await chrome.scripting.executeScript({
          target: {tabId},
          world: "MAIN",
          func: xhsProbe,
        })
        xhs = (probe && probe.result) || null
      } catch (e) {
        xhs = null
      }
    }

    const [res] = await chrome.scripting.executeScript({
      target: {tabId},
      func: capturePage,
      args: [{inline, scroll, keepFull, xhs}],
    })
    const page = res && res.result
    if (!page || !page.html) {
      throw new Error("页面抓取失败")
    }

    const uploadHTML = async (htmlText) => {
      const form = new FormData()
      form.append("url", page.url)
      if (page.title) form.append("title", page.title)
      form.append("html", new Blob([htmlText], {type: "text/html; charset=utf-8"}), "index.html")
      return fetch(server + "/api/bookmarks", {
        method: "POST",
        headers: {
          Accept: "application/json",
          Authorization: "Bearer " + token,
        },
        body: form,
      })
    }

    const kb = Math.round(page.html.length / 1024)
    const note =
      page.stats && page.stats.skipped > 0
        ? "（" + page.stats.skipped + " 张大图/动图由服务端下载）"
        : ""
    await setTaskStatus("running", "正在后台上传（" + kb + " KB）" + note + "…", page.url)

    let rsp = await uploadHTML(page.html)
    if (rsp.status === 413) {
      await setTaskStatus("running", "体积超限（413），切换图片直链自动重试…", page.url)
      rsp = await uploadHTML(stripInlinedDataImages(page.html))
    }

    if (rsp.status === 401 || rsp.status === 403) {
      throw new Error("令牌无效或没有写权限（HTTP " + rsp.status + "）")
    }
    if (!rsp.ok) {
      const text = await rsp.text()
      throw new Error("HTTP " + rsp.status + " " + text.slice(0, 160))
    }

    const data = await rsp.json().catch(() => ({}))
    await setTaskStatus(
      "ok",
      "已保存" + (data.id ? "（" + data.id + "）" : "") + note,
      page.url,
    )
  } catch (err) {
    await setTaskStatus("err", String(err && err.message ? err.message : err), tabUrl)
  }
}

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (!msg) return false

  if (msg.type === "startClip") {
    // Fire and forget in Service Worker so closing the popup never aborts the upload.
    void runClipInBackground(msg)
    sendResponse({started: true})
    return false
  }

  if (msg.type !== "fetchDataURL") {
    return false
  }

  ;(async () => {
    try {
      const rsp = await fetch(msg.url, {
        credentials: "include",
        referrer: msg.referrer,
        referrerPolicy: "unsafe-url",
        headers: {Accept: "image/gif,image/png,image/jpeg,image/*;q=0.8"},
      })
      if (!rsp.ok) {
        sendResponse({error: "HTTP " + rsp.status})
        return
      }
      const buffer = await rsp.arrayBuffer()
      if (buffer.byteLength > MAX_SIZE) {
        sendResponse({error: "too large"})
        return
      }
      const type = rsp.headers.get("content-type") || "image/jpeg"
      sendResponse({dataURL: "data:" + type + ";base64," + toBase64(buffer)})
    } catch (err) {
      sendResponse({error: String(err && err.message ? err.message : err)})
    }
  })()

  return true
})
