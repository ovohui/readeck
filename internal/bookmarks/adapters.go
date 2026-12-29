// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package bookmarks

import (
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"codeberg.org/readeck/readeck/configs"
)

var (
	adaptersMu       sync.Mutex
	adapterNameValid = regexp.MustCompile(`^[a-zA-Z0-9._-]+$`)
)

// SiteAdapter describes one user-managed site extraction adapter stored in <data_dir>/adapters.
type SiteAdapter struct {
	Name        string
	FileName    string
	Enabled     bool
	Size        int64
	ModTime     time.Time
	Description string
	Domains     string
}

// AdaptersDir returns the persistent directory holding hot-reloadable site adapters.
func AdaptersDir() string {
	return filepath.Join(configs.Config.Main.DataDirectory, "adapters")
}

// EnsureAdaptersDir ensures the adapters directory exists.
func EnsureAdaptersDir() error {
	return os.MkdirAll(AdaptersDir(), 0o750)
}

func sanitizeAdapterName(raw string) (string, error) {
	name := strings.TrimSpace(raw)
	name = strings.TrimSuffix(name, ".disabled")
	name = strings.TrimSuffix(name, ".js")
	if name == "" || !adapterNameValid.MatchString(name) || strings.Contains(name, "..") {
		return "", errors.New("适配器名称只能包含字母、数字、点、横线和下划线")
	}
	return name, nil
}

// ListAdapters scans AdaptersDir and returns all enabled and disabled adapters.
func ListAdapters() ([]*SiteAdapter, error) {
	if err := EnsureAdaptersDir(); err != nil {
		return nil, err
	}
	entries, err := os.ReadDir(AdaptersDir())
	if err != nil {
		return nil, err
	}
	res := make([]*SiteAdapter, 0, len(entries))
	for _, entry := range entries {
		if entry.IsDir() {
			continue
		}
		fn := entry.Name()
		enabled := false
		var baseName string
		switch {
		case strings.HasSuffix(fn, ".js"):
			enabled = true
			baseName = strings.TrimSuffix(fn, ".js")
		case strings.HasSuffix(fn, ".js.disabled"):
			enabled = false
			baseName = strings.TrimSuffix(fn, ".js.disabled")
		default:
			continue
		}
		info, err := entry.Info()
		if err != nil {
			continue
		}
		ad := &SiteAdapter{
			Name:     baseName,
			FileName: fn,
			Enabled:  enabled,
			Size:     info.Size(),
			ModTime:  info.ModTime(),
		}
		if raw, err := os.ReadFile(filepath.Join(AdaptersDir(), fn)); err == nil {
			ad.Description, ad.Domains = parseAdapterHeader(string(raw))
		}
		res = append(res, ad)
	}
	sort.Slice(res, func(i, j int) bool {
		return res[i].Name < res[j].Name
	})
	return res, nil
}

func parseAdapterHeader(src string) (desc, domains string) {
	lines := strings.Split(src, "\n")
	for i := 0; i < len(lines) && i < 30; i++ {
		line := strings.TrimSpace(lines[i])
		if strings.HasPrefix(line, "// @desc:") {
			desc = strings.TrimSpace(strings.TrimPrefix(line, "// @desc:"))
		} else if strings.HasPrefix(line, "// @domains:") {
			domains = strings.TrimSpace(strings.TrimPrefix(line, "// @domains:"))
		}
	}
	return
}

// ReadAdapter reads an adapter's JS source code.
func ReadAdapter(name string) (string, bool, error) {
	clean, err := sanitizeAdapterName(name)
	if err != nil {
		return "", false, err
	}
	pEnabled := filepath.Join(AdaptersDir(), clean+".js")
	if data, err := os.ReadFile(pEnabled); err == nil {
		return string(data), true, nil
	}
	pDisabled := filepath.Join(AdaptersDir(), clean+".js.disabled")
	if data, err := os.ReadFile(pDisabled); err == nil {
		return string(data), false, nil
	}
	return "", false, os.ErrNotExist
}

// SaveAdapter creates or updates an adapter and invalidates the script cache for hot reload.
func SaveAdapter(name, content string, enabled bool) error {
	clean, err := sanitizeAdapterName(name)
	if err != nil {
		return err
	}
	if strings.TrimSpace(content) == "" {
		return errors.New("适配器脚本内容不能为空")
	}
	if err := EnsureAdaptersDir(); err != nil {
		return err
	}
	pEnabled := filepath.Join(AdaptersDir(), clean+".js")
	pDisabled := filepath.Join(AdaptersDir(), clean+".js.disabled")
	target := pEnabled
	other := pDisabled
	if !enabled {
		target = pDisabled
		other = pEnabled
	}
	if err := os.WriteFile(target, []byte(content), 0o644); err != nil {
		return err
	}
	_ = os.Remove(other)
	ResetContentScriptCache()
	return nil
}

// ToggleAdapter enables or disables an adapter and triggers hot reload.
func ToggleAdapter(name string) error {
	src, enabled, err := ReadAdapter(name)
	if err != nil {
		return err
	}
	return SaveAdapter(name, src, !enabled)
}

// DeleteAdapter deletes an adapter file and triggers hot reload.
func DeleteAdapter(name string) error {
	clean, err := sanitizeAdapterName(name)
	if err != nil {
		return err
	}
	_ = os.Remove(filepath.Join(AdaptersDir(), clean+".js"))
	_ = os.Remove(filepath.Join(AdaptersDir(), clean+".js.disabled"))
	ResetContentScriptCache()
	return nil
}

// ResetContentScriptCache clears compiled script cache so next extraction hot-reloads everything.
func ResetContentScriptCache() {
	adaptersMu.Lock()
	defer adaptersMu.Unlock()
	contentScripts = contentScriptRegistry{}
}

// AdapterTemplateJS returns the downloadable template for writing a custom site adapter.
const AdapterTemplateJS = `// @desc: 示例站点自定义整理适配器（请修改为目标网站说明）
// @domains: example.com, m.example.com
//
// 使用说明：
// 1. priority 设为 20（高于内置脚本的 10），命中 isActive() 时优先执行本适配器。
// 2. 未命中的站点会自动回退到 Readeck 内置通用提取器。
// 3. 修改保存后自动热重载生效，无需重启服务端。

exports.priority = 20

/**
 * 匹配目标网站域名（支持正则或精确匹配）
 * @returns {boolean}
 */
exports.isActive = function () {
  return /(^|\.)example\.com$/.test($.domain)
}

/**
 * 在 Readability 抽取前整理 DOM（推荐在这里清洗噪音、重建干净正文并写入 og:image 封面）
 * @param {Node} document
 */
exports.documentLoaded = function (document) {
  // 1. 移除广告、评论、侧边栏等噪音
  var removeSelectors = ["header", "footer", "nav", ".ads", ".comments", ".sidebar"]
  for (var i = 0; i < removeSelectors.length; i++) {
    var nodes = document.querySelectorAll(removeSelectors[i])
    for (var j = 0; j < nodes.length; j++) {
      if (nodes[j].parentNode) {
        nodes[j].parentNode.removeChild(nodes[j])
      }
    }
  }

  // 2. 定位正文容器（请根据目标网站 DOM 调整选择器）
  var main = document.querySelector("article, .article-content, #content")
  if (!main) {
    return
  }

  // 3. 修复懒加载图片（如 data-src / data-original）
  var imgs = main.querySelectorAll("img")
  var cover = ""
  for (var k = 0; k < imgs.length; k++) {
    var realSrc = imgs[k].getAttribute("data-src") || imgs[k].getAttribute("data-original") || imgs[k].getAttribute("src")
    if (realSrc) {
      imgs[k].setAttribute("src", realSrc)
      if (!cover && /^https?:\/\//.test(realSrc)) {
        cover = realSrc
      }
    }
  }

  // 4. 设置封面与保留完整内容标记
  var head = document.querySelector("head")
  if (head && cover) {
    var m = document.createElement("meta")
    m.setAttribute("property", "og:image")
    m.setAttribute("content", cover)
    head.appendChild(m)
  }
  if (head) {
    var keep = document.createElement("meta")
    keep.setAttribute("name", "readeck:keep-content")
    keep.setAttribute("content", "1")
    head.appendChild(keep)
  }

  // 5. 重建干净正文
  if (document.body) {
    document.body.innerHTML = "<article>" + main.innerHTML + "</article>"
  }
}
`

// AdapterAIGuideMD returns a prompt guide that users can fill in and hand to any AI.
const AdapterAIGuideMD = `# Readeck 网站整理适配器编写指南（AI 提示词模板）

请将下方【目标网站信息】填写完毕后，整篇发给任意 AI（如 ChatGPT / Claude / DeepSeek / Gemini），AI 会为你生成可直接导入 Readeck「网站适配器」的热重载 ` + "`.js`" + ` 文件。

## 目标网站信息（请填写）
- 网站名称：
- 目标域名（含移动端域名）：
- 示例文章链接：
- 当前保存后的主要问题（如缺封面 / 含评论噪音 / 图片懒加载未还原 / 动图变静图 / 排版错乱）：
- 示例页面关键 HTML 片段（可粘贴正文外层 DOM 或内联 JSON 变量名）：

## 给 AI 的开发规范
1. 输出一个完整的单文件 ES5 JavaScript 脚本（Goja 运行时兼容，不要使用浏览器独有 API 或 ES Modules）。
2. 文件前两行必须包含元注释：
   ` + "`// @desc: <简短说明>`" + `
   ` + "`// @domains: <逗号分隔域名>`" + `
3. 导出 ` + "`exports.priority = 20`" + ` 和 ` + "`exports.isActive = function () { return /.../.test($.domain) }`" + `。
4. 在 ` + "`exports.documentLoaded = function (document) { ... }`" + ` 中：
   - 可用全局变量：` + "`$.domain`" + `、` + "`$.url`" + `、` + "`$.title`" + `。
   - 清洗广告、侧边栏、登录遮罩、评论区。
   - 将懒加载图片属性（` + "`data-src`" + ` / ` + "`data-original`" + `）还原到 ` + "`src`" + `。
   - 写入 ` + "`<meta property=\"og:image\" content=\"...\">`" + ` 作为书签封面。
   - 若直接重建了干净的 ` + "`document.body.innerHTML`" + `，请写入 ` + "`<meta name=\"readeck:keep-content\" content=\"1\">`" + ` 避免 Readability 误删正文或视频。
5. 只输出最终可直接保存为 ` + "`xxx.js`" + ` 的纯代码。
`
