// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

import {Controller} from "@hotwired/stimulus"

type FolderItem = {
  id: number
  parent_id: number | null
  name: string
  cover_url?: string
  depth: number
  is_locked: boolean
  is_unlocked: boolean
  subfolder_count: number
  bookmark_count: number
  updated?: string
}

type BookmarkItem = {
  id: string
  title?: string
  site_name?: string
  site?: string
  type?: string
  created?: string
  updated?: string
  reading_time?: number
  labels?: string[]
  resources?: {thumbnail?: {src?: string}; image?: {src?: string}}
}

/**
 * Windows Explorer-style folder manager:
 * - Supports Icon Grid view and Details Table view (persisted in localStorage)
 * - Breadcrumb navigation + Up button + Drag-and-drop bookmarks into folders
 * - Custom right-click contextmenu AND top-right "⋯" button on every folder/bookmark
 * - Unified settings modal for folder Name, Display Cover URL (or picking from bookmarks), and Encryption/Locking
 * - Built-in "Add Bookmarks" multi-select picker to pull any bookmark into a folder
 */
export default class extends Controller<HTMLElement> {
  static override targets = [
    "stage",
    "breadcrumbs",
    "upBtn",
    "statusText",
    "gridBtn",
    "detailBtn",
    "addBookmarksBtn",
    "ctxMenu",
    "editDialog",
    "editTitle",
    "editBody",
    "pickerDialog",
    "pickerTitle",
    "pickerSearch",
    "pickerList",
    "pickerCount",
  ]
  static override values = {
    bookmarksUrl: String,
    foldersUrl: String,
  }

  declare readonly stageTarget: HTMLElement
  declare readonly breadcrumbsTarget: HTMLElement
  declare readonly upBtnTarget: HTMLButtonElement
  declare readonly statusTextTarget: HTMLElement
  declare readonly gridBtnTarget: HTMLButtonElement
  declare readonly detailBtnTarget: HTMLButtonElement
  declare readonly addBookmarksBtnTarget: HTMLButtonElement
  declare readonly ctxMenuTarget: HTMLElement
  declare readonly editDialogTarget: HTMLDialogElement
  declare readonly editTitleTarget: HTMLElement
  declare readonly editBodyTarget: HTMLElement
  declare readonly pickerDialogTarget: HTMLDialogElement
  declare readonly pickerTitleTarget: HTMLElement
  declare readonly pickerSearchTarget: HTMLInputElement
  declare readonly pickerListTarget: HTMLElement
  declare readonly pickerCountTarget: HTMLElement
  declare readonly bookmarksUrlValue: string
  declare readonly foldersUrlValue: string

  private currentFolderId = 0
  private viewMode: "grid" | "detail" = "grid"
  private folders: FolderItem[] = []
  private bookmarks: BookmarkItem[] = []
  private editMode: "create" | "edit" | "unlock" = "create"
  private editingFolder: FolderItem | null = null
  private createParentId = 0

  private pickerTargetFolderId = 0
  private pickerSelected = new Set<string>()
  private pickerTimer: number | null = null

  private boundHideCtx = () => this.hideContextMenu()

  override connect() {
    const saved = localStorage.getItem("readeck_folder_view")
    if (saved === "detail" || saved === "grid") {
      this.viewMode = saved
    }
    this.syncViewButtons()

    const params = new URLSearchParams(window.location.search)
    this.currentFolderId = parseInt(params.get("folder") || "0", 10) || 0

    document.addEventListener("click", this.boundHideCtx)
    window.addEventListener("scroll", this.boundHideCtx, true)
    void this.reloadAll()
  }

  override disconnect() {
    document.removeEventListener("click", this.boundHideCtx)
    window.removeEventListener("scroll", this.boundHideCtx, true)
  }

  setGridView() {
    this.viewMode = "grid"
    localStorage.setItem("readeck_folder_view", "grid")
    this.syncViewButtons()
    this.renderStage()
  }

  setDetailView() {
    this.viewMode = "detail"
    localStorage.setItem("readeck_folder_view", "detail")
    this.syncViewButtons()
    this.renderStage()
  }

  private syncViewButtons() {
    this.gridBtnTarget.classList.toggle("is-active", this.viewMode === "grid")
    this.detailBtnTarget.classList.toggle("is-active", this.viewMode === "detail")
  }

  goUp() {
    if (this.currentFolderId <= 0) return
    const cur = this.folders.find((f) => f.id === this.currentFolderId)
    this.navigateTo(cur?.parent_id || 0)
  }

  private navigateTo(folderId: number) {
    if (folderId > 0) {
      const target = this.folders.find((f) => f.id === folderId)
      if (target && target.is_locked && !target.is_unlocked) {
        this.openUnlockModal(target, true)
        return
      }
    }
    this.currentFolderId = folderId
    const url = new URL(window.location.href)
    if (folderId > 0) {
      url.searchParams.set("folder", String(folderId))
    } else {
      url.searchParams.delete("folder")
    }
    window.history.replaceState({}, "", url)
    void this.reloadAll()
  }

  private async reloadAll() {
    this.hideContextMenu()
    this.statusTextTarget.textContent = "正在加载…"
    try {
      const fRsp = await fetch(this.foldersUrlValue, {
        headers: {Accept: "application/json"},
        credentials: "same-origin",
      })
      if (!fRsp.ok) throw new Error(`文件夹加载失败 (HTTP ${fRsp.status})`)
      this.folders = (await fRsp.json()) as FolderItem[]

      if (this.currentFolderId > 0) {
        const cur = this.folders.find((f) => f.id === this.currentFolderId)
        if (!cur) {
          this.currentFolderId = 0
        } else if (cur.is_locked && !cur.is_unlocked) {
          this.bookmarks = []
          this.renderBreadcrumbs()
          this.renderLockedGate(cur)
          return
        }
      }

      const bQuery = this.currentFolderId === 0 ? "?folder=root&limit=100" : `?folder=${this.currentFolderId}&limit=100`
      const bRsp = await fetch(this.bookmarksUrlValue + bQuery, {
        headers: {Accept: "application/json"},
        credentials: "same-origin",
      })
      if (!bRsp.ok) throw new Error(`书签加载失败 (HTTP ${bRsp.status})`)
      this.bookmarks = (await bRsp.json()) as BookmarkItem[]

      this.renderBreadcrumbs()
      this.renderStage()
    } catch (err) {
      this.stageTarget.innerHTML = ""
      const box = document.createElement("div")
      box.className = "folder-empty"
      box.textContent = err instanceof Error ? err.message : String(err)
      this.stageTarget.appendChild(box)
      this.statusTextTarget.textContent = "加载出错"
    }
  }

  private childFolders(): FolderItem[] {
    return this.folders.filter((f) => {
      const pid = f.parent_id || 0
      return pid === this.currentFolderId
    })
  }

  private renderBreadcrumbs() {
    this.breadcrumbsTarget.innerHTML = ""
    this.upBtnTarget.disabled = this.currentFolderId === 0

    const chain: Array<{id: number; name: string}> = [{id: 0, name: "全部文件夹"}]
    if (this.currentFolderId > 0) {
      const stack: FolderItem[] = []
      let cur = this.folders.find((f) => f.id === this.currentFolderId)
      let guard = 0
      while (cur && guard++ < 20) {
        stack.unshift(cur)
        cur = cur.parent_id ? this.folders.find((f) => f.id === cur!.parent_id) : undefined
      }
      for (const s of stack) {
        chain.push({id: s.id, name: s.name})
      }
    }

    chain.forEach((node, idx) => {
      if (idx > 0) {
        const sep = document.createElement("span")
        sep.className = "win-crumb-sep"
        sep.textContent = "›"
        this.breadcrumbsTarget.appendChild(sep)
      }
      const btn = document.createElement("button")
      btn.type = "button"
      btn.className = "win-crumb" + (idx === chain.length - 1 ? " is-current" : "")
      btn.textContent = node.name
      btn.addEventListener("click", () => this.navigateTo(node.id))
      this.attachDropTarget(btn, node.id)
      this.breadcrumbsTarget.appendChild(btn)
    })
  }

  private renderLockedGate(folder: FolderItem) {
    this.statusTextTarget.textContent = `「${folder.name}」已加密隐藏`
    this.stageTarget.innerHTML = ""
    const box = document.createElement("div")
    box.className = "folder-empty"
    const p = document.createElement("p")
    p.textContent = `文件夹「${folder.name}」受密码保护，解锁后才能查看内容。`
    const btn = document.createElement("button")
    btn.type = "button"
    btn.className = "btn btn-primary py-1.5 px-4 rounded-lg mt-3"
    btn.textContent = "输入密码解锁"
    btn.addEventListener("click", () => this.openUnlockModal(folder, false))
    box.append(p, btn)
    this.stageTarget.appendChild(box)
  }

  private renderStage() {
    const subFolders = this.childFolders()
    this.statusTextTarget.textContent = `${subFolders.length} 个文件夹，${this.bookmarks.length} 篇书签`
    this.stageTarget.innerHTML = ""

    if (subFolders.length === 0 && this.bookmarks.length === 0) {
      const empty = document.createElement("div")
      empty.className = "folder-empty"
      empty.innerHTML =
        this.currentFolderId === 0
          ? "当前还没有文件夹或根目录书签。点击上方「<strong>新建文件夹</strong>」创建文件夹，再将想要的书签添加进来。"
          : "此文件夹为空。点击上方「<strong>+ 添加书签</strong>」把现有书签装进来，或创建子文件夹。"
      this.stageTarget.appendChild(empty)
      return
    }

    if (this.viewMode === "detail") {
      this.stageTarget.appendChild(this.buildDetailTable(subFolders, this.bookmarks))
    } else {
      this.stageTarget.appendChild(this.buildIconGrid(subFolders, this.bookmarks))
    }
  }

  private folderGlyphSVG(locked: boolean, unlocked: boolean): string {
    const badge = locked
      ? unlocked
        ? `<circle cx="46" cy="40" r="10" fill="#16a34a"/><path d="M43 40h6v5h-6z" fill="#fff"/><path d="M44 40v-2.5a2.5 2.5 0 0 1 5 0" stroke="#fff" stroke-width="1.6" fill="none"/>`
        : `<circle cx="46" cy="40" r="10" fill="#d97706"/><rect x="42.5" y="39.5" width="7" height="5.5" rx="1" fill="#fff"/><path d="M44 39.5v-2a2 2 0 0 1 4 0v2" stroke="#fff" stroke-width="1.6" fill="none"/>`
      : ""
    return `<svg viewBox="0 0 64 52" class="win-folder-svg" aria-hidden="true">
      <path d="M6 11a5 5 0 0 1 5-5h14l5 5h23a5 5 0 0 1 5 5v26a5 5 0 0 1-5 5H11a5 5 0 0 1-5-5V11z" fill="#f59e0b"/>
      <path d="M6 18h52v24a5 5 0 0 1-5 5H11a5 5 0 0 1-5-5V18z" fill="#fbbf24"/>
      ${badge}
    </svg>`
  }

  private buildIconGrid(subFolders: FolderItem[], bms: BookmarkItem[]): HTMLElement {
    const grid = document.createElement("div")
    grid.className = "win-grid"

    for (const f of subFolders) {
      const tile = document.createElement("div")
      tile.className = "win-tile win-tile--folder" + (f.is_locked && !f.is_unlocked ? " is-locked" : "")
      tile.tabIndex = 0

      const menuBtn = document.createElement("button")
      menuBtn.type = "button"
      menuBtn.className = "win-tile--more"
      menuBtn.title = "文件夹选项"
      menuBtn.textContent = "⋯"
      menuBtn.addEventListener("click", (e) => {
        e.stopPropagation()
        const rect = menuBtn.getBoundingClientRect()
        this.showFolderContextMenu(f, rect.left, rect.bottom + 4)
      })
      tile.appendChild(menuBtn)

      const thumb = document.createElement("div")
      thumb.className = "win-tile--preview"
      if (f.cover_url && (!f.is_locked || f.is_unlocked)) {
        const img = document.createElement("img")
        img.src = f.cover_url
        img.alt = f.name
        img.loading = "lazy"
        thumb.appendChild(img)
        const tag = document.createElement("span")
        tag.className = "win-tile--badge"
        tag.textContent = f.is_locked ? "加密·已解锁" : "文件夹"
        thumb.appendChild(tag)
      } else {
        thumb.innerHTML = this.folderGlyphSVG(f.is_locked, f.is_unlocked)
      }
      tile.appendChild(thumb)

      const meta = document.createElement("div")
      meta.className = "win-tile--meta"
      const nameEl = document.createElement("strong")
      nameEl.textContent = f.name
      const subEl = document.createElement("span")
      if (f.is_locked && !f.is_unlocked) {
        subEl.textContent = "已加密隐藏 · 点击解锁"
      } else {
        const parts: string[] = []
        if (f.subfolder_count > 0) parts.push(`${f.subfolder_count} 个子目录`)
        parts.push(`${f.bookmark_count} 篇书签`)
        subEl.textContent = parts.join(" · ")
      }
      meta.append(nameEl, subEl)
      tile.appendChild(meta)

      tile.addEventListener("click", () => this.navigateTo(f.id))
      tile.addEventListener("contextmenu", (e) => {
        e.preventDefault()
        this.showFolderContextMenu(f, e.clientX, e.clientY)
      })
      this.attachDropTarget(tile, f.id)
      grid.appendChild(tile)
    }

    for (const bm of bms) {
      const tile = document.createElement("div")
      tile.className = "win-tile win-tile--bookmark"
      tile.draggable = true
      tile.addEventListener("dragstart", (e) => {
        e.dataTransfer?.setData("text/readeck-bookmark", bm.id)
        e.dataTransfer!.effectAllowed = "move"
      })

      const menuBtn = document.createElement("button")
      menuBtn.type = "button"
      menuBtn.className = "win-tile--more"
      menuBtn.title = "书签选项"
      menuBtn.textContent = "⋯"
      menuBtn.addEventListener("click", (e) => {
        e.preventDefault()
        e.stopPropagation()
        const rect = menuBtn.getBoundingClientRect()
        this.showBookmarkContextMenu(bm, rect.left, rect.bottom + 4)
      })
      tile.appendChild(menuBtn)

      const link = document.createElement("a")
      link.href = `/bookmarks/${bm.id}`
      link.className = "win-tile--link"

      const preview = document.createElement("div")
      preview.className = "win-tile--preview win-tile--bm-preview"
      const src = bm.resources?.thumbnail?.src || bm.resources?.image?.src
      if (src) {
        const img = document.createElement("img")
        img.src = src
        img.alt = ""
        img.loading = "lazy"
        preview.appendChild(img)
      } else {
        const ph = document.createElement("span")
        ph.className = "win-tile--noimg"
        ph.textContent = (bm.site_name || bm.site || "书签").slice(0, 12)
        preview.appendChild(ph)
      }

      const meta = document.createElement("div")
      meta.className = "win-tile--meta"
      const titleEl = document.createElement("strong")
      titleEl.textContent = bm.title || bm.id
      const siteEl = document.createElement("span")
      siteEl.textContent = bm.site_name || bm.site || "文章"
      meta.append(titleEl, siteEl)

      link.append(preview, meta)
      tile.appendChild(link)
      tile.addEventListener("contextmenu", (e) => {
        e.preventDefault()
        this.showBookmarkContextMenu(bm, e.clientX, e.clientY)
      })
      grid.appendChild(tile)
    }

    return grid
  }

  private buildDetailTable(subFolders: FolderItem[], bms: BookmarkItem[]): HTMLElement {
    const wrap = document.createElement("div")
    wrap.className = "win-table-wrap"
    const table = document.createElement("table")
    table.className = "win-table"
    table.innerHTML = `<thead><tr>
      <th>名称</th>
      <th>类型</th>
      <th>大小 / 来源</th>
      <th>修改时间</th>
      <th>状态</th>
      <th class="text-right">操作</th>
    </tr></thead>`
    const tbody = document.createElement("tbody")

    for (const f of subFolders) {
      const tr = document.createElement("tr")
      tr.className = "win-row win-row--folder"
      const nameTd = document.createElement("td")
      nameTd.className = "win-row--name"
      if (f.cover_url && (!f.is_locked || f.is_unlocked)) {
        const img = document.createElement("img")
        img.src = f.cover_url
        img.className = "win-row--thumb"
        img.alt = ""
        nameTd.appendChild(img)
      } else {
        const ic = document.createElement("span")
        ic.className = "win-row--icon"
        ic.innerHTML = this.folderGlyphSVG(f.is_locked, f.is_unlocked)
        nameTd.appendChild(ic)
      }
      const label = document.createElement("span")
      label.textContent = f.name
      nameTd.appendChild(label)

      const typeTd = document.createElement("td")
      typeTd.textContent = "文件夹"

      const sizeTd = document.createElement("td")
      sizeTd.textContent = f.is_locked && !f.is_unlocked ? "已隐藏" : `${f.bookmark_count} 篇书签`

      const dateTd = document.createElement("td")
      dateTd.textContent = this.fmtDate(f.updated)

      const stateTd = document.createElement("td")
      stateTd.textContent = f.is_locked ? (f.is_unlocked ? "加密 (已解锁)" : "加密隐藏") : "公开"

      const actTd = document.createElement("td")
      actTd.className = "text-right"
      const btn = document.createElement("button")
      btn.type = "button"
      btn.className = "win-row--action"
      btn.textContent = "⋯ 设置"
      btn.addEventListener("click", (e) => {
        e.stopPropagation()
        const r = btn.getBoundingClientRect()
        this.showFolderContextMenu(f, r.left - 80, r.bottom + 4)
      })
      actTd.appendChild(btn)

      tr.append(nameTd, typeTd, sizeTd, dateTd, stateTd, actTd)
      tr.addEventListener("click", () => this.navigateTo(f.id))
      tr.addEventListener("contextmenu", (e) => {
        e.preventDefault()
        this.showFolderContextMenu(f, e.clientX, e.clientY)
      })
      this.attachDropTarget(tr, f.id)
      tbody.appendChild(tr)
    }

    for (const bm of bms) {
      const tr = document.createElement("tr")
      tr.className = "win-row win-row--bookmark"
      tr.draggable = true
      tr.addEventListener("dragstart", (e) => {
        e.dataTransfer?.setData("text/readeck-bookmark", bm.id)
        e.dataTransfer!.effectAllowed = "move"
      })

      const nameTd = document.createElement("td")
      nameTd.className = "win-row--name"
      const src = bm.resources?.thumbnail?.src || bm.resources?.image?.src
      if (src) {
        const img = document.createElement("img")
        img.src = src
        img.className = "win-row--thumb"
        img.alt = ""
        nameTd.appendChild(img)
      }
      const a = document.createElement("a")
      a.href = `/bookmarks/${bm.id}`
      a.textContent = bm.title || bm.id
      nameTd.appendChild(a)

      const typeTd = document.createElement("td")
      typeTd.textContent = bm.type === "video" ? "视频" : bm.type === "photo" ? "图片" : "文章"

      const siteTd = document.createElement("td")
      siteTd.textContent = bm.site_name || bm.site || "-"

      const dateTd = document.createElement("td")
      dateTd.textContent = this.fmtDate(bm.created || bm.updated)

      const stateTd = document.createElement("td")
      stateTd.textContent = bm.reading_time ? `${bm.reading_time} 分钟` : "书签"

      const actTd = document.createElement("td")
      actTd.className = "text-right"
      const btn = document.createElement("button")
      btn.type = "button"
      btn.className = "win-row--action"
      btn.textContent = "⋯"
      btn.addEventListener("click", (e) => {
        e.stopPropagation()
        const r = btn.getBoundingClientRect()
        this.showBookmarkContextMenu(bm, r.left - 110, r.bottom + 4)
      })
      actTd.appendChild(btn)

      tr.append(nameTd, typeTd, siteTd, dateTd, stateTd, actTd)
      tr.addEventListener("contextmenu", (e) => {
        e.preventDefault()
        this.showBookmarkContextMenu(bm, e.clientX, e.clientY)
      })
      tbody.appendChild(tr)
    }

    table.appendChild(tbody)
    wrap.appendChild(table)
    return wrap
  }

  private fmtDate(iso?: string): string {
    if (!iso) return "-"
    const d = new Date(iso)
    if (Number.isNaN(d.getTime())) return "-"
    const pad = (n: number) => (n < 10 ? "0" + n : String(n))
    return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
  }

  private attachDropTarget(el: HTMLElement, targetFolderId: number) {
    el.addEventListener("dragover", (e) => {
      if (e.dataTransfer?.types.includes("text/readeck-bookmark")) {
        e.preventDefault()
        el.classList.add("is-drop-over")
      }
    })
    el.addEventListener("dragleave", () => el.classList.remove("is-drop-over"))
    el.addEventListener("drop", (e) => {
      el.classList.remove("is-drop-over")
      const uid = e.dataTransfer?.getData("text/readeck-bookmark")
      if (uid && targetFolderId !== this.currentFolderId) {
        e.preventDefault()
        void this.assignBookmarksToFolder(targetFolderId, [uid])
      }
    })
  }

  // ---------------------------------------------------------------------------
  // Context Menu (Right-click or top-right "⋯")
  // ---------------------------------------------------------------------------
  private showFolderContextMenu(f: FolderItem, x: number, y: number) {
    const items: Array<{label: string; danger?: boolean; run: () => void}> = []
    if (f.is_locked && !f.is_unlocked) {
      items.push({label: "输入密码解锁并打开", run: () => this.openUnlockModal(f, true)})
    } else {
      items.push({label: "打开文件夹", run: () => this.navigateTo(f.id)})
      items.push({label: "编辑与设置（封面 / 名称 / 加密隐藏）", run: () => void this.openEditFolderModal(f)})
      items.push({label: "添加书签到此文件夹…", run: () => this.openPickerForFolder(f.id, f.name)})
      items.push({label: "在此新建子文件夹…", run: () => this.openCreateModalWithParent(f.id)})
      if (f.is_locked && f.is_unlocked) {
        items.push({label: "立即重新锁定隐藏", run: () => void this.folderAction(f.id, "relock", {})})
      }
      items.push({label: "删除文件夹", danger: true, run: () => void this.deleteFolder(f)})
    }
    this.openMenuAt(items, x, y)
  }

  private showBookmarkContextMenu(bm: BookmarkItem, x: number, y: number) {
    const items: Array<{label: string; danger?: boolean; run: () => void}> = [
      {label: "打开阅读", run: () => (window.location.href = `/bookmarks/${bm.id}`)},
    ]
    const coverSrc = bm.resources?.thumbnail?.src || bm.resources?.image?.src || ""
    if (this.currentFolderId > 0 && coverSrc) {
      items.push({
        label: "设为当前文件夹封面",
        run: () => void this.setFolderCover(this.currentFolderId, coverSrc),
      })
    }
    if (this.currentFolderId > 0) {
      items.push({
        label: "从当前文件夹移出（移回根目录）",
        run: () => void this.assignBookmarksToFolder(0, [bm.id]),
      })
    }
    for (const f of this.folders) {
      if (f.id === this.currentFolderId || (f.is_locked && !f.is_unlocked)) continue
      items.push({
        label: `移动到「${f.name}」`,
        run: () => void this.assignBookmarksToFolder(f.id, [bm.id]),
      })
    }
    this.openMenuAt(items, x, y)
  }

  private openMenuAt(items: Array<{label: string; danger?: boolean; run: () => void}>, x: number, y: number) {
    const menu = this.ctxMenuTarget
    menu.innerHTML = ""
    for (const it of items) {
      const btn = document.createElement("button")
      btn.type = "button"
      btn.className = "win-ctx-item" + (it.danger ? " is-danger" : "")
      btn.textContent = it.label
      btn.addEventListener("click", (e) => {
        e.stopPropagation()
        this.hideContextMenu()
        it.run()
      })
      menu.appendChild(btn)
    }
    menu.hidden = false
    const vw = window.innerWidth
    const vh = window.innerHeight
    const mw = 240
    const mh = Math.min(items.length * 38 + 12, 360)
    menu.style.left = `${Math.max(8, Math.min(x, vw - mw - 12))}px`
    menu.style.top = `${Math.max(8, Math.min(y, vh - mh - 12))}px`
  }

  private hideContextMenu() {
    if (this.hasCtxMenuTarget) {
      this.ctxMenuTarget.hidden = true
    }
  }
  declare readonly hasCtxMenuTarget: boolean

  // ---------------------------------------------------------------------------
  // Create / Edit / Unlock Folder Modal
  // ---------------------------------------------------------------------------
  openCreateModal() {
    this.openCreateModalWithParent(this.currentFolderId)
  }

  private openCreateModalWithParent(parentId: number) {
    this.editMode = "create"
    this.editingFolder = null
    this.createParentId = parentId
    const parentName = parentId > 0 ? this.folders.find((f) => f.id === parentId)?.name : "根目录"
    this.editTitleTarget.textContent = `新建文件夹（位于：${parentName || "根目录"}）`
    this.editBodyTarget.innerHTML = `
      <label class="win-field">
        <span>文件夹名称</span>
        <input type="text" name="name" class="form-input w-full" required maxlength="128" placeholder="例如：技术精选 / 私密收藏"/>
      </label>
      <label class="win-field">
        <span>显示封面图片 URL（可选，留空显示文件夹图标）</span>
        <input type="text" name="cover_url" class="form-input w-full" placeholder="https://... 或创建后一键选用书签封面"/>
      </label>
      <label class="win-field">
        <span>加密隐藏密码（可选，设置至少 4 位密码后在未读/全部书签中彻底隐藏）</span>
        <input type="password" name="password" class="form-input w-full" placeholder="留空为普通公开文件夹"/>
      </label>
    `
    this.editDialogTarget.showModal()
  }

  private async openEditFolderModal(folder: FolderItem) {
    this.editMode = "edit"
    this.editingFolder = folder
    this.editTitleTarget.textContent = `编辑文件夹「${folder.name}」`

    // Fetch up to 8 bookmarks inside this folder to offer one-click cover thumbnails
    let coverThumbsHTML = ""
    try {
      const rsp = await fetch(`${this.bookmarksUrlValue}?folder=${folder.id}&limit=8`, {
        headers: {Accept: "application/json"},
        credentials: "same-origin",
      })
      if (rsp.ok) {
        const list = (await rsp.json()) as BookmarkItem[]
        const thumbs = list
          .map((b) => b.resources?.thumbnail?.src || b.resources?.image?.src || "")
          .filter((u) => !!u)
        if (thumbs.length > 0) {
          coverThumbsHTML =
            `<div class="win-cover-picks"><span>一键选用文件夹内书签封面：</span><div class="win-cover-picks--row">` +
            thumbs
              .map(
                (u) =>
                  `<button type="button" class="win-cover-pick" data-pick-cover="${this.escAttr(u)}"><img src="${this.escAttr(u)}" alt=""/></button>`,
              )
              .join("") +
            `</div></div>`
        }
      }
    } catch {
      // ignore cover suggestions failure
    }

    const lockSection = folder.is_locked
      ? `<div class="win-field">
          <span>加密隐藏设置（当前：已开启加密隐藏）</span>
          <select name="lock_action" class="form-select w-full">
            <option value="">保持当前加密状态</option>
            <option value="relock">保存后立即重新锁定并隐藏</option>
            <option value="lock">修改加密密码</option>
            <option value="clear">取消加密隐藏（恢复公开）</option>
          </select>
        </div>
        <label class="win-field">
          <span>密码（修改密码填新密码；取消加密填原密码）</span>
          <input type="password" name="password" class="form-input w-full" placeholder="仅修改或取消加密时填写"/>
        </label>`
      : `<div class="win-field">
          <span>加密隐藏设置（当前：未加密）</span>
          <select name="lock_action" class="form-select w-full">
            <option value="">不开启加密</option>
            <option value="lock">开启加密并全站隐藏此文件夹内书签</option>
          </select>
        </div>
        <label class="win-field">
          <span>设置加密密码（至少 4 位）</span>
          <input type="password" name="password" class="form-input w-full" placeholder="开启加密时必填"/>
        </label>`

    this.editBodyTarget.innerHTML = `
      <label class="win-field">
        <span>文件夹名称</span>
        <input type="text" name="name" class="form-input w-full" required maxlength="128" value="${this.escAttr(folder.name)}"/>
      </label>
      <label class="win-field">
        <span>显示封面图片 URL（清空可恢复默认文件夹图标）</span>
        <div class="flex gap-2">
          <input type="text" name="cover_url" id="win-edit-cover-input" class="form-input flex-1" value="${this.escAttr(folder.cover_url || "")}" placeholder="粘贴图片地址或点击下方书签缩略图"/>
          <button type="button" class="btn-outlined px-3 rounded-lg text-xs" id="win-clear-cover-btn">清除封面</button>
        </div>
      </label>
      ${coverThumbsHTML}
      ${lockSection}
    `

    const coverInput = this.editBodyTarget.querySelector<HTMLInputElement>("#win-edit-cover-input")
    this.editBodyTarget.querySelector("#win-clear-cover-btn")?.addEventListener("click", () => {
      if (coverInput) coverInput.value = ""
    })
    this.editBodyTarget.querySelectorAll<HTMLButtonElement>("[data-pick-cover]").forEach((b) => {
      b.addEventListener("click", () => {
        if (coverInput) coverInput.value = b.dataset.pickCover || ""
      })
    })

    this.editDialogTarget.showModal()
  }

  private openUnlockModal(folder: FolderItem, enterAfter: boolean) {
    this.editMode = "unlock"
    this.editingFolder = folder
    this.editDialogTarget.dataset.enterAfter = enterAfter ? "1" : "0"
    this.editTitleTarget.textContent = `解锁加密文件夹「${folder.name}」`
    this.editBodyTarget.innerHTML = `
      <label class="win-field">
        <span>请输入文件夹密码</span>
        <input type="password" name="password" class="form-input w-full" required autofocus placeholder="输入密码解锁本会话"/>
      </label>
    `
    this.editDialogTarget.showModal()
  }

  closeEditModal() {
    this.editDialogTarget.close()
  }

  async submitEditForm(event: Event) {
    event.preventDefault()
    const form = event.target as HTMLFormElement
    const fd = new FormData(form)
    try {
      if (this.editMode === "create") {
        const rsp = await fetch(this.foldersUrlValue, {
          method: "POST",
          headers: {"Content-Type": "application/json", Accept: "application/json"},
          credentials: "same-origin",
          body: JSON.stringify({
            name: String(fd.get("name") || "").trim(),
            parent_id: this.createParentId > 0 ? this.createParentId : null,
            cover_url: String(fd.get("cover_url") || "").trim(),
            password: String(fd.get("password") || "").trim(),
          }),
        })
        const data = await rsp.json()
        if (!rsp.ok) throw new Error(data.error || `HTTP ${rsp.status}`)
      } else if (this.editMode === "edit" && this.editingFolder) {
        const lockAction = String(fd.get("lock_action") || "")
        const pw = String(fd.get("password") || "")
        const rsp = await fetch(`${this.foldersUrlValue}/${this.editingFolder.id}/update`, {
          method: "POST",
          headers: {"Content-Type": "application/json", Accept: "application/json"},
          credentials: "same-origin",
          body: JSON.stringify({
            name: String(fd.get("name") || "").trim(),
            cover_url: String(fd.get("cover_url") || "").trim(),
            lock_action: lockAction,
            password: pw,
            current_password: pw,
          }),
        })
        const data = await rsp.json()
        if (!rsp.ok) throw new Error(data.error || `HTTP ${rsp.status}`)
      } else if (this.editMode === "unlock" && this.editingFolder) {
        const rsp = await fetch(`${this.foldersUrlValue}/${this.editingFolder.id}/unlock`, {
          method: "POST",
          headers: {"Content-Type": "application/json", Accept: "application/json"},
          credentials: "same-origin",
          body: JSON.stringify({password: String(fd.get("password") || "")}),
        })
        const data = await rsp.json()
        if (!rsp.ok) throw new Error(data.error || "密码错误")
        this.editDialogTarget.close()
        if (this.editDialogTarget.dataset.enterAfter === "1") {
          this.currentFolderId = this.editingFolder.id
        }
        await this.reloadAll()
        return
      }
      this.editDialogTarget.close()
      await this.reloadAll()
    } catch (err) {
      alert(err instanceof Error ? err.message : String(err))
    }
  }

  private async setFolderCover(folderId: number, coverUrl: string) {
    const rsp = await fetch(`${this.foldersUrlValue}/${folderId}/cover`, {
      method: "POST",
      headers: {"Content-Type": "application/json", Accept: "application/json"},
      credentials: "same-origin",
      body: JSON.stringify({cover_url: coverUrl}),
    })
    if (rsp.ok) {
      await this.reloadAll()
    }
  }

  private async folderAction(folderId: number, action: string, payload: Record<string, unknown>) {
    const rsp = await fetch(`${this.foldersUrlValue}/${folderId}/${action}`, {
      method: "POST",
      headers: {"Content-Type": "application/json", Accept: "application/json"},
      credentials: "same-origin",
      body: JSON.stringify(payload),
    })
    if (!rsp.ok) {
      const d = await rsp.json().catch(() => ({}))
      alert(d.error || `操作失败 (HTTP ${rsp.status})`)
      return
    }
    await this.reloadAll()
  }

  private async deleteFolder(f: FolderItem) {
    if (!confirm(`确定要删除文件夹「${f.name}」吗？里面的书签不会被删除，会自动移回根目录。`)) {
      return
    }
    const rsp = await fetch(`${this.foldersUrlValue}/${f.id}`, {
      method: "DELETE",
      headers: {Accept: "application/json"},
      credentials: "same-origin",
    })
    if (!rsp.ok) {
      const d = await rsp.json().catch(() => ({}))
      alert(d.error || `删除失败 (HTTP ${rsp.status})`)
      return
    }
    if (this.currentFolderId === f.id) {
      this.currentFolderId = f.parent_id || 0
    }
    await this.reloadAll()
  }

  private async assignBookmarksToFolder(folderId: number, uids: string[]) {
    const rsp = await fetch(`${this.foldersUrlValue}/${folderId}/bookmarks`, {
      method: "POST",
      headers: {"Content-Type": "application/json", Accept: "application/json"},
      credentials: "same-origin",
      body: JSON.stringify({bookmark_ids: uids}),
    })
    if (!rsp.ok) {
      const d = await rsp.json().catch(() => ({}))
      alert(d.error || `移动书签失败 (HTTP ${rsp.status})`)
      return
    }
    await this.reloadAll()
  }

  // ---------------------------------------------------------------------------
  // Add Bookmarks Picker Modal
  // ---------------------------------------------------------------------------
  openAddBookmarksModal() {
    if (this.currentFolderId === 0) {
      const first = this.childFolders().find((f) => !f.is_locked || f.is_unlocked)
      if (!first) {
        alert("请先新建或点进一个文件夹，再将想要的书签添加进去。")
        return
      }
      this.openPickerForFolder(first.id, first.name)
      return
    }
    const cur = this.folders.find((f) => f.id === this.currentFolderId)
    this.openPickerForFolder(this.currentFolderId, cur?.name || "当前文件夹")
  }

  private openPickerForFolder(folderId: number, folderName: string) {
    this.pickerTargetFolderId = folderId
    this.pickerSelected.clear()
    this.pickerTitleTarget.textContent = `添加书签到「${folderName}」`
    this.pickerSearchTarget.value = ""
    this.updatePickerCount()
    this.pickerDialogTarget.showModal()
    void this.loadPickerBookmarks("")
  }

  closePickerModal() {
    this.pickerDialogTarget.close()
  }

  searchPickerBookmarks() {
    if (this.pickerTimer) window.clearTimeout(this.pickerTimer)
    this.pickerTimer = window.setTimeout(() => {
      void this.loadPickerBookmarks(this.pickerSearchTarget.value.trim())
    }, 220)
  }

  private async loadPickerBookmarks(search: string) {
    this.pickerListTarget.innerHTML = '<div class="p-4 text-center text-sm text-gray-500">正在加载书签…</div>'
    const q = search ? `?limit=60&search=${encodeURIComponent(search)}` : "?limit=60"
    const rsp = await fetch(this.bookmarksUrlValue + q, {
      headers: {Accept: "application/json"},
      credentials: "same-origin",
    })
    if (!rsp.ok) {
      this.pickerListTarget.innerHTML = '<div class="p-4 text-center text-sm text-red-600">加载书签失败</div>'
      return
    }
    const list = (await rsp.json()) as BookmarkItem[]
    this.pickerListTarget.innerHTML = ""
    if (list.length === 0) {
      this.pickerListTarget.innerHTML = '<div class="p-4 text-center text-sm text-gray-500">没有匹配的书签</div>'
      return
    }
    for (const bm of list) {
      const row = document.createElement("label")
      row.className = "win-picker--row"
      const cb = document.createElement("input")
      cb.type = "checkbox"
      cb.checked = this.pickerSelected.has(bm.id)
      cb.addEventListener("change", () => {
        if (cb.checked) this.pickerSelected.add(bm.id)
        else this.pickerSelected.delete(bm.id)
        this.updatePickerCount()
      })
      row.appendChild(cb)

      const src = bm.resources?.thumbnail?.src || bm.resources?.image?.src
      if (src) {
        const img = document.createElement("img")
        img.src = src
        img.alt = ""
        row.appendChild(img)
      }
      const info = document.createElement("div")
      info.className = "win-picker--info"
      const t = document.createElement("strong")
      t.textContent = bm.title || bm.id
      const s = document.createElement("span")
      s.textContent = bm.site_name || bm.site || ""
      info.append(t, s)
      row.appendChild(info)
      this.pickerListTarget.appendChild(row)
    }
  }

  private updatePickerCount() {
    this.pickerCountTarget.textContent = `已选 ${this.pickerSelected.size} 项`
  }

  async confirmAddBookmarks() {
    if (this.pickerSelected.size === 0) {
      this.pickerDialogTarget.close()
      return
    }
    const ids = Array.from(this.pickerSelected)
    this.pickerDialogTarget.close()
    await this.assignBookmarksToFolder(this.pickerTargetFolderId, ids)
  }

  private escAttr(s: string): string {
    return s
      .replace(/&/g, "&amp;")
      .replace(/"/g, "&quot;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
  }
}
