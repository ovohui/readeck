// SPDX-FileCopyrightText: © 2025 Olivier Meunier <olivier@neokraft.net>
//
// SPDX-License-Identifier: AGPL-3.0-only

import {Controller} from "@hotwired/stimulus"

export default class extends Controller {
  static override targets = ["dialog", "img", "trigger", "toolbar"]
  static override values = {
    selector: {
      type: String,
      default: "img[src]",
    },
    rotateUrl: {
      type: String,
      default: "",
    },
  }

  declare readonly dialogTarget: HTMLDialogElement
  declare readonly imgTarget: HTMLImageElement
  declare readonly triggerTarget: HTMLTemplateElement
  declare readonly hasToolbarTarget: boolean
  declare readonly toolbarTarget: HTMLElement

  declare selectorValue: string
  declare rotateUrlValue: string
  private currentImgEl: HTMLImageElement | null = null
  private currentRawSrc = ""

  override connect() {
    this.element
      .querySelectorAll<HTMLImageElement>(this.selectorValue)
      .forEach((e) => this.#addTrigger(e))
    this.dialogTarget.addEventListener("click", (evt) => {
      if (this.hasToolbarTarget && this.toolbarTarget.contains(evt.target as Node)) {
        return
      }
      this.dialogTarget.close()
    })
  }

  rotateLeft(evt: Event) {
    evt.stopPropagation()
    void this.#rotate(270)
  }

  rotate180(evt: Event) {
    evt.stopPropagation()
    void this.#rotate(180)
  }

  rotateRight(evt: Event) {
    evt.stopPropagation()
    void this.#rotate(90)
  }

  async #rotate(angle: number) {
    if (!this.rotateUrlValue || !this.currentRawSrc) {
      return
    }
    const cleanTarget = this.currentRawSrc.split("?")[0]
    try {
      const resp = await fetch(this.rotateUrlValue, {
        method: "POST",
        headers: {
          "Accept": "application/json",
          "Content-Type": "application/x-www-form-urlencoded",
          "X-Requested-With": "XMLHttpRequest",
        },
        body: new URLSearchParams({target: cleanTarget, angle: String(angle)}),
        credentials: "same-origin",
      })
      const data = await resp.json().catch(() => null)
      if (!resp.ok || !data?.ok) {
        window.alert(data?.error || "旋转失败")
        return
      }
      const next = `${cleanTarget}?v=${data.ts || Date.now()}`
      this.imgTarget.setAttribute("src", next)
      if (this.currentImgEl) {
        this.currentImgEl.setAttribute("src", next)
      }
      this.currentRawSrc = next
    } catch (err) {
      window.alert(err instanceof Error ? err.message : String(err))
    }
  }

  // turbo:morph-element event handler
  reload(evt: Event) {
    if (evt.target == this.element) {
      this.disconnect()
      this.connect()
    }
  }

  #addTrigger(e: HTMLElement) {
    if (e == this.imgTarget || !(e instanceof HTMLImageElement)) {
      return
    }
    const src = e.src
    if (!src) {
      return
    }

    // Disable on small images (icons, etc.)
    if (e.width < 48 || e.height < 48 || (e.width < 128 && e.height < 128)) {
      return
    }

    const node = this.triggerTarget.content.cloneNode(true) as DocumentFragment
    const wrapper = node.firstElementChild!

    // If the image is the only child of a link, we used the link
    // as our wrapper's child node.
    // This is to avoid inserting a button inside a link element.
    if (e.parentNode?.nodeName == "A" && e.parentNode.children.length == 1) {
      e = e.parentNode as HTMLElement
    }

    e.parentNode?.insertBefore(wrapper, e)
    wrapper.appendChild(e)

    const origImg = e
    wrapper.querySelector("button")?.addEventListener("click", (evt) => {
      evt.preventDefault()
      this.currentImgEl = origImg
      this.currentRawSrc = src
      this.imgTarget.setAttribute("src", src)
      this.dialogTarget.showModal()
    })
  }
}
