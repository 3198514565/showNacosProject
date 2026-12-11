const API_BASE = (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '')
const LAB_BASE = `${API_BASE}/api/media/lab/comic`

async function request(path, payload) {
  const response = await fetch(`${LAB_BASE}${path}`, {
    method: 'POST',
    headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
  })
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }
  const result = await response.json()
  if (result.code !== 0) {
    throw new Error(result.message || '接口返回异常')
  }
  return result.data
}

async function get(path) {
  const response = await fetch(`${LAB_BASE}${path}`, { headers: { Accept: 'application/json' } })
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }
  const result = await response.json()
  if (result.code !== 0) {
    throw new Error(result.message || '接口返回异常')
  }
  return result.data
}

/** 已下载漫画：按作品分页，封面地址同步适配真实后端前缀 */
export async function fetchComicLabLibrary(page = 1, size = 6) {
  const data = await get(`/library?page=${page}&size=${size}`)
  return {
    ...data,
    books: (data.books || []).map((book) => ({
      ...book,
      coverUrl: book.coverUrl ? `${API_BASE}${book.coverUrl}` : '',
    })),
  }
}

/** 一本漫画的章节与有序图片文件名 */
export function fetchComicLabBook(targetId, workId) {
  return get(`/library/${encodeURIComponent(targetId)}/works/${workId}`)
}

export function comicLabImageUrl(targetId, workId, chapterId, filename) {
  const path = `${LAB_BASE}/library/${encodeURIComponent(targetId)}/works/${workId}/chapters/${chapterId}/images/${encodeURIComponent(filename)}`
  // mpegts.js 会在 Web Worker 中请求 TS，Worker 必须使用绝对 URL。
  return new URL(path, window.location.origin).toString()
}

/** 授权靶场白名单 */
export function fetchComicLabTargets() {
  return get('/targets')
}

export function addComicLabTarget(payload) {
  return request('/targets', payload)
}

export async function deleteComicLabTarget(targetId) {
  const response = await fetch(`${LAB_BASE}/targets/${encodeURIComponent(targetId)}`, {
    method: 'DELETE',
    headers: { Accept: 'application/json' },
  })
  const result = await response.json()
  if (!response.ok || result.code !== 0) {
    throw new Error(result.message || '删除靶场失败')
  }
}

/** 解析固定授权靶场的漫画作品目录 */
export function parseComicLab(url) {
  return request('/parse', { url })
}

/** 解析授权靶场视频，返回完整版播放列表信息 */
export function parseComicLabMovie(url) {
  return request('/movie/parse', { url })
}

/** 内嵌播放：返回可直接用 iframe 加载的官方播放页地址 */
export function buildComicLabEmbed(url) {
  return request('/embed', { url })
}

/** 视频下载走 GET，由后端流式输出，避免大文件全部读入前端内存 */
export function comicLabMovieDownloadUrl(url) {
  return `${LAB_BASE}/movie/download?url=${encodeURIComponent(url)}`
}

/** 确保视频已入库并返回可播放位置；未入库时后端会先下载完整版 */
export function ensureComicLabMovie(url) {
  return get(`/movie/ensure?url=${encodeURIComponent(url)}`)
}

/** 下载所选章节；后端会重新核对目录并返回完整 ZIP */
export async function downloadComicLabChapters(url, chapterIds) {
  const response = await fetch(`${LAB_BASE}/download`, {
    method: 'POST',
    headers: { Accept: 'application/zip, application/json', 'Content-Type': 'application/json' },
    body: JSON.stringify({ url, chapterIds }),
  })
  const contentType = response.headers.get('content-type') || ''
  if (contentType.includes('application/json')) {
    const result = await response.json().catch(() => null)
    throw new Error(result?.message || '章节打包失败')
  }
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }

  const blob = await response.blob()
  const filename = parseFilename(response.headers.get('content-disposition')) || 'authorized-comic.zip'
  const objectUrl = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = objectUrl
  anchor.download = filename
  document.body.appendChild(anchor)
  anchor.click()
  anchor.remove()
  setTimeout(() => URL.revokeObjectURL(objectUrl), 2000)
  return { filename, size: blob.size }
}

function parseFilename(disposition) {
  if (!disposition) return ''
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
