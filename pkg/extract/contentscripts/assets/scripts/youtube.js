// SPDX-FileCopyrightText: © 2023 Olivier Meunier <olivier@neokraft.net>
//
// SPDX-License-Identifier: AGPL-3.0-only

exports.priority = 10

/**
 * @returns {boolean}
 */
exports.isActive = function () {
  return /(^|\.)youtube\.com$/.test($.domain) || $.domain == "youtu.be"
}

/**
 * @param {Config} config
 */
exports.setConfig = function (config) {
  // there's no need for custom headers, on the contrary
  config.httpHeaders = {}
}

/**
 * Extract the 11-char YouTube video ID from any watch/shorts/embed/youtu.be URL.
 * @param {string} rawURL
 * @returns {string}
 */
function extractVideoIDFromURL(rawURL) {
  if (!rawURL) {
    return ""
  }
  try {
    const u = new URL(rawURL)
    const host = (u.hostname || "").toLowerCase().replace(/^www\./, "")
    if (host == "youtu.be") {
      return (u.pathname || "").replace(/^\/+/, "").split("/")[0] || ""
    }
    const v = u.searchParams.get("v")
    if (v) {
      return v
    }
    const m = (u.pathname || "").match(/^\/(?:shorts|embed|live|v)\/([a-zA-Z0-9_-]{6,})/)
    if (m && m[1]) {
      return m[1]
    }
  } catch (e) {
    // ignore malformed URL
  }
  return ""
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
 * @param {number} seconds
 * @returns {string}
 */
function formatDuration(seconds) {
  const n = parseInt(String(seconds || 0), 10)
  if (!n || !isFinite(n) || n <= 0) {
    return ""
  }
  const h = Math.floor(n / 3600)
  const m = Math.floor((n % 3600) / 60)
  const s = n % 60
  const pad = (x) => (x < 10 ? "0" + x : String(x))
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${m}:${pad(s)}`
}

/**
 * @param {Node} document
 */
exports.documentLoaded = function (document) {
  // on pages with timestamps, youtube doesn't send timestamps in the oembed
  // add it here by setting the "url" parameter to the document url as given (including timestamps)
  try {
    const videoURL = new URL($.url)
    document
      .querySelectorAll("link[href][type='application/json+oembed']")
      .forEach((e) => {
        try {
          const url = new URL(e.getAttribute("href"))
          const innerURL = new URL(url.searchParams.get("url"))
          if (innerURL) {
            url.searchParams.set("url", videoURL.href)
            e.setAttribute("href", url.toString())
          }
        } catch (err) {
          // ignore malformed oembed link
        }
      })
  } catch (err) {
    // ignore
  }
}

exports.processMeta = function () {
  /** @type {string} */
  let videoID = extractVideoIDFromURL($.url)

  if (!videoID) {
    videoID = ($.properties["json-ld"] || []).find(
      // @ts-ignore
      (x) => x["@type"] == "VideoObject" && !!x.identifier,
    )?.identifier
  }

  if (!videoID && $.meta["graph.url"]?.length) {
    videoID = extractVideoIDFromURL($.meta["graph.url"][0])
  }

  if (!videoID) {
    console.warn("could not determine video ID")
    return
  }

  const watchURL = "https://www.youtube.com/watch?v=" + videoID
  const coverURL = "https://i.ytimg.com/vi/" + videoID + "/hqdefault.jpg"

  let info = null
  try {
    info = getVideoInfo(videoID)
  } catch (err) {
    console.warn("youtubei player fetch failed, falling back to cover/meta", err)
  }

  const details = info?.videoDetails || {}
  if (details.title && (!$.title || $.title == "YouTube" || $.title == "- YouTube")) {
    $.title = details.title
  }
  if (details.author) {
    $.authors = [details.author]
  }
  if (details.lengthSeconds) {
    $.meta["x.duration"] = [String(details.lengthSeconds)]
  }
  if (!$.meta["graph.image"]?.length) {
    $.meta["graph.image"] = [coverURL]
  }
  $.documentType = "video"

  const metaParts = []
  if (details.author) {
    metaParts.push(details.author)
  }
  const dur = formatDuration(details.lengthSeconds)
  if (dur) {
    metaParts.push(dur)
  }

  const iframeParams = "src=" + encodeURIComponent(watchURL) + "&w=1280&h=720"
  let html = `<figure><img src="${escapeHTML(coverURL)}" poster="${escapeHTML(coverURL)}" alt="${escapeHTML(details.title || $.title || "YouTube")}" data-iframe-params="${escapeHTML(iframeParams)}" width="1280" height="720"></figure>\n`

  if (metaParts.length > 0) {
    html += `<p class="yt-meta">${escapeHTML(metaParts.join(" · "))}</p>\n`
  }

  // Get a better description
  const description = (details.shortDescription || "").trim()
  if (description) {
    $.description = description.split("\n")[0]
    html += convertDescription(description)
  }

  // Get transcript (best-effort; wrapped in collapsible <details> so it never clutters the page)
  let transcript = null
  if (info) {
    try {
      transcript = getTranscript(info)
    } catch (err) {
      console.debug("youtube transcript unavailable", err)
    }
  }
  if (transcript && transcript.length > 0) {
    html += `<details><summary>Transcript (${transcript.length})</summary><p>${transcript.map(escapeHTML).join("<br>\n")}</p></details>`
  }

  $.html = `<article class="yt-video">${html}</article>`
  $.readability = false
}

/**
 *
 * @param {string} videoID Video ID
 * @returns {VideoInfo}
 */
function getVideoInfo(videoID) {
  let rsp = requests.post(
    "https://www.youtube.com/youtubei/v1/player",
    JSON.stringify({
      context: {
        client: {
          hl: "en",
          clientName: "ANDROID",
          clientVersion: "20.10.38",
        },
      },
      videoId: videoID,
    }),
    {
      "Content-Type": "application/json",
    },
  )
  rsp.raiseForStatus()
  return rsp.json()
}

/**
 *
 * @param {VideoInfo} info
 * @returns
 */
function getTranscript(info) {
  const langPriority = ["zh-Hans", "zh-CN", "zh", "en", undefined, null, ""]

  // Fetch caption list
  let captions =
    info.captions?.playerCaptionsTracklistRenderer?.captionTracks || []
  captions = captions.map((x) => {
    x.auto = x.kind == "asr" ? 1 : 0
    return x
  })

  // Look for a default track
  let trackIdx =
    info.captions?.playerCaptionsTracklistRenderer?.audioTracks?.find(
      (x) => x.hasDefaultTrack,
    )?.defaultCaptionTrackIndex

  let track
  if (trackIdx !== null && trackIdx !== undefined) {
    // If we have a default track, we take this one.
    track = captions[trackIdx]
  }

  if (track === undefined && captions.length > 0) {
    // If we couldn't find a transcript by index,
    // we sort the list by automatic caption last and language code priorities.
    captions.sort((a, b) => {
      return (
        a.auto - b.auto ||
        langPriority.indexOf(b.languageCode) -
          langPriority.indexOf(a.languageCode)
      )
    })

    track = (captions || []).find(() => true)
  }

  if (!track) {
    return
  }

  console.debug("found transcript", { track })

  const rsp = requests.get(track.baseUrl)
  rsp.raiseForStatus()

  const doc = new DOMParser().parseFromString(rsp.text(), "text/html")
  return doc
    .querySelectorAll("p")
    .map((n) => {
      return n.textContent.trim()
    })
    .filter((x) => x)
}

/**
 *
 * @param {string} text Text to convert
 * @returns {string}
 */
function convertDescription(text) {
  const escaped = escapeHTML(text)
    .replace(/\n\n+/g, "</p><p>")
    .replace(/\n/g, "<br>\n")
    .replace("</p>", "</p>\n")
    .replace(
      /(https?:\/\/[-A-Z0-9+&@#\/%?=~_|!:,.;]*[-A-Z0-9+&@#\/%=~_|])/gi,
      '<a href="$1">$1</a>',
    )

  return `<p class="main">${escaped}</p>`
}

/**
 * @typedef {{
 *  videoDetails?: {
 *    title?: string,
 *    author?: string,
 *    shortDescription: string,
 *    lengthSeconds: string,
 *  },
 *  captions?: {
 *    playerCaptionsTracklistRenderer?: {
 *      captionTracks: Array<{
 *        kind?: string,
 *        auto?: number,
 *        languageCode: string,
 *        baseUrl: string,
 *      }>,
 *      audioTracks: Array<{
 *        hasDefaultTrack: boolean,
 *        defaultCaptionTrackIndex: number,
 *      }>
 *    }
 * }
 * }} VideoInfo
 */
