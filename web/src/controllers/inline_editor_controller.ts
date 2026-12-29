// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

import {Controller} from "@hotwired/stimulus"

/**
 * In-place inline editor directly on the reader page.
 * Clicking the edit button turns `.bookmark-article .prose` into an editable
 * canvas with a floating glass toolbar — no full-page navigation required.
 */
export default class extends Controller {
  static override values = {
    saveUrl: String,
  }

  declare saveUrlValue: string

  private editing = false
  private originalHTML = ""
  private toolbar: HTMLElement | null = null
  private statusEl: HTMLElement | null = null
  private proseEl: HTMLElement | null = null

  toggle() {
    if (this.editing) {
      this.cancel()
    } else {
      this.enter()
    }
  }

  private getProse(): HTMLElement | null {
    return document.querySelector(".bookmark-article .prose")
  }

  private enter() {
    const prose = this.getProse()
    if (!prose) {
      return
    }
    this.proseEl = prose
    this.originalHTML = prose.innerHTML
    this.editing = true

    prose.setAttribute("contenteditable", "true")
    prose.classList.add("is-inline-editing")
    prose.focus()

    this.toolbar = this.buildToolbar()
    document.body.appendChild(this.toolbar)
  }

  private exit() {
    if (this.proseEl) {
      this.proseEl.removeAttribute("contenteditable")
      this.proseEl.classList.remove("is-inline-editing")
    }
    if (this.toolbar) {
      this.toolbar.remove()
      this.toolbar = null
    }
    this.statusEl = null
    this.editing = false
  }

  private cancel() {
    if (this.proseEl) {
      this.proseEl.innerHTML = this.originalHTML
    }
    this.exit()
  }

  private async save() {
    if (!this.proseEl || !this.saveUrlValue) {
      return
    }
    if (this.statusEl) {
      this.statusEl.textContent = "保存中…"
    }

    const body = new URLSearchParams()
    body.set("content", this.proseEl.innerHTML)

    try {
      const resp = await fetch(this.saveUrlValue, {
        method: "POST",
        headers: {"Content-Type": "application/x-www-form-urlencoded; charset=UTF-8"},
        body: body.toString(),
        credentials: "same-origin",
      })
      if (!resp.ok) {
        throw new Error(`HTTP ${resp.status}`)
      }
      this.originalHTML = this.proseEl.innerHTML
      this.exit()
    } catch (err) {
      if (this.statusEl) {
        this.statusEl.textContent = `保存失败：${err instanceof Error ? err.message : String(err)}`
      }
    }
  }

  private exec(cmd: string, value?: string) {
    if (!this.proseEl) {
      return
    }
    this.proseEl.focus()
    document.execCommand(cmd, false, value)
  }

  private buildToolbar(): HTMLElement {
    const bar = document.createElement("div")
    bar.className = "inline-editor-toolbar"
    bar.setAttribute("role", "toolbar")
    bar.setAttribute("aria-label", "原地正文编辑工具栏")

    const makeBtn = (label: string, title: string, onClick: () => void, cls = "") => {
      const b = document.createElement("button")
      b.type = "button"
      b.className = `inline-editor-btn ${cls}`.trim()
      b.textContent = label
      b.title = title
      b.addEventListener("mousedown", (e) => e.preventDefault())
      b.addEventListener("click", onClick)
      return b
    }

    bar.appendChild(makeBtn("B", "加粗", () => this.exec("bold"), "font-bold"))
    bar.appendChild(makeBtn("I", "斜体", () => this.exec("italic"), "italic"))
    bar.appendChild(makeBtn("U", "下划线", () => this.exec("underline"), "underline"))
    bar.appendChild(makeBtn("S", "删除线", () => this.exec("strikeThrough"), "line-through"))
    bar.appendChild(makeBtn("H2", "二级标题", () => this.exec("formatBlock", "H2")))
    bar.appendChild(makeBtn("H3", "三级标题", () => this.exec("formatBlock", "H3")))
    bar.appendChild(makeBtn("❝", "引用", () => this.exec("formatBlock", "BLOCKQUOTE")))
    bar.appendChild(makeBtn("•", "无序列表", () => this.exec("insertUnorderedList")))
    bar.appendChild(makeBtn("1.", "有序列表", () => this.exec("insertOrderedList")))
    bar.appendChild(
      makeBtn("链接", "插入链接", () => {
        const url = window.prompt("输入链接地址", "https://")
        if (url) {
          this.exec("createLink", url)
        }
      }),
    )
    bar.appendChild(makeBtn("—", "分割线", () => this.exec("insertHorizontalRule")))

    const sep = document.createElement("span")
    sep.className = "inline-editor-sep"
    bar.appendChild(sep)

    const status = document.createElement("span")
    status.className = "inline-editor-status"
    status.textContent = "原地编辑中"
    this.statusEl = status
    bar.appendChild(status)

    bar.appendChild(makeBtn("取消", "放弃修改", () => this.cancel(), "is-cancel"))
    bar.appendChild(makeBtn("保存", "保存正文", () => void this.save(), "is-save"))

    return bar
  }
}
