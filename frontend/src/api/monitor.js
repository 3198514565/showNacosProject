import { mockOverview } from '../data/mockServices'

const USE_MOCK = import.meta.env.VITE_USE_MOCK === 'true'
const API_BASE = (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '')

/** 当前是否处于演示数据模式，供界面展示提示 */
export const usingMock = USE_MOCK

/**
 * 拉取微服务监控总览。
 * 后端统一返回 { code, message, data, timestamp }，code === 0 表示成功。
 */
export async function fetchMonitorOverview({ timeout = 8000 } = {}) {
  if (USE_MOCK) {
    await new Promise((resolve) => setTimeout(resolve, 320))
    return mockOverview()
  }

  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeout)

  try {
    const response = await fetch(`${API_BASE}/api/monitor/services`, {
      headers: { Accept: 'application/json' },
      signal: controller.signal,
    })
    if (!response.ok) {
      throw new Error(`接口返回 HTTP ${response.status}`)
    }

    const payload = await response.json()
    if (payload.code !== 0) {
      throw new Error(payload.message || '接口返回异常')
    }
    return payload.data
  } catch (error) {
    if (error.name === 'AbortError') {
      throw new Error('请求超时，请检查 monitor-service 是否已启动')
    }
    throw error
  } finally {
    clearTimeout(timer)
  }
}
