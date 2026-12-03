import { ref, watch } from 'vue'
import { loadSettings, saveSetting } from '../api/settings'

/**
 * 主题：服务端 /api/settings/theme 是唯一数据源。
 * index.html 在样式加载前会读一次 localStorage（仅作为迁移来源，不再写入），
 * 用来避免首屏闪色；进入应用后立即和服务端对齐。
 */
const isDark = ref(document.documentElement.classList.contains('dark'))

/** 服务端回填主题时不触发保存 */
let applyingRemoteTheme = false

async function syncThemeFromServer() {
  try {
    const settings = await loadSettings()
    const theme = settings?.theme
    if (theme !== 'dark' && theme !== 'light') return
    if (theme === (isDark.value ? 'dark' : 'light')) return
    applyingRemoteTheme = true
    isDark.value = theme === 'dark'
    applyingRemoteTheme = false
  } catch (err) {
    console.warn('读取服务端主题失败：', err)
  }
}

// 应用启动时即同步一次（内部会先完成本地数据迁移）
syncThemeFromServer()

watch(isDark, (dark) => {
  document.documentElement.classList.toggle('dark', dark)
  if (applyingRemoteTheme) return
  saveSetting('theme', dark ? 'dark' : 'light').catch((err) => {
    console.warn('主题保存到服务端失败：', err)
  })
})

export function useTheme() {
  const toggleTheme = () => {
    isDark.value = !isDark.value
  }

  return { isDark, toggleTheme }
}
