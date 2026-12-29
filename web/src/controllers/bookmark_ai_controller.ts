// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

import {Controller} from "@hotwired/stimulus"

type ChatMsg = {role: "user" | "assistant"; content: string}

function escapeHTML(s: string): string {
  return s
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
}

function renderMiniMarkdown(text: string): string {
  const safe = escapeHTML(text || "")
  const withBold = safe
    .replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>")
    .replace(/`([^`]+)`/g, "<code class=\"px-1 py-0.5 rounded bg-black/10 text-xs\">$1</code>")
  const lines = withBold.split(/\r?\n/)
  let html = ""
  let inList = false
  for (const raw of lines) {
    const line = raw.trim()
    if (/^[-*•]\s+/.test(line)) {
      if (!inList) {
        html += "<ul class=\"list-disc pl-4 my-1 space-y-0.5\">"
        inList = true
      }
      html += `<li>${line.replace(/^[-*•]\s+/, "")}</li>`
      continue
    }
    if (inList) {
      html += "</ul>"
      inList = false
    }
    if (line) {
      html += `<p class="my-1 leading-relaxed">${line}</p>`
    }
  }
  if (inList) {
    html += "</ul>"
  }
  return html || safe
}

/**
 * Enhanced sidebar AI panel: multi-turn Q&A history, quick-prompt chips,
 * mini-Markdown bubble rendering, and media-safe article cleanup.
 */
export default class extends Controller<HTMLElement> {
  static override targets = ["instruction", "status", "result", "deep", "cover"]
  static override values = {url: String}

  declare readonly instructionTarget: HTMLTextAreaElement
  declare readonly statusTarget: HTMLElement
  declare readonly resultTarget: HTMLElement
  declare readonly deepTarget: HTMLInputElement
  declare readonly coverTarget: HTMLInputElement
  declare readonly urlValue: string

  private history: ChatMsg[] = []

  summary() {
    void this.run("summary")
  }

  clean() {
    void this.run("clean")
  }

  tag() {
    void this.run("tag")
  }

  quickPrompt(evt: Event) {
    const btn = evt.currentTarget as HTMLElement
    const prompt = btn.dataset.prompt || ""
    if (!prompt) return
    this.instructionTarget.value = prompt
    const mode = btn.dataset.mode || "chat"
    void this.run(mode)
  }

  clearChat() {
    this.history = []
    this.resultTarget.innerHTML = ""
    this.statusTarget.textContent = ""
  }

  firstCover() {
    const img = document.querySelector<HTMLImageElement>(".prose img[src]:not([data-iframe-params])")
    if (img) this.coverTarget.value = new URL(img.src, window.location.href).href
  }

  chat() {
    void this.run("chat")
  }

  private renderHistory() {
    if (this.history.length === 0) {
      this.resultTarget.innerHTML = ""
      return
    }
    const items = this.history
      .map((m) => {
        if (m.role === "user") {
          return `<div class="rounded-lg bg-blue-50 border border-blue-100 px-3 py-2 text-xs text-blue-900 ml-4"><div class="font-semibold mb-0.5">你</div><div>${escapeHTML(m.content)}</div></div>`
        }
        return `<div class="rounded-lg bg-gray-50 border border-gray-200 px-3 py-2 text-xs text-gray-800 mr-2"><div class="font-semibold mb-0.5 text-gray-600">AI</div><div>${renderMiniMarkdown(m.content)}</div></div>`
      })
      .join("")
    this.resultTarget.innerHTML = `<div class="space-y-2 mt-1">${items}</div>`
  }

  private async run(mode: string) {
    const instruction = this.instructionTarget.value.trim()
    if (mode === "chat" && /识图|识别图片|图片.{0,6}文字|OCR/i.test(instruction)) {
      mode = "ocr"
    }
    if (mode === "chat" && !instruction) {
      this.statusTarget.textContent = "请先输入问题或点击快捷提问。"
      return
    }
    const buttons = Array.from(this.element.querySelectorAll("button"))
    buttons.forEach((b) => (b.disabled = true))
    const zh = document.documentElement.lang.startsWith("zh")
    const stages = zh
      ? ["读取正文…", "请求 AI…", "等待 AI 生成…", "整理结果…"]
      : ["Reading the article…", "Calling AI…", "Waiting for the model…", "Preparing the result…"]
    let stage = 0
    this.statusTarget.textContent = stages[0]
    const timer = window.setInterval(() => {
      stage = Math.min(stage + 1, stages.length - 1)
      this.statusTarget.textContent = stages[stage]
    }, 2500)

    try {
      const form = new URLSearchParams({
        mode,
        instruction,
        deep: this.deepTarget.checked ? "1" : "0",
      })
      if (mode === "chat" && this.history.length > 0) {
        form.set("history", JSON.stringify(this.history.slice(-8)))
      }
      const rsp = await fetch(this.urlValue, {
        method: "POST",
        headers: {
          "Accept": "application/json",
          "Content-Type": "application/x-www-form-urlencoded",
          "X-Requested-With": "XMLHttpRequest",
        },
        body: form,
        credentials: "same-origin",
      })
      const data = await rsp.json().catch(() => null)
      if (!rsp.ok || !data || !data.ok) {
        throw new Error(
          (data && data.error) ||
            (zh ? "AI 请求失败（HTTP " + rsp.status + "）" : "AI request failed (HTTP " + rsp.status + ")"),
        )
      }

      this.statusTarget.textContent = ""
      if (mode === "chat") {
        this.history.push({role: "user", content: instruction})
        this.history.push({role: "assistant", content: data.summary || ""})
        this.instructionTarget.value = ""
        this.renderHistory()
        return
      }
      if (mode === "summary" || mode === "ocr") {
        this.history.push({role: "user", content: mode === "summary" ? "生成摘要" : "识别图片文字"})
        this.history.push({role: "assistant", content: data.summary || ""})
        this.renderHistory()
        return
      }
      if (mode === "tag") {
        this.statusTarget.textContent =
          (data.labels || []).join("、") + (zh ? "，正在刷新…" : ", reloading…")
        window.setTimeout(() => window.location.reload(), 600)
        return
      }
      this.statusTarget.textContent = zh ? "整理完成，正在刷新…" : "Done, reloading…"
      window.setTimeout(() => window.location.reload(), 600)
    } catch (err) {
      this.statusTarget.textContent = err instanceof Error ? err.message : String(err)
    } finally {
      window.clearInterval(timer)
      buttons.forEach((b) => (b.disabled = false))
    }
  }
}
