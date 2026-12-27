// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only
//
// Readeck 剪藏助手 — popup 轻量界面。
// 点击保存后立即把任务交给后台 Service Worker（background.js），
// 即使立刻点击空白处关闭弹窗或切换标签页，抓取与上传也不会中断。

const $ = (id) => document.getElementById(id)
const statusEl = () => $("status")

function setStatus(text, kind) {
  const el = statusEl()
  el.textContent = text || ""
  el.className = kind || ""
}

function renderTask(task) {
  if (!task || !task.text) return
  // Only show recent status (within 2 minutes)
  if (task.updatedAt && Date.now() - task.updatedAt > 120000) return
  const kind = task.state === "ok" ? "ok" : task.state === "err" ? "err" : ""
  setStatus(task.text, kind)
  $("save").disabled = task.state === "running"
}

async function loadSettings() {
  const {
    server = "",
    token = "",
    inline = true,
    scroll = true,
    keepFull = false,
    lastTask = null,
  } = await chrome.storage.local.get([
    "server",
    "token",
    "inline",
    "scroll",
    "keepFull",
    "lastTask",
  ])
  $("server").value = server
  $("token").value = token
  $("inline").checked = inline
  $("scroll").checked = scroll
  if ($("keepFull")) {
    $("keepFull").checked = keepFull
  }
  renderTask(lastTask)
}

async function saveSettings() {
  const server = $("server").value.trim().replace(/\/+$/, "")
  const token = $("token").value.trim()
  const inline = $("inline").checked
  const scroll = $("scroll").checked
  const keepFull = $("keepFull") ? $("keepFull").checked : false
  await chrome.storage.local.set({server, token, inline, scroll, keepFull})
  setStatus("设置已保存", "ok")
}

async function savePage() {
  const server = $("server").value.trim().replace(/\/+$/, "")
  const token = $("token").value.trim()
  if (!server || !token) {
    setStatus("请先填写服务器地址和 API 令牌", "err")
    return
  }

  const inline = $("inline").checked
  const scroll = $("scroll").checked
  const keepFull = $("keepFull") ? $("keepFull").checked : false

  await chrome.storage.local.set({server, token, inline, scroll, keepFull})

  const [tab] = await chrome.tabs.query({active: true, currentWindow: true})
  if (!tab || !tab.id || !/^https?:/.test(tab.url || "")) {
    setStatus("当前标签页无法剪藏（只支持 http/https 页面）", "err")
    return
  }

  $("save").disabled = true
  setStatus("已转入后台保存，可随时关闭弹窗或切换页面…")

  try {
    await chrome.runtime.sendMessage({
      type: "startClip",
      tabId: tab.id,
      tabUrl: tab.url,
      server,
      token,
      inline,
      scroll,
      keepFull,
    })
  } catch (err) {
    $("save").disabled = false
    setStatus(String(err && err.message ? err.message : err), "err")
  }
}

chrome.storage.onChanged.addListener((changes, area) => {
  if (area === "local" && changes.lastTask) {
    renderTask(changes.lastTask.newValue)
  }
})

$("save").addEventListener("click", savePage)
$("settings").addEventListener("click", saveSettings)
loadSettings()
