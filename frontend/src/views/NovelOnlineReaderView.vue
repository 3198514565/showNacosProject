<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import {
  AlertCircle,
  ArrowLeft,
  ChevronLeft,
  ChevronRight,
  ExternalLink,
  Loader2,
  Menu,
  Minus,
  Plus,
  RefreshCw,
  Search,
  X,
} from 'lucide-vue-next'
import { fetchOnlineChapter, fetchOnlineToc } from '../api/novels'
import { loadSetting, saveSetting } from '../api/settings'

const route = useRoute()

const DEFAULT_SETTINGS = { fontSize: 18, lineHeight: 1.9, theme: 'light' }

const toc = ref(null)
const content = ref('')
const loading = ref(true)
const chapterLoading = ref(false)
const error = ref('')
const chapterError = ref('')
const sidebarOpen = ref(false)
const filter = ref('')
const currentIndex = ref(0)
/** 字号 / 行距 / 背景：数据在服务端 novel_reader_settings */
const settings = reactive({ ...DEFAULT_SETTINGS })
/** 阅读进度：书籍地址 → 章节下标，数据在服务端 novel_online_progress */
const progressMap = ref({})
const cache = new Map()

const sourceUrl = computed(() => String(route.query.url || '').trim())
const chapters = computed(() => toc.value?.chapters || [])
const currentChapter = computed(() => chapters.value[currentIndex.value] || null)
const progressPercent = computed(() => {
  const total = chapters.value.length
  if (!total) return 0
  return Math.min(100, Math.round(((currentIndex.value + 1) / total) * 100))
})
const filteredChapters = computed(() => {
  const key = filter.value.trim()
  if (!key) return chapters.value
  return chapters.value.filter((item) => item.title.includes(key))
})
const themeStylesMap = {
  light: {
    card: 'border-slate-200/80 bg-white/90',
    title: 'text-slate-900',
    content: 'text-slate-700',
    muted: 'text-slate-400',
    divider: 'border-slate-200/80',
  },
  sepia: {
    card: 'border-amber-200/70 bg-[#f6eedc]',
    title: 'text-[#4a3728]',
    content: 'text-[#5a4635]',
    muted: 'text-[#a08a72]',
    divider: 'border-amber-200/60',
  },
  dark: {
    card: 'border-white/10 bg-slate-900/85',
    title: 'text-slate-100',
    content: 'text-slate-300',
    muted: 'text-slate-500',
    divider: 'border-white/10',
  },
}
const themeStyles = computed(() => themeStylesMap[settings.theme] || themeStylesMap.light)

onMounted(async () => {
  window.addEventListener('keydown', handleKeydown)
  // 设置与进度都从服务端读取（localStorage 只在启动时做一次性迁移）
  await loadReaderPrefs()
  await loadToc()
})

onUnmounted(() => {
  window.removeEventListener('keydown', handleKeydown)
  if (settingsTimer) clearTimeout(settingsTimer)
  if (progressTimer) clearTimeout(progressTimer)
})

watch(sourceUrl, () => {
  cache.clear()
  filter.value = ''
  currentIndex.value = 0
  content.value = ''
  loadToc()
})

watch(settings, persistSettings, { deep: true })

let settingsTimer = null
let progressTimer = null
/** 服务端回填设置时跳过下一次回写，避免无意义的 PUT */
let skipNextSettingsSave = false

/** 读取服务端的阅读设置与进度 */
async function loadReaderPrefs() {
  try {
    const [savedSettings, savedProgress] = await Promise.all([
      loadSetting('novel_reader_settings'),
      loadSetting('novel_online_progress'),
    ])
    if (savedSettings && typeof savedSettings === 'object') {
      skipNextSettingsSave = true
      Object.assign(settings, savedSettings)
    }
    progressMap.value = savedProgress && typeof savedProgress === 'object' ? savedProgress : {}
  } catch (err) {
    console.warn('阅读设置读取失败：', err)
  }
}

/** 设置改动很频繁（拖字号），做 400ms 防抖再写服务端 */
function persistSettings() {
  if (skipNextSettingsSave) {
    skipNextSettingsSave = false
    return
  }
  if (settingsTimer) clearTimeout(settingsTimer)
  settingsTimer = setTimeout(() => {
    saveSetting('novel_reader_settings', { ...settings }).catch((err) => {
      console.warn('阅读设置保存失败：', err)
    })
  }, 400)
}

function persistProgress() {
  if (progressTimer) clearTimeout(progressTimer)
  progressTimer = setTimeout(() => {
    saveSetting('novel_online_progress', { ...progressMap.value }).catch((err) => {
      console.warn('阅读进度保存失败：', err)
    })
  }, 400)
}

async function loadToc() {
  loading.value = true
  error.value = ''
  chapterError.value = ''
  toc.value = null
  content.value = ''
  if (!sourceUrl.value) {
    error.value = '缺少书籍地址，请返回书架从搜索结果重新进入'
    loading.value = false
    return
  }
  try {
    const data = await fetchOnlineToc({ url: sourceUrl.value })
    toc.value = data
    const list = data.chapters || []
    if (!list.length) {
      error.value = '未识别到章节列表，请尝试导入书架并手动填写目录选择器'
      return
    }
    const stored = Number(progressMap.value[sourceUrl.value])
    const target = Number.isFinite(stored) && stored >= 0 && stored < list.length ? stored : 0
    await readChapter(target, false)
  } catch (err) {
    error.value = describeError(err)
  } finally {
    loading.value = false
  }
}

async function readChapter(index, scroll = true) {
  const item = chapters.value[index]
  if (!item) return
  currentIndex.value = index
  sidebarOpen.value = false
  chapterError.value = ''
  // 阅读进度写服务端（防抖后落盘），刷新 / 换设备都能续读
  progressMap.value = { ...progressMap.value, [sourceUrl.value]: String(index) }
  persistProgress()

  const cached = cache.get(item.url)
  if (cached) {
    content.value = cached
    if (scroll) window.scrollTo({ top: 0, behavior: 'smooth' })
    return
  }

  chapterLoading.value = true
  try {
    const data = await fetchOnlineChapter({ url: item.url })
    const text = data.content || ''
    cache.set(item.url, text)
    if (currentIndex.value === index) {
      content.value = text
      if (scroll) window.scrollTo({ top: 0, behavior: 'smooth' })
    }
  } catch (err) {
    chapterError.value = describeError(err)
  } finally {
    chapterLoading.value = false
  }
}

function prevChapter() {
  if (currentIndex.value > 0) readChapter(currentIndex.value - 1)
}

function nextChapter() {
  if (currentIndex.value < chapters.value.length - 1) readChapter(currentIndex.value + 1)
}

function retryChapter() {
  const item = currentChapter.value
  if (!item) return
  cache.delete(item.url)
  readChapter(currentIndex.value)
}

function changeFontSize(delta) {
  settings.fontSize = Math.min(26, Math.max(14, settings.fontSize + delta))
}

function cycleLineHeight() {
  const options = [1.7, 1.9, 2.1]
  const current = options.indexOf(settings.lineHeight)
  settings.lineHeight = options[(current + 1) % options.length]
}

function handleKeydown(event) {
  const tag = event.target?.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA' || event.metaKey || event.ctrlKey || event.altKey) return
  if (event.key === 'ArrowLeft') prevChapter()
  if (event.key === 'ArrowRight') nextChapter()
}

function describeError(err) {
  if (err?.name === 'TypeError') {
    return '接口请求失败，请确认 novel-service（端口 8089）已启动'
  }
  return err?.message || '加载失败，请稍后重试'
}
</script>

<template>
  <main class="mx-auto max-w-6xl px-4 pb-20 pt-8 sm:px-6">
    <!-- 顶部信息 -->
    <div class="animate-fade-up">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <RouterLink
          to="/novels"
          class="inline-flex items-center gap-1.5 text-xs font-medium text-slate-500 transition-colors hover:text-slate-800 dark:text-slate-400 dark:hover:text-white"
        >
          <ArrowLeft :size="14" />
          返回书架
        </RouterLink>

        <div class="flex items-center gap-2">
          <a
            v-if="sourceUrl"
            :href="sourceUrl"
            target="_blank"
            rel="noreferrer"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white/70 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-300"
          >
            <ExternalLink :size="13" />
            原站
          </a>
          <button
            v-if="toc"
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white/70 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-300"
            @click="loadToc"
          >
            <RefreshCw :size="13" />
            刷新目录
          </button>
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white/70 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white lg:hidden dark:border-white/10 dark:bg-white/5 dark:text-slate-300"
            @click="sidebarOpen = true"
          >
            <Menu :size="13" />
            目录
          </button>
        </div>
      </div>

      <div v-if="toc" class="mt-4 flex flex-wrap items-end justify-between gap-3">
        <div>
          <div class="flex flex-wrap items-center gap-2">
            <h1 class="text-2xl font-semibold tracking-tight sm:text-3xl">
              {{ toc.title || route.query.title || '在线阅读' }}
            </h1>
            <span
              class="rounded-full bg-fuchsia-500/10 px-2 py-0.5 text-[11px] font-medium text-fuchsia-600 dark:text-fuchsia-300"
            >
              在线
            </span>
          </div>
          <p class="mt-1.5 text-xs text-slate-400">
            {{ toc.author || '佚名' }} · 共 {{ toc.chapterCount || 0 }} 章 ·
            <span class="text-slate-400">不占用书架</span>
          </p>
        </div>
        <div class="text-right">
          <p class="text-xs text-slate-400">
            第 {{ currentIndex + 1 }} / {{ chapters.length }} 章
          </p>
          <div class="mt-1 h-1 w-32 overflow-hidden rounded-full bg-slate-200 dark:bg-slate-700">
            <div
              class="h-full rounded-full bg-gradient-to-r from-fuchsia-500 to-violet-500"
              :style="{ width: `${progressPercent}%` }"
            ></div>
          </div>
        </div>
      </div>
    </div>

    <!-- 目录提示 -->
    <div
      v-if="toc?.warnings?.length"
      class="mt-4 flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2.5 text-xs text-amber-700 dark:border-amber-400/20 dark:bg-amber-400/10 dark:text-amber-300"
    >
      <AlertCircle :size="15" class="mt-0.5 shrink-0" />
      <ul class="space-y-1">
        <li v-for="(item, index) in toc.warnings" :key="index">{{ item }}</li>
      </ul>
    </div>

    <!-- 加载中 -->
    <div
      v-if="loading"
      class="mt-8 flex items-center justify-center gap-2 rounded-2xl border border-slate-200/70 bg-white/60 py-24 text-sm text-slate-400 dark:border-white/10 dark:bg-slate-900/40"
    >
      <Loader2 :size="18" class="animate-spin" />
      正在解析在线目录…
    </div>

    <!-- 错误 -->
    <div
      v-else-if="error"
      class="mt-8 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-600 dark:border-rose-400/20 dark:bg-rose-400/10 dark:text-rose-300"
    >
      <AlertCircle :size="16" class="mt-0.5 shrink-0" />
      <div class="flex-1">
        {{ error }}
        <button type="button" class="ml-2 underline underline-offset-2" @click="loadToc">重试</button>
      </div>
    </div>

    <!-- 阅读区 -->
    <div v-else class="mt-6 flex items-start gap-6">
      <!-- 章节目录 -->
      <aside class="hidden w-72 shrink-0 lg:block">
        <div
          class="sticky top-24 flex max-h-[calc(100vh-7rem)] flex-col overflow-hidden rounded-2xl border border-slate-200/80 bg-white/80 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
        >
          <div class="border-b border-slate-200/70 px-3 py-3 dark:border-white/5">
            <div class="relative">
              <Search
                :size="13"
                class="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 text-slate-400"
              />
              <input
                v-model="filter"
                type="search"
                placeholder="搜索章节"
                class="w-full rounded-lg border border-slate-200 bg-white py-1.5 pl-7 pr-2 text-xs outline-none focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60"
              />
            </div>
            <p class="mt-2 text-[11px] text-slate-400">共 {{ chapters.length }} 章</p>
          </div>
          <div class="flex-1 overflow-y-auto p-2">
            <button
              v-for="item in filteredChapters"
              :key="item.url"
              type="button"
              class="mb-0.5 flex w-full items-center gap-2 rounded-lg px-2.5 py-2 text-left text-xs transition-colors"
              :class="
                item.url === currentChapter?.url
                  ? 'bg-fuchsia-500/10 font-medium text-fuchsia-600 dark:text-fuchsia-300'
                  : 'text-slate-600 hover:bg-slate-100 dark:text-slate-400 dark:hover:bg-white/5'
              "
              @click="readChapter(item.index - 1)"
            >
              <span class="w-8 shrink-0 text-[10px] text-slate-400">{{ item.index }}</span>
              <span class="truncate">{{ item.title }}</span>
            </button>
            <p v-if="!filteredChapters.length" class="px-2 py-6 text-center text-xs text-slate-400">
              没有匹配的章节
            </p>
          </div>
        </div>
      </aside>

      <!-- 正文 -->
      <section class="min-w-0 flex-1">
        <article
          class="rounded-2xl border p-5 shadow-sm backdrop-blur sm:p-8"
          :class="themeStyles.card"
        >
          <div class="flex flex-wrap items-center justify-between gap-3">
            <h2 class="text-lg font-semibold sm:text-xl" :class="themeStyles.title">
              {{ currentChapter?.title || '正文' }}
            </h2>
            <div class="flex items-center gap-1">
              <button
                type="button"
                class="grid h-7 w-7 place-items-center rounded-md border border-slate-200/70 text-slate-500 transition-colors hover:bg-slate-100 dark:border-white/10 dark:text-slate-400 dark:hover:bg-white/5"
                title="减小字号"
                @click="changeFontSize(-1)"
              >
                <Minus :size="13" />
              </button>
              <button
                type="button"
                class="grid h-7 w-7 place-items-center rounded-md border border-slate-200/70 text-slate-500 transition-colors hover:bg-slate-100 dark:border-white/10 dark:text-slate-400 dark:hover:bg-white/5"
                title="增大字号"
                @click="changeFontSize(1)"
              >
                <Plus :size="13" />
              </button>
              <button
                type="button"
                class="rounded-md border border-slate-200/70 px-2 py-1 text-[11px] text-slate-500 transition-colors hover:bg-slate-100 dark:border-white/10 dark:text-slate-400 dark:hover:bg-white/5"
                title="切换行距"
                @click="cycleLineHeight"
              >
                行距
              </button>
              <button
                v-for="theme in ['light', 'sepia', 'dark']"
                :key="theme"
                type="button"
                class="rounded-md border px-2 py-1 text-[11px] capitalize transition-colors"
                :class="
                  settings.theme === theme
                    ? 'border-fuchsia-400 text-fuchsia-600 dark:text-fuchsia-300'
                    : 'border-slate-200/70 text-slate-500 hover:bg-slate-100 dark:border-white/10 dark:text-slate-400 dark:hover:bg-white/5'
                "
                @click="settings.theme = theme"
              >
                {{ theme === 'light' ? '日间' : theme === 'sepia' ? '护眼' : '夜间' }}
              </button>
            </div>
          </div>

          <div :class="`mt-5 border-t ${themeStyles.divider}`"></div>

          <div
            v-if="chapterLoading"
            class="mt-8 flex items-center justify-center gap-2 py-16 text-sm text-slate-400"
          >
            <Loader2 :size="16" class="animate-spin" />
            正在加载本章…
          </div>

          <div
            v-else-if="chapterError"
            class="mt-6 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2.5 text-xs text-rose-600 dark:border-rose-400/20 dark:bg-rose-400/10 dark:text-rose-300"
          >
            <AlertCircle :size="15" class="mt-0.5 shrink-0" />
            <div class="flex-1">
              {{ chapterError }}
              <button type="button" class="ml-1 underline underline-offset-2" @click="retryChapter">
                重试
              </button>
            </div>
          </div>

          <div
            v-else
            class="novel-content mt-6 whitespace-pre-wrap break-words"
            :class="themeStyles.content"
            :style="{ fontSize: `${settings.fontSize}px`, lineHeight: settings.lineHeight }"
          >{{ content || '本章暂无正文内容，可能被目标站点的反爬策略拦截。' }}</div>

          <!-- 上下章 -->
          <div
            class="mt-8 flex items-center justify-between gap-3 border-t pt-5"
            :class="themeStyles.divider"
          >
            <button
              type="button"
              class="inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-white/70 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white disabled:cursor-not-allowed disabled:opacity-40 dark:border-white/10 dark:bg-white/5 dark:text-slate-300"
              :disabled="currentIndex <= 0 || chapterLoading"
              @click="prevChapter"
            >
              <ChevronLeft :size="14" />
              上一章
            </button>
            <span class="text-[11px] text-slate-400">
              {{ currentIndex + 1 }} / {{ chapters.length }}
            </span>
            <button
              type="button"
              class="inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-white/70 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white disabled:cursor-not-allowed disabled:opacity-40 dark:border-white/10 dark:bg-white/5 dark:text-slate-300"
              :disabled="currentIndex >= chapters.length - 1 || chapterLoading"
              @click="nextChapter"
            >
              下一章
              <ChevronRight :size="14" />
            </button>
          </div>
        </article>
      </section>
    </div>

    <!-- 移动端目录抽屉 -->
    <div
      v-if="sidebarOpen"
      class="fixed inset-0 z-50 flex lg:hidden"
      role="dialog"
      aria-modal="true"
    >
      <div class="flex-1 bg-slate-900/40 backdrop-blur-sm" @click="sidebarOpen = false"></div>
      <div
        class="flex h-full w-72 max-w-[80vw] flex-col bg-white shadow-xl dark:bg-slate-900"
      >
        <div class="flex items-center justify-between border-b border-slate-200/70 px-4 py-3 dark:border-white/5">
          <p class="text-sm font-medium">章节目录</p>
          <button
            type="button"
            class="grid h-7 w-7 place-items-center rounded-md text-slate-400 hover:bg-slate-100 dark:hover:bg-white/5"
            @click="sidebarOpen = false"
          >
            <X :size="15" />
          </button>
        </div>
        <div class="border-b border-slate-200/70 px-3 py-2 dark:border-white/5">
          <div class="relative">
            <Search
              :size="13"
              class="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 text-slate-400"
            />
            <input
              v-model="filter"
              type="search"
              placeholder="搜索章节"
              class="w-full rounded-lg border border-slate-200 bg-white py-1.5 pl-7 pr-2 text-xs outline-none focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60"
            />
          </div>
        </div>
        <div class="flex-1 overflow-y-auto p-2">
          <button
            v-for="item in filteredChapters"
            :key="`m-${item.url}`"
            type="button"
            class="mb-0.5 flex w-full items-center gap-2 rounded-lg px-2.5 py-2 text-left text-xs transition-colors"
            :class="
              item.url === currentChapter?.url
                ? 'bg-fuchsia-500/10 font-medium text-fuchsia-600 dark:text-fuchsia-300'
                : 'text-slate-600 hover:bg-slate-100 dark:text-slate-400 dark:hover:bg-white/5'
            "
            @click="readChapter(item.index - 1)"
          >
            <span class="w-8 shrink-0 text-[10px] text-slate-400">{{ item.index }}</span>
            <span class="truncate">{{ item.title }}</span>
          </button>
        </div>
      </div>
    </div>
  </main>
</template>
