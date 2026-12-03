/**
 * 用户设置：主题、提示词库、负面词、搜索模板、站点收藏。
 *
 * 后端（/api/settings）是唯一数据源：保存和展示都走接口。
 * 浏览器 localStorage 只在首次启动时作为「迁移来源」，把历史数据搬到服务端，
 * 迁移完成后不再读写本地。
 */
const API_BASE = (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '')
const SETTINGS_BASE = `${API_BASE}/api/settings`

/** localStorage key → 后端设置名（一次性迁移用） */
const MIGRATION_SOURCES = {
  theme: { localKeys: ['showcase-theme'], type: 'raw' },
  negatives: { localKeys: ['saved_negatives'], type: 'json' },
  prompt_libraries: { localKeys: ['other_prompt_libraries'], type: 'json' },
  // 两个页面各存了一个模板 key，合并成一个设置项
  search_templates: {
    localKeys: ['shownacos.media.search.gallery', 'shownacos.media.search.video'],
    type: 'search-templates',
  },
  saved_sites: { localKeys: ['media-saved-sites-v1'], type: 'json' },
  // 小说阅读器：字号 / 行距 / 背景 + 阅读进度（进度按书动态存 key，用前缀扫描）
  novel_reader_settings: { localKeys: ['novel-reader-settings'], type: 'json' },
  novel_reader_progress: { localKeys: [], type: 'prefix', prefix: 'novel-progress:' },
  novel_online_progress: { localKeys: [], type: 'prefix', prefix: 'novel-online-progress:' },
}

let migrationPromise = null
let settingsCache = null

async function request(path, options = {}) {
  const response = await fetch(`${SETTINGS_BASE}${path}`, {
    headers: { Accept: 'application/json', ...(options.body ? { 'Content-Type': 'application/json' } : {}) },
    ...options,
  })
  if (!response.ok) {
    // 把服务端返回的原因带出来（如 CORS 403 / 未登记的设置名），否则前端只能看到一句 HTTP 状态码
    let detail = ''
    try {
      const text = await response.text()
      if (text) {
        try {
          const body = JSON.parse(text)
          detail = `：${body.message || text.slice(0, 120)}`
        } catch {
          detail = `：${text.slice(0, 120)}`
        }
      }
    } catch {
      // 读取错误响应失败时保持原始状态码提示
    }
    throw new Error(`设置接口返回 HTTP ${response.status}${detail}`)
  }
  const payload = await response.json()
  if (payload.code !== 0) {
    throw new Error(payload.message || '设置接口返回异常')
  }
  return payload.data
}

/** 一次性迁移：把浏览器里已有的数据搬到服务端，服务端已有值时不覆盖 */
function migrateLocalStorage() {
  if (!migrationPromise) {
    migrationPromise = doMigrate().catch((err) => {
      console.warn('本地数据迁移失败（服务端可能未启动）：', err)
      // 失败后允许下次重新尝试，避免一次失败导致永远不迁移
      migrationPromise = null
    })
  }
  return migrationPromise
}

async function doMigrate() {
  let server
  try {
    server = await request('')
  } catch (err) {
    // 服务端不可用：跳过迁移，后续保存 / 读取会各自报错给调用方
    throw err
  }

  const updates = {}
  for (const [key, source] of Object.entries(MIGRATION_SOURCES)) {
    if (server[key] !== undefined && server[key] !== null) continue
    const value = readLocalValue(source)
    if (value !== undefined && value !== null) updates[key] = value
  }

  for (const [key, value] of Object.entries(updates)) {
    try {
      await request(`/${key}`, { method: 'PUT', body: JSON.stringify(value) })
      console.info(`已把本地数据「${key}」迁移到服务端`)
    } catch (err) {
      console.warn(`迁移「${key}」失败：`, err)
    }
  }
  return true
}

/** 扫描指定前缀的 localStorage key，组装成 { 后缀: 值 } 映射（阅读进度这类动态 key 用） */
function readLocalByPrefix(prefix) {
  const map = {}
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const key = localStorage.key(i)
      if (!key || !key.startsWith(prefix)) continue
      const value = localStorage.getItem(key)
      if (value === null || value === '') continue
      map[key.slice(prefix.length)] = value
    }
  } catch (err) {
    console.warn('扫描本地阅读进度失败：', err)
  }
  return map
}

/** 读取本地历史数据并转换成设置值；没有数据时返回 undefined */
function readLocalValue(source) {
  if (source.type === 'prefix') {
    const map = readLocalByPrefix(source.prefix)
    return Object.keys(map).length ? map : undefined
  }

  for (const localKey of source.localKeys) {
    const raw = localStorage.getItem(localKey)
    if (raw === null || raw === '') continue

    if (source.type === 'raw') return raw
    if (source.type === 'json') {
      try {
        return JSON.parse(raw)
      } catch {
        return raw
      }
    }
    if (source.type === 'search-templates') {
      // 合并 gallery / video 两个 key，页面标识由调用方决定
      const gallery = localStorage.getItem('shownacos.media.search.gallery') || ''
      const video = localStorage.getItem('shownacos.media.search.video') || ''
      if (!gallery && !video) continue
      return { gallery, video }
    }
  }
  return undefined
}

/**
 * 读取全部设置（先做一次性迁移，再拉服务端数据）。
 * 结果会缓存在内存里，force=true 可强制重新拉取。
 */
export async function loadSettings({ force = false } = {}) {
  if (settingsCache && !force) return settingsCache
  await migrateLocalStorage()
  settingsCache = await request('')
  return settingsCache
}

/** 读取单个设置；不存在时返回 null */
export async function loadSetting(key) {
  const settings = await loadSettings()
  const value = settings[key]
  return value === undefined ? null : value
}

/** 保存单个设置到服务端，并同步更新内存缓存 */
export async function saveSetting(key, value) {
  await request(`/${key}`, { method: 'PUT', body: JSON.stringify(value) })
  if (settingsCache) settingsCache = { ...settingsCache, [key]: value }
  return value
}

/** 服务端不可用时的降级读取：只返回内存缓存，不再回退到 localStorage */
export function peekSettings() {
  return settingsCache
}
