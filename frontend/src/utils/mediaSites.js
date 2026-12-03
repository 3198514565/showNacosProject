/**
 * 媒体站点收藏：解析成功过的页面按类型（gallery / video）保存，下次可直接点击复用。
 *
 * 数据存在服务端设置项 `saved_sites` 里，刷新页面 / 换浏览器 / 清缓存都不会丢。
 * localStorage 只在应用启动时作为一次性迁移来源（见 api/settings.js），之后不再读写。
 */
import { loadSetting, saveSetting } from '../api/settings'

const MAX_ITEMS = 24
const KINDS = ['gallery', 'video']

/** 内存缓存：接口是异步的，这里给模板提供同步读取 */
const cache = { gallery: [], video: [] }
let loadingPromise = null

function hostOf(url) {
  try {
    return new URL(url).host
  } catch {
    return ''
  }
}

/** 兼容历史数据：同一站点只保留最近一条 */
function normalize(list) {
  if (!Array.isArray(list)) {
    return []
  }
  const seen = new Set()
  const merged = []
  for (const item of list) {
    const key = item?.host || hostOf(item?.url || '')
    if (!key || seen.has(key)) {
      continue
    }
    seen.add(key)
    merged.push(item)
  }
  return merged
}

/**
 * 从服务端拉取站点收藏填充内存缓存，组件挂载时调用一次。
 * 可重复调用；force=true 时忽略缓存重新拉取。
 */
export function initSavedSites({ force = false } = {}) {
  if (loadingPromise && !force) {
    return loadingPromise
  }
  loadingPromise = loadSetting('saved_sites')
    .then((value) => {
      if (value && typeof value === 'object') {
        for (const kind of KINDS) {
          cache[kind] = normalize(value[kind])
        }
      }
      return cache
    })
    .catch((err) => {
      console.warn('站点收藏读取失败：', err)
      // 失败后允许下次重新拉取
      loadingPromise = null
      throw err
    })
  return loadingPromise
}

/** 同步读取内存缓存，组件初始化时先用它占位，等 initSavedSites 完成后再刷新 */
export function loadSites(kind) {
  return cache[kind] || []
}

async function persist() {
  await saveSetting('saved_sites', { gallery: cache.gallery, video: cache.video })
}

export async function saveSite(kind, entry) {
  const url = (entry?.url || '').trim()
  if (!url) {
    return loadSites(kind)
  }
  const host = hostOf(url)
  // 同一站点下的不同页面视为同一个网站，只保留最近访问的地址
  const sameSite = (item) => {
    const itemHost = item.host || hostOf(item.url)
    return host ? itemHost === host : item.url === url
  }
  const previous = loadSites(kind).find(sameSite)
  const list = loadSites(kind).filter((item) => !sameSite(item))
  list.unshift({
    url,
    title: (entry?.title || previous?.title || '').trim(),
    host: host || previous?.host || '',
    savedAt: Date.now(),
  })
  cache[kind] = list.slice(0, MAX_ITEMS)
  try {
    await persist()
  } catch (err) {
    console.warn('站点收藏保存到服务端失败：', err)
  }
  return cache[kind]
}

export async function removeSite(kind, url) {
  cache[kind] = loadSites(kind).filter((item) => item.url !== url)
  try {
    await persist()
  } catch (err) {
    console.warn('站点收藏删除失败：', err)
  }
  return cache[kind]
}

export async function clearSites(kind) {
  cache[kind] = []
  try {
    await persist()
  } catch (err) {
    console.warn('站点收藏清空失败：', err)
  }
  return cache[kind]
}
