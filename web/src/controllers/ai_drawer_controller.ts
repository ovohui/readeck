// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

import {Controller} from "@hotwired/stimulus"

/**
 * Tiny trigger controller. The AI button lives in the page head (next to
 * Filters) while the drawer lives inside the bookmark list, so they cannot
 * share a Stimulus target scope. This controller toggles the one drawer by
 * selector; the drawer's own list-ai controller handles its actions.
 */
export default class extends Controller<HTMLElement> {
  private toggleInput(): HTMLInputElement | null {
    return document.getElementById("ai-drawer-toggle") as HTMLInputElement | null
  }

  private drawer(): HTMLElement | null {
    return document.querySelector<HTMLElement>('[data-list-ai-target="drawer"]')
  }

  toggle() {
    const toggle = this.toggleInput()
    if (toggle) {
      const open = !toggle.checked
      toggle.checked = open
      this.element.setAttribute("aria-expanded", open ? "true" : "false")
      if (open) {
        document.querySelector<HTMLTextAreaElement>('[data-list-ai-target="question"]')?.focus()
      }
      return
    }
    const drawer = this.drawer()
    if (!drawer) return
    const open = !drawer.classList.contains("is-open")
    drawer.classList.toggle("is-open", open)
    this.element.setAttribute("aria-expanded", open ? "true" : "false")
    if (open) {
      document.querySelector<HTMLTextAreaElement>('[data-list-ai-target="question"]')?.focus()
    }
  }
}
