<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import {
  AlertCircle,
  ArrowLeft,
  BookOpen,
  ChevronLeft,
  ChevronRight,
  Download,
  Loader2,
  Menu,
  Minus,
  Plus,
  RefreshCw,
  Search,
  Sun,
  Wand2,
  X,
} from 'lucide-vue-next'
import { chapterDownloadUrl, fetchNovelChapter, fetchNovelDetail, novelDownloadUrl } from '../api/novels'
import { loadSetting, saveSetting } from '../api/settings'

const props = defineProps({
  id: { type: String, required: true },
})

const route = useRoute()
const router = useRouter()

const DEFAULT_SETTINGS = { fontSize: 18, lineHeight: 1.9, theme: 'light' }

const novel = ref(null)
const chapter = ref(null)
const loading = ref(true)
const chapterLoading = ref(false)
const error = ref('')
const sidebarOpen = ref(false)
const filter = ref('')
/** 字号 / 行距 / 背景：数据在服务端 novel_reader_settings */
const settings = reactive({ ...DEFAULT_SETTINGS })

/** 阅读进度：书 id → 章节 id，数据在服务端 novel_reader_progress */
const progressMap = ref({})
const progressPercent = computed(() => {
  if (!chapter.value?.chapterCount) return 0
  return Math.min(100, Math.round((chapter.value.chapterIndex / chapter.value.chapterCount) * 100))
})
const filteredChapters = computed(() => {
  const list = novel.value?.chapters || []
  const key = filter.value.trim()
  return key ? list.filter((item) => item.title.includes(key)) : list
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
  await loadNovel()
})

onUnmounted(() => {
  window.removeEventListener('keydown', handleKeydown)
  if (settingsTimer) clearTimeout(settingsTimer)
  if (progressTimer) clearTimeout(progressTimer)
})

watch(() => props.id, loadNovel)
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
      loadSetting('novel_reader_progress'),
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
    saveSetting('novel_reader_progress', { ...progressMap.value }).catch((err) => {
      console.warn('阅读进度保存失败：', err)
    })
  }, 400)
}

async function loadNovel() {
  loading.value = true
  error.value = ''
  novel.value = null
  chapter.value = null
  try {
    const detail = await fetchNovelDetail(props.id)
    novel.value = detail
    const chapters = detail.chapters || []
    if (!chapters.length) {
      error.value = '这本小说还没有章节，请重新导入'
      return
    }
    const fromQuery = Number(route.query.chapter)
    const fromProgress = progressMap.value[props.id]
    const target = chapters.find((item) => item.id === fromQuery)
      || chapters.find((item) => String(item.id) === String(fromProgress))
      || chapters[0]
    await loadChapter(target.id, false)
  } catch (err) {
    error.value = describeError(err)
  } finally {
    loading.value = false
    if (!chapter.value) chapterLoading.value = false
  }
}

async function loadChapter(chapterId, scroll = true) {
  if (!chapterId) return
  chapterLoading.value = true
  error.value = ''
  try {
    const data = await fetchNovelChapter(props.id, chapterId)
    chapter.value = data
    // 阅读进度写服务端（防抖后落盘），刷新 / 换设备都能续读
    progressMap.value = { ...progressMap.value, [props.id]: String(chapterId) }
    persistProgress()
    if (String(route.query.chapter) !== String(chapterId)) {
      await router.replace({ query: { ...route.query, chapter: String(chapterId) } })
    }
    if (scroll) {
      window.scrollTo({ top: 0, behavior: 'smooth' })
    }
  } catch (err) {
    error.value = describeError(err)
  } finally {
    chapterLoading.value = false
  }
}

function jumpTo(chapterId) {
  sidebarOpen.value = false
  if (chapterId && chapterId !== chapter.value?.id) {
    loadChapter(chapterId)
  }
}

function prevChapter() {
  if (chapter.value?.prevChapterId) loadChapter(chapter.value.prevChapterId)
}

function nextChapter() {
  if (chapter.value?.nextChapterId) loadChapter(chapter.value.nextChapterId)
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

function formatWords(count) {
  const value = Number(count) || 0
  if (value >= 10000) return `${(value / 10000).toFixed(1)} 万字`
  return `${value} 字`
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
          <RouterLink
            v-if="novel && chapter"
            :to="{ path: '/novel-comics', query: { novelId: novel.id, chapterId: chapter.id } }"
            class="inline-flex items-center gap-1.5 rounded-lg bg-fuchsia-600 px-3 py-1.5 text-xs font-medium text-white transition-colors hover:bg-fuchsia-500"
          >
            <Wand2 :size="13" />
            生成漫画
          </RouterLink>
          <a
            v-if="novel"
            :href="novelDownloadUrl(novel.id)"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white/70 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-300"
          >
            <Download :size="13" />
            下载整本 TXT
          </a>
          <button
            v-if="chapter"
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white/70 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-300"
            @click="loadChapter(chapter.id)"
          >
            <RefreshCw :size="13" />
            刷新本章
          </button>
        </div>
      </div>

      <div v-if="novel" class="mt-4 flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 class="text-2xl font-semibold tracking-tight sm:text-3xl">{{ novel.title }}</h1>
          <p class="mt-1.5 text-xs text-slate-400">
            {{ novel.author || '佚名' }} · {{ novel.chapterCount || 0 }} 章 ·
            {{ formatWords(novel.wordCount) }}
          </p>
        </div>
        <div v-if="chapter" class="text-right">
          <p class="text-xs text-slate-400">
            第 {{ chapter.chapterIndex }} / {{ chapter.chapterCount }} 章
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

    <!-- 加载中 -->
    <div
      v-if="loading"
      class="mt-8 flex items-center justify-center gap-2 rounded-2xl border border-slate-200/70 bg-white/60 py-24 text-sm text-slate-400 dark:border-white/10 dark:bg-slate-900/40"
    >
      <Loader2 :size="18" class="animate-spin" />
      正在加载小说…
    </div>

    <!-- 错误 -->
    <div
      v-else-if="error && !chapter"
      class="mt-8 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-600 dark:border-rose-400/20 dark:bg-rose-400/10 dark:text-rose-300"
    >
      <AlertCircle :size="16" class="mt-0.5 shrink-0" />
      <div class="flex-1">
        {{ error }}
        <button type="button" class="ml-2 underline underline-offset-2" @click="loadNovel">重试</button>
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
          </div>
          <div class="flex-1 overflow-y-auto p-2">
            <button
              v-for="item in filteredChapters"
              :key="item.id"
              type="button"
              class="mb-0.5 flex w-full items-center gap-2 rounded-lg px-2.5 py-2 text-left text-xs transition-colors"
              :class="
                item.id === chapter?.id
                  ? 'bg-fuchsia-500/10 font-medium text-fuchsia-600 dark:text-fuchsia-300'
                  : 'text-slate-600 hover:bg-slate-100 dark:text-slate-400 dark:hover:bg-white/5'
              "
              @click="jumpTo(item.id)"
            >
              <span class="w-8 shrink-0 text-right tabular-nums text-slate-400">
                {{ item.chapterIndex }}
              </span>
              <span class="truncate">{{ item.title }}</span>
            </button>
            <p v-if="!filteredChapters.length" class="px-2 py-6 text-center text-xs text-slate-400">
              没有匹配的章节
            </p>
          </div>
        </div>
      </aside>

      <!-- 正文 -->
      <div class="min-w-0 flex-1">
        <!-- 工具栏 -->
        <div
          class="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-200/80 bg-white/70 px-3 py-2 backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
        >
          <div class="flex items-center gap-1.5">
            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-2.5 py-1.5 text-xs text-slate-600 lg:hidden dark:border-white/10 dark:text-slate-300"
              @click="sidebarOpen = true"
            >
              <Menu :size="13" />
              目录
            </button>

            <div class="flex items-center rounded-lg border border-slate-200 dark:border-white/10">
              <button
                type="button"
                class="grid h-7 w-7 place-items-center text-slate-500 transition-colors hover:text-slate-900 dark:text-slate-400 dark:hover:text-white"
                title="减小字号"
                @click="changeFontSize(-1)"
              >
                <Minus :size="13" />
              </button>
              <span class="w-10 text-center text-[11px] tabular-nums text-slate-500 dark:text-slate-400">
                {{ settings.fontSize }}px
              </span>
              <button
                type="button"
                class="grid h-7 w-7 place-items-center text-slate-500 transition-colors hover:text-slate-900 dark:text-slate-400 dark:hover:text-white"
                title="增大字号"
                @click="changeFontSize(1)"
              >
                <Plus :size="13" />
              </button>
            </div>

            <button
              type="button"
              class="rounded-lg border border-slate-200 px-2.5 py-1.5 text-xs text-slate-600 transition-colors hover:bg-slate-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
              title="切换行距"
              @click="cycleLineHeight"
            >
              行距 {{ settings.lineHeight }}
            </button>
          </div>

          <div class="flex items-center gap-1">
            <span class="mr-1 hidden items-center gap-0.5 text-[11px] text-slate-400 sm:flex">
              <Sun :size="12" />
              主题
            </span>
            <button
              v-for="theme in [
                { key: 'light', label: '日间', dot: 'bg-white' },
                { key: 'sepia', label: '护眼', dot: 'bg-[#f6eedc]' },
                { key: 'dark', label: '夜间', dot: 'bg-slate-800' },
              ]"
              :key="theme.key"
              type="button"
              class="inline-flex items-center gap-1 rounded-lg border px-2 py-1 text-[11px] transition-colors"
              :class="
                settings.theme === theme.key
                  ? 'border-fuchsia-300 text-fuchsia-600 dark:border-fuchsia-400/40 dark:text-fuchsia-300'
                  : 'border-slate-200 text-slate-500 dark:border-white/10 dark:text-slate-400'
              "
              @click="settings.theme = theme.key"
            >
              <span class="h-2.5 w-2.5 rounded-full ring-1 ring-slate-300 dark:ring-white/20" :class="theme.dot"></span>
              {{ theme.label }}
            </button>
          </div>
        </div>

        <!-- 章节内容 -->
        <article
          class="mt-4 rounded-2xl border px-5 py-8 shadow-sm transition-colors sm:px-10 sm:py-10"
          :class="themeStyles.card"
        >
          <div v-if="chapter" class="mx-auto max-w-3xl">
            <div class="flex flex-wrap items-center justify-between gap-2 border-b pb-4" :class="themeStyles.divider">
              <div>
                <p class="text-[11px]" :class="themeStyles.muted">
                  第 {{ chapter.chapterIndex }} 章
                </p>
                <h2 class="mt-1 text-lg font-semibold sm:text-xl" :class="themeStyles.title">
                  {{ chapter.title }}
                </h2>
              </div>
              <a
                :href="chapterDownloadUrl(novel.id, chapter.id)"
                class="inline-flex items-center gap-1 rounded-lg border px-2.5 py-1.5 text-[11px] transition-colors"
                :class="
                  settings.theme === 'dark'
                    ? 'border-white/10 text-slate-300 hover:bg-white/5'
                    : 'border-slate-200 text-slate-500 hover:bg-white/60'
                "
              >
                <Download :size="12" />
                下载本章
              </a>
            </div>

            <div
              v-if="chapterLoading"
              class="mt-6 flex items-center gap-2 text-sm"
              :class="themeStyles.muted"
            >
              <Loader2 :size="15" class="animate-spin" />
              正在加载章节…
            </div>

            <div
              v-else
              class="novel-content mt-6 whitespace-pre-wrap break-words"
              :class="themeStyles.content"
              :style="{ fontSize: `${settings.fontSize}px`, lineHeight: settings.lineHeight }"
            >{{ chapter.content }}</div>

            <p v-if="error" class="mt-4 text-xs text-rose-500">{{ error }}</p>

            <div class="mt-10 flex items-center justify-between gap-3 border-t pt-6" :class="themeStyles.divider">
              <button
                type="button"
                class="inline-flex items-center gap-1.5 rounded-xl border px-4 py-2.5 text-xs font-medium transition-colors disabled:cursor-not-allowed disabled:opacity-40"
                :class="
                  settings.theme === 'dark'
                    ? 'border-white/10 text-slate-300 hover:bg-white/5'
                    : 'border-slate-200 text-slate-600 hover:bg-white/70'
                "
                :disabled="!chapter.prevChapterId || chapterLoading"
                @click="prevChapter"
              >
                <ChevronLeft :size="14" />
                上一章
              </button>

              <button
                type="button"
                class="inline-flex items-center gap-1.5 rounded-xl border px-4 py-2.5 text-xs font-medium transition-colors disabled:cursor-not-allowed disabled:opacity-40"
                :class="
                  settings.theme === 'dark'
                    ? 'border-white/10 text-slate-300 hover:bg-white/5'
                    : 'border-slate-200 text-slate-600 hover:bg-white/70'
                "
                :disabled="!chapter.nextChapterId || chapterLoading"
                @click="nextChapter"
              >
                下一章
                <ChevronRight :size="14" />
              </button>
            </div>
          </div>

          <div v-else class="py-16 text-center text-sm" :class="themeStyles.muted">
            <BookOpen :size="26" class="mx-auto mb-3 opacity-60" />
            请选择章节开始阅读
          </div>
        </article>

        <p class="mt-3 text-center text-[11px] text-slate-400">
          可用键盘 ← → 切换章节 · 阅读进度已自动保存
        </p>
      </div>
    </div>

    <!-- 移动端目录抽屉 -->
    <div v-if="sidebarOpen" class="fixed inset-0 z-50 lg:hidden">
      <div class="absolute inset-0 bg-slate-900/40 backdrop-blur-sm" @click="sidebarOpen = false"></div>
      <div
        class="absolute bottom-0 left-0 top-0 flex w-80 max-w-[85vw] flex-col border-r border-slate-200 bg-white shadow-2xl dark:border-white/10 dark:bg-slate-900"
      >
        <div class="flex items-center justify-between border-b border-slate-200/70 px-4 py-3 dark:border-white/5">
          <p class="text-sm font-semibold">章节目录</p>
          <button type="button" class="text-slate-400 hover:text-slate-600" @click="sidebarOpen = false">
            <X :size="17" />
          </button>
        </div>
        <div class="border-b border-slate-200/70 px-3 py-2 dark:border-white/5">
          <input
            v-model="filter"
            type="search"
            placeholder="搜索章节"
            class="w-full rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs outline-none focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60"
          />
        </div>
        <div class="flex-1 overflow-y-auto p-2">
          <button
            v-for="item in filteredChapters"
            :key="item.id"
            type="button"
            class="mb-0.5 flex w-full items-center gap-2 rounded-lg px-2.5 py-2 text-left text-xs transition-colors"
            :class="
              item.id === chapter?.id
                ? 'bg-fuchsia-500/10 font-medium text-fuchsia-600 dark:text-fuchsia-300'
                : 'text-slate-600 hover:bg-slate-100 dark:text-slate-400 dark:hover:bg-white/5'
            "
            @click="jumpTo(item.id)"
          >
            <span class="w-8 shrink-0 text-right tabular-nums text-slate-400">{{ item.chapterIndex }}</span>
            <span class="truncate">{{ item.title }}</span>
          </button>
        </div>
      </div>
    </div>
  </main>
</template>
