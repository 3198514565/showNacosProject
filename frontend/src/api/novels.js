const API_BASE = (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '')
const NOVEL_BASE = `${API_BASE}/api/novels`

/** 小说服务始终请求真实后端，不参与站点监控的 Mock 开关 */
async function request(path, options = {}) {
  const response = await fetch(`${NOVEL_BASE}${path}`, {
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

export function fetchNovels(keyword = '') {
  const query = keyword ? `?keyword=${encodeURIComponent(keyword)}` : ''
  return request(query)
}

/** 上传本地 TXT：按章节标题自动分章后加入书架 */
export async function uploadNovelTxt(file) {
  const form = new FormData()
  form.append('file', file, file.name || 'novel.txt')
  const response = await fetch(`${NOVEL_BASE}/upload`, { method: 'POST', body: form })
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }
  const payload = await response.json()
  if (payload.code !== 0) {
    throw new Error(payload.message || '上传失败')
  }
  return payload.data
}

export function fetchNovelDetail(id) {
  return request(`/${id}`)
}

export function fetchNovelChapter(novelId, chapterId) {
  return request(`/${novelId}/chapters/${chapterId}`)
}

export function previewNovelImport(payload) {
  return request('/preview', { method: 'POST', body: JSON.stringify(payload) })
}

export function fetchOnlineToc(payload) {
  return request('/online/toc', { method: 'POST', body: JSON.stringify(payload) })
}

export function fetchOnlineChapter(payload) {
  return request('/online/chapter', { method: 'POST', body: JSON.stringify(payload) })
}

export function searchNovels(payload) {
  return request('/search', { method: 'POST', body: JSON.stringify(payload) })
}

export function fetchSiteCategories(siteUrl) {
  return request('/categories', { method: 'POST', body: JSON.stringify({ siteUrl }) })
}

export function fetchCategoryBooks(url) {
  return request('/category-books', { method: 'POST', body: JSON.stringify({ url }) })
}

export function startNovelImport(payload) {
  return request('/import', { method: 'POST', body: JSON.stringify(payload) })
}

export function fetchImportTask(taskId) {
  return request(`/import/${taskId}`)
}

export function deleteNovel(id) {
  return request(`/${id}`, { method: 'DELETE' })
}

export function novelDownloadUrl(id) {
  return `${NOVEL_BASE}/${id}/download`
}

export function chapterDownloadUrl(id, chapterId) {
  return `${NOVEL_BASE}/${id}/chapters/${chapterId}/download`
}
