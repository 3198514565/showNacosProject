const API_BASE = (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '')
const MEDIA_BASE = `${API_BASE}/api/media`

/** 娱乐媒体接口始终请求真实后端，不走 Mock */
async function request(path, options = {}) {
  const response = await fetch(`${MEDIA_BASE}${path}`, {
    headers: { Accept: 'application/json', ...(options.body ? { 'Content-Type': 'application/json' } : {}) },
    ...options,
  })
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }
  const payload = await response.json()
  if (payload.code !== 0) {
    throw new Error(payload.message || '接口返回异常')
  }
  return payload.data
}

export function previewGallery(url) {
  return request('/gallery/preview', { method: 'POST', body: JSON.stringify({ url }) })
}

/** 解析漫画 / 图片站点目录页，一次拿到多个作品或章节 */
export function fetchGalleryToc(url) {
  return request('/gallery/toc', { method: 'POST', body: JSON.stringify({ url }) })
}

/** 解析漫画作品详情页，拿到封面与章节列表 */
export function fetchComicChapters(url) {
  return request('/comic/chapters', { method: 'POST', body: JSON.stringify({ url }) })
}

/** 多图直链：反爬 / 纯 JS 页面无法解析时，直接用手动复制的图片地址 */
export function previewGalleryUrls(urls) {
  return request('/gallery/urls', { method: 'POST', body: JSON.stringify({ urls }) })
}

/** 换源检索：原站点是登录 / 会员付费墙时，用作品名在其他公开站点找同一部作品 */
export function findAlternatives({ url = '', keyword = '', templates = [], sites = [] } = {}) {
  return request('/alternatives', {
    method: 'POST',
    body: JSON.stringify({ url, keyword, templates, sites }),
  })
}

/** 解析视频站点列表页，一次拿到多个视频条目 */
export function fetchVideoToc(url) {
  return request('/video/toc', { method: 'POST', body: JSON.stringify({ url }) })
}

/** 已保存的站点登录会话（需要登录才能看的漫画 / 图片站点） */
export function listSiteSessions() {
  return request('/session')
}

/** 粘贴浏览器里登录后的 Cookie，保存该站点的登录态 */
export function saveSiteSession({ host, cookie, userAgent = '', note = '' }) {
  return request('/session', {
    method: 'POST',
    body: JSON.stringify({ host, cookie, userAgent, note }),
  })
}

/** 删除某个站点的登录态 */
export function deleteSiteSession(host) {
  return request(`/session?host=${encodeURIComponent(host)}`, { method: 'DELETE' })
}

/** 账号登录：服务端提交站点登录表单并保存 Cookie */
export function loginSite(payload) {
  return request('/session/login', { method: 'POST', body: JSON.stringify(payload) })
}

/** 用已保存的登录态访问目标页面，验证登录是否仍有效 */
export function verifySiteSession(url) {
  return request('/session/verify', { method: 'POST', body: JSON.stringify({ url }) })
}

export function previewVideo(url) {
  return request('/video/preview', { method: 'POST', body: JSON.stringify({ url }) })
}

/**
 * 远程资源代理地址：图片与视频都经过后端转发，规避防盗链与 CORS。
 */
export function mediaProxyUrl(url, { referer, download = false } = {}) {
  const params = new URLSearchParams({ url })
  if (referer) {
    params.set('referer', referer)
  }
  if (download) {
    params.set('download', 'true')
  }
  return `${MEDIA_BASE}/proxy?${params.toString()}`
}

/** 媒体库文件地址：页面内回看与下载共用 */
export function libraryFileUrl(kind, name, download = false) {
  const params = new URLSearchParams({ kind, name })
  if (download) {
    params.set('download', 'true')
  }
  return `${MEDIA_BASE}/library/file?${params.toString()}`
}

/** 已下载的图片 / 视频列表 */
export function listLibrary(kind = 'image') {
  return request(`/library?kind=${encodeURIComponent(kind)}`)
}

/** 把远程资源抓取后存入媒体库，下载与页面展示共用同一份文件 */
export function saveToLibrary(url, { referer = '', kind = 'image' } = {}) {
  return request('/library/save', {
    method: 'POST',
    body: JSON.stringify({ url, referer, kind }),
  })
}

/**
 * 图生文：上传图片交给后端视觉大模型解析，未配置 Key 或调用失败时后端自动走本地兜底。
 * 返回 { prompt, source: 'llm' | 'local', message }
 */
export async function extractImagePrompt(file) {
  const form = new FormData()
  form.append('file', file)
  const response = await fetch(`${MEDIA_BASE}/prompt/extract`, {
    method: 'POST',
    headers: { Accept: 'application/json' },
    body: form,
  })
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }
  const payload = await response.json()
  if (payload.code !== 0) {
    throw new Error(payload.message || '图片解析失败')
  }
  return payload.data
}

/** 上传本地选择的文件到媒体库，下载后页面可回看 */
export async function uploadToLibrary(file, kind = 'image') {
  const form = new FormData()
  form.append('file', file)
  form.append('kind', kind)
  const response = await fetch(`${MEDIA_BASE}/library/upload`, {
    method: 'POST',
    headers: { Accept: 'application/json' },
    body: form,
  })
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }
  const payload = await response.json()
  if (payload.code !== 0) {
    throw new Error(payload.message || '上传失败')
  }
  return payload.data
}

/** 删除媒体库中的文件 */
export async function deleteLibraryItem(kind, name) {
  const params = new URLSearchParams({ kind, name })
  const response = await fetch(`${MEDIA_BASE}/library/file?${params.toString()}`, {
    method: 'DELETE',
    headers: { Accept: 'application/json' },
  })
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }
  const payload = await response.json()
  if (payload.code !== 0) {
    throw new Error(payload.message || '删除失败')
  }
  return payload.data
}

/**
 * 图集打包下载：POST 请求返回 ZIP，前端触发浏览器下载。
 */
export async function downloadGalleryZip(url, maxPages = 20) {
  return postZip('/gallery/download', { url, maxPages })
}

/** 按图片直链打包下载 */
export async function downloadGalleryZipUrls(urls) {
  return postZip('/gallery/download-urls', { urls })
}

async function postZip(path, payload) {
  const response = await fetch(`${MEDIA_BASE}${path}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/zip, application/json' },
    body: JSON.stringify(payload),
  })
  const contentType = response.headers.get('content-type') || ''
  if (contentType.includes('application/json')) {
    const data = await response.json().catch(() => null)
    throw new Error(data?.message || '打包下载失败')
  }
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }
  const blob = await response.blob()
  const filename = parseFilename(response.headers.get('content-disposition')) || 'gallery.zip'
  triggerDownload(blob, filename)
  return { size: blob.size, filename }
}

function parseFilename(disposition) {
  if (!disposition) {
    return ''
  }
  const encoded = /filename\*=UTF-8''([^;]+)/i.exec(disposition)
  if (encoded) {
    try {
      return decodeURIComponent(encoded[1].trim().replace(/"/g, ''))
    } catch (error) {
      return encoded[1].trim()
    }
  }
  const plain = /filename="?([^";]+)"?/i.exec(disposition)
  return plain ? plain[1].trim() : ''
}

function triggerDownload(blob, filename) {
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  document.body.appendChild(anchor)
  anchor.click()
  anchor.remove()
  setTimeout(() => URL.revokeObjectURL(url), 2000)
}

/**
 * 把后端文件直接存到本地，绕开浏览器下载器（迅雷等会接管 http(s) 下载链接）：
 * 1. 支持文件选择对话框时（Edge / Chrome）直接写入所选位置；
 * 2. 否则先取成 blob 再用 blob: 链接保存。
 */
export async function saveFileToDisk(url, filename) {
  const response = await fetch(url)
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }
  const blob = await response.blob()
  const name = filename || parseFilename(response.headers.get('content-disposition')) || 'download'
  if (typeof window.showSaveFilePicker === 'function') {
    try {
      const handle = await window.showSaveFilePicker({ suggestedName: name })
      const writable = await handle.createWritable()
      await writable.write(blob)
      await writable.close()
      return name
    } catch (err) {
      // 用户取消保存时不再落盘
      if (err?.name === 'AbortError') {
        return ''
      }
    }
  }
  triggerDownload(blob, name)
  return name
}
