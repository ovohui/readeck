import {Controller} from "@hotwired/stimulus"

export default class extends Controller {
  static override targets = [
    "error",
    "errorBox",
    "status",
    "statusBox",
    "formTitle",
    "uidInput",
    "domainInput",
    "nameInput",
    "cookiesInput",
    "refererInput",
    "cancelBtn",
    "cookieForm",
    "searchInput",
    "sourceFilter",
    "item",
    "count",
  ]

  static override values = {
    confirmDelete: {type: String, default: "Delete these cookies?"},
    savedMsg: {type: String, default: "Settings saved."},
    syncingMsg: {type: String, default: "Syncing..."},
    syncDoneMsg: {type: String, default: "Sync complete — reloading..."},
    syncFailMsg: {type: String, default: "Sync failed: "},
    addTitle: {type: String, default: "Add a cookie"},
    editTitle: {type: String, default: "Edit cookie"},
  }

  declare readonly errorTarget: HTMLElement
  declare readonly hasErrorTarget: boolean
  declare readonly errorBoxTarget: HTMLElement
  declare readonly hasErrorBoxTarget: boolean
  declare readonly statusTarget: HTMLElement
  declare readonly hasStatusTarget: boolean
  declare readonly statusBoxTarget: HTMLElement
  declare readonly hasStatusBoxTarget: boolean
  declare readonly formTitleTarget: HTMLElement
  declare readonly hasFormTitleTarget: boolean
  declare readonly uidInputTarget: HTMLInputElement
  declare readonly hasUidInputTarget: boolean
  declare readonly domainInputTarget: HTMLInputElement
  declare readonly hasDomainInputTarget: boolean
  declare readonly nameInputTarget: HTMLInputElement
  declare readonly hasNameInputTarget: boolean
  declare readonly cookiesInputTarget: HTMLTextAreaElement
  declare readonly hasCookiesInputTarget: boolean
  declare readonly refererInputTarget: HTMLInputElement
  declare readonly hasRefererInputTarget: boolean
  declare readonly cancelBtnTarget: HTMLElement
  declare readonly hasCancelBtnTarget: boolean
  declare readonly cookieFormTarget: HTMLFormElement
  declare readonly hasCookieFormTarget: boolean
  declare readonly searchInputTarget: HTMLInputElement
  declare readonly hasSearchInputTarget: boolean
  declare readonly sourceFilterTarget: HTMLSelectElement
  declare readonly hasSourceFilterTarget: boolean
  declare readonly itemTargets: HTMLElement[]
  declare readonly countTarget: HTMLElement
  declare readonly hasCountTarget: boolean

  declare readonly confirmDeleteValue: string
  declare readonly savedMsgValue: string
  declare readonly syncingMsgValue: string
  declare readonly syncDoneMsgValue: string
  declare readonly syncFailMsgValue: string
  declare readonly addTitleValue: string
  declare readonly editTitleValue: string

  private setError(message: string): void {
    if (this.hasErrorTarget) {
      this.errorTarget.textContent = message
    }
    if (this.hasErrorBoxTarget) {
      this.errorBoxTarget.classList.toggle("hidden", !message)
    }
  }

  private setStatus(message: string, kind: "info" | "success" | "error" = "info"): void {
    if (this.hasStatusTarget) {
      this.statusTarget.textContent = message
    }
    if (this.hasStatusBoxTarget) {
      this.statusBoxTarget.classList.toggle("hidden", !message)
      this.statusBoxTarget.classList.remove("info", "success", "error")
      if (message) {
        this.statusBoxTarget.classList.add(kind)
      }
    }
  }

  filter(): void {
    const query = this.hasSearchInputTarget
      ? this.searchInputTarget.value.trim().toLowerCase()
      : ""
    const source = this.hasSourceFilterTarget
      ? this.sourceFilterTarget.value
      : "all"
    let visible = 0
    for (const el of this.itemTargets) {
      const domain = el.dataset.domain || ""
      const name = el.dataset.name || ""
      const itemSource = el.dataset.source || "manual"
      const matchQuery = !query || domain.includes(query) || name.includes(query)
      const matchSource = source === "all" || itemSource === source
      const show = matchQuery && matchSource
      el.classList.toggle("hidden", !show)
      if (show) visible++
    }
    if (this.hasCountTarget) {
      this.countTarget.textContent = `(${visible}/${this.itemTargets.length})`
    }
  }

  edit(event: Event): void {
    event.preventDefault()
    const btn = event.currentTarget as HTMLElement
    const uid = btn.dataset.sitecookiesUidParam || ""
    const domain = btn.dataset.sitecookiesDomainParam || ""
    const name = btn.dataset.sitecookiesNameParam || ""
    const cookies = btn.dataset.sitecookiesCookiesParam || ""
    const referer = btn.dataset.sitecookiesRefererParam || ""

    if (this.hasUidInputTarget) this.uidInputTarget.value = uid
    if (this.hasDomainInputTarget) this.domainInputTarget.value = domain
    if (this.hasNameInputTarget) this.nameInputTarget.value = name
    if (this.hasCookiesInputTarget) this.cookiesInputTarget.value = cookies
    if (this.hasRefererInputTarget) this.refererInputTarget.value = referer
    if (this.hasFormTitleTarget) this.formTitleTarget.textContent = `${this.editTitleValue}: ${domain}`
    if (this.hasCancelBtnTarget) this.cancelBtnTarget.classList.remove("hidden")
    this.setError("")

    if (this.hasCookieFormTarget) {
      this.cookieFormTarget.scrollIntoView({behavior: "smooth", block: "nearest"})
      this.cookiesInputTarget?.focus()
    }
  }

  cancelEdit(event: Event): void {
    event.preventDefault()
    if (this.hasCookieFormTarget) this.cookieFormTarget.reset()
    if (this.hasUidInputTarget) this.uidInputTarget.value = ""
    if (this.hasFormTitleTarget) this.formTitleTarget.textContent = this.addTitleValue
    if (this.hasCancelBtnTarget) this.cancelBtnTarget.classList.add("hidden")
    this.setError("")
  }

  async add(event: Event): Promise<void> {
    event.preventDefault()
    this.setError("")
    const form = event.currentTarget as HTMLFormElement
    const data = new FormData(form)
    const uid = String(data.get("uid") || "").trim()
    const referer = String(data.get("referer") || "").trim()
    const headers: Record<string, string> = {}
    if (referer) {
      headers["Referer"] = referer
    }
    const payload = {
      domain: String(data.get("domain") || "").trim(),
      name: String(data.get("name") || "").trim(),
      cookies: String(data.get("cookies") || "").trim(),
      headers,
    }
    const endpoint = uid ? `/api/sitecookies/${encodeURIComponent(uid)}` : "/api/sitecookies"
    const method = uid ? "PUT" : "POST"
    try {
      const response = await fetch(endpoint, {
        method,
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify(payload),
      })
      if (!response.ok) {
        this.setError(await response.text())
        return
      }
      window.location.reload()
    } catch (e) {
      this.setError(String(e))
    }
  }

  async remove(event: Event): Promise<void> {
    event.preventDefault()
    const uid = (event.currentTarget as HTMLElement).dataset.sitecookiesUidParam
    if (!uid || !window.confirm(this.confirmDeleteValue)) return
    try {
      const response = await fetch(`/api/sitecookies/${encodeURIComponent(uid)}`, {
        method: "DELETE",
      })
      if (response.ok) window.location.reload()
    } catch (e) {
      this.setError(String(e))
    }
  }

  async saveCookieCloud(event: Event): Promise<void> {
    event.preventDefault()
    this.setStatus("")
    const form = event.currentTarget as HTMLFormElement
    const data = new FormData(form)
    const payload = {
      server: String(data.get("server") || "").trim(),
      uuid: String(data.get("uuid") || "").trim(),
      password: String(data.get("password") || ""),
      enabled: data.get("enabled") !== null,
    }
    try {
      const response = await fetch("/api/sitecookies/cookiecloud", {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify(payload),
      })
      if (!response.ok) {
        this.setStatus(await response.text(), "error")
        return
      }
      this.setStatus(this.savedMsgValue, "success")
    } catch (e) {
      this.setStatus(String(e), "error")
    }
  }

  async sync(event: Event): Promise<void> {
    event.preventDefault()
    this.setStatus(this.syncingMsgValue, "info")
    try {
      const response = await fetch("/api/sitecookies/cookiecloud/sync", {
        method: "POST",
      })
      const text = await response.text()
      if (!response.ok) {
        this.setStatus(`${this.syncFailMsgValue}${text}`, "error")
        return
      }
      this.setStatus(this.syncDoneMsgValue, "success")
      window.setTimeout(() => window.location.reload(), 900)
    } catch (e) {
      this.setStatus(String(e), "error")
    }
  }
}
