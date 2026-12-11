<script setup>
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import {
  AlertCircle,
  ArrowLeft,
  BookOpen,
  CheckSquare,
  ChevronLeft,
  ChevronRight,
  Download,
  FileArchive,
  Library,
  Loader2,
  Play,
  RefreshCw,
  Search,
  Settings,
  ShieldCheck,
  Square,
  X,
} from 'lucide-vue-next'
import {
  buildComicLabEmbed,
  comicLabMovieDownloadUrl,
  downloadComicLabChapters,
  ensureComicLabMovie,
  fetchComicLabLibrary,
  fetchComicLabTargets,
  parseComicLab,
  parseComicLabMovie,
} from '../api/comicLab'
import ComicLabReader from '../components/ComicLabReader.vue'
import ComicLabTargetPanel from '../components/ComicLabTargetPanel.vue'

const SAMPLE_URL = 'https://rgrnwmvwhf1.com/h5/pages/comic/comic-detail.html?id=320051'
const MAX_SELECTION = 200
const IMAGE_BATCH_SIZE = 10
const HLS_BATCH_SIZE = 1

const url = ref(SAMPLE_URL)
const work = ref(null)
const listing = ref([])
const movie = ref(null)
const moviePreparing = ref(false)
const selectedChapterIds = ref([])
const loading = ref(false)
const downloading = ref(false)
const error = ref('')
const notice = ref('')
const LIBRARY_PAGE_SIZE = 6
const library = ref({ books: [], page: 1, size: LIBRARY_PAGE_SIZE, total: 0, totalPages: 1 })
const libraryLoading = ref(false)
const libraryError = ref('')
const readerWorkId = ref(null)
const readerTargetId = ref('default')
const targetPanelOpen = ref(false)
const embedUrl = ref('')
const embedHost = ref('')
const embedLoading = ref(false)
const savedTargets = ref([])

const busy = computed(() => loading.value || downloading.value)
const selectedCount = computed(() => selectedChapterIds.value.length)
const vipChapters = computed(() => work.value?.chapters.filter((chapter) => chapter.vip) || [])
const movieDownloadHref = computed(() => (movie.value ? comicLabMovieDownloadUrl(movie.value.pageUrl) : ''))

/** 视频详情页路径形如 /h5/pages/movie/movie-look.html */
function isMovieUrl(raw) {
  try {
    return /\/movie\//i.test(new URL(raw).pathname)
  } catch (error) {
    return false
  }
}

function formatSeconds(seconds) {
  if (!seconds || seconds <= 0) return ''
  const total = Math.round(seconds)
  const hours = Math.floor(total / 3600)
  const minutes = Math.floor((total % 3600) / 60)
  const rest = total % 60
  const pad = (value) => String(value).padStart(2, '0')
  return hours > 0 ? `${hours}:${pad(minutes)}:${pad(rest)}` : `${minutes}:${pad(rest)}`
}

async function handleParse() {
  if (busy.value) return
  error.value = ''
  notice.value = ''
  work.value = null
  listing.value = []
  movie.value = null
  selectedChapterIds.value = []
  if (!url.value.trim()) {
    error.value = '请输入要解析的站点或作品地址'
    return
  }

  loading.value = true
  try {
    const raw = url.value.trim()
    if (isMovieUrl(raw)) {
      movie.value = await parseComicLabMovie(raw)
      loadSavedTargets()
      notice.value = `已获取完整版视频：${movie.value.duration || formatSeconds(movie.value.totalSeconds)}，共 ${movie.value.segmentCount} 个分片`
      return
    }
    const result = await parseComicLab(raw)
    loadSavedTargets()
    if (result.listing && result.listing.length) {
      listing.value = result.listing
      notice.value = `这是作品列表页，共 ${result.listing.length} 部作品，点击任意作品继续解析`
      return
    }
    work.value = result
    url.value = work.value.pageUrl
    notice.value = `解析成功，共 ${work.value.chapterCount} 个章节，其中 ${work.value.vipCount} 个 VIP 章节`
  } catch (err) {
    error.value = err.message || '作品解析失败'
    // 解析不了（接口不兼容 / 有验证墙）就直接退回内嵌播放，输入地址即可在线观看，不必先下载
    await openEmbed(url.value, { quiet: true })
  } finally {
    loading.value = false
  }
}

/** 内嵌播放：带验证墙或依赖登录态的站点，由浏览器直接加载官方播放页 */
async function openEmbed(raw, { quiet = false } = {}) {
  if (embedLoading.value) return false
  const value = String(raw || '').trim()
  if (!value) {
    if (!quiet) error.value = '请输入要在线观看的页面地址'
    return false
  }
  if (!quiet) {
    error.value = ''
    notice.value = ''
  }
  embedLoading.value = true
  try {
    const data = await buildComicLabEmbed(value)
    embedHost.value = data.host
    embedUrl.value = data.embedUrl
    notice.value = `已在内嵌播放器加载 ${data.host}；该域名已自动保存，下次可直接选择`
    loadSavedTargets()
    return true
  } catch (err) {
    if (!quiet) error.value = err.message || '在线播放地址生成失败'
    return false
  } finally {
    embedLoading.value = false
  }
}

function handleEmbed() {
  openEmbed(url.value)
}

/** 已保存的站点，后续可直接回填地址复用 */
async function loadSavedTargets() {
  try {
    savedTargets.value = await fetchComicLabTargets()
  } catch (error) {
    // 读取失败不影响解析与播放
  }
}

function useSavedTarget(target) {
  if (!target?.sampleUrl) return
  url.value = target.sampleUrl
  notice.value = `已填入 ${target.name} 的地址，点击「解析作品」或「在线观看」继续`
}

/** 列表页选中作品后回填详情页地址并继续解析 */
function pickListingItem(item) {
  url.value = item.pageUrl
  handleParse()
}

function toggleChapter(chapterId) {
  notice.value = ''
  const index = selectedChapterIds.value.indexOf(chapterId)
  if (index >= 0) {
    selectedChapterIds.value.splice(index, 1)
    return
  }
  if (selectedChapterIds.value.length >= MAX_SELECTION) {
    notice.value = `单次最多下载 ${MAX_SELECTION} 个章节，请先取消部分选择`
    return
  }
  selectedChapterIds.value.push(chapterId)
}

function selectChapters(chapters) {
  selectedChapterIds.value = chapters.map((chapter) => chapter.id)
  notice.value = chapters.length > MAX_SELECTION
    ? `已全选 ${chapters.length} 个章节；超过手动单次 ${MAX_SELECTION} 章上限时，可直接使用「下载全部章节」自动分批`
    : `已选择 ${selectedChapterIds.value.length} 个章节`
}

async function handleDownload() {
  if (busy.value || !work.value) return
  error.value = ''
  notice.value = ''
  if (!selectedChapterIds.value.length) {
    error.value = '请先勾选需要下载的章节'
    return
  }
  if (selectedChapterIds.value.length > MAX_SELECTION) {
    error.value = `单次最多下载 ${MAX_SELECTION} 个章节，请减少选择后分批下载`
    return
  }

  downloading.value = true
  notice.value = `正在抓取并解码 ${selectedChapterIds.value.length} 个章节，请保持页面打开`
  try {
    const result = await downloadComicLabChapters(work.value.pageUrl, selectedChapterIds.value)
    notice.value = `已触发浏览器下载：${result.filename}（${formatBytes(result.size)}），并已加入下方漫画目录`
    await loadLibrary(1)
  } catch (err) {
    error.value = err.message || '章节下载失败'
    notice.value = ''
  } finally {
    downloading.value = false
  }
}

function createDownloadBatches(chapters) {
  const batches = []
  let current = []
  for (const chapter of chapters) {
    const limit = chapter.type === 2 ? HLS_BATCH_SIZE : IMAGE_BATCH_SIZE
    if (current.length && (current[0].type !== chapter.type || current.length >= limit)) {
      batches.push(current)
      current = []
    }
    current.push(chapter)
  }
  if (current.length) batches.push(current)
  return batches
}

async function handleDownloadAll() {
  if (busy.value || !work.value) return
  error.value = ''
  notice.value = ''
  const chapters = work.value.chapters
  const batches = createDownloadBatches(chapters)
  selectedChapterIds.value = chapters.map((chapter) => chapter.id)
  downloading.value = true
  let completedBatches = 0
  let totalBytes = 0
  try {
    for (let index = 0; index < batches.length; index++) {
      const batch = batches[index]
      notice.value = `全部下载进行中：第 ${index + 1}/${batches.length} 批，包含 ${batch.length} 章；请允许浏览器下载多个文件`
      const result = await downloadComicLabChapters(
        work.value.pageUrl,
        batch.map((chapter) => chapter.id),
      )
      totalBytes += result.size
      completedBatches++
    }
    await loadLibrary(1)
    notice.value = `全部下载完成：共 ${chapters.length} 章、${batches.length} 个 ZIP（${formatBytes(totalBytes)}），已全部加入漫画目录`
  } catch (err) {
    error.value = `第 ${completedBatches + 1}/${batches.length} 批下载失败：${err.message || '未知错误'}；已完成 ${completedBatches} 批，可重新点击全部下载重试`
    notice.value = ''
    await loadLibrary(1)
  } finally {
    downloading.value = false
  }
}

/** 解析后直接在线播放：后端确保入库（首次会先下载完整版），随后打开阅读器 */
async function handleMoviePlay() {
  if (!movie.value || moviePreparing.value) return
  moviePreparing.value = true
  notice.value = '正在准备视频，首次播放需要先下载完整版，可能需要几十秒…'
  error.value = ''
  try {
    const play = await ensureComicLabMovie(movie.value.pageUrl)
    await loadLibrary(1)
    notice.value = play.downloaded ? '视频已下载并加入视频库，开始播放' : '视频已在视频库中，开始播放'
    openReader({ targetId: play.targetId, workId: play.workId })
  } catch (err) {
    error.value = err.message || '视频准备失败'
  } finally {
    moviePreparing.value = false
  }
}

/** 视频下载由浏览器直连后端完成，下载结束后视频会写入库，这里延时刷新一次目录 */
function handleMovieDownload() {
  notice.value = '正在下载完整视频，完成后会自动加入下方视频库；大文件可能需要几分钟，也可稍后点「刷新目录」'
  setTimeout(() => loadLibrary(1), 20000)
}

function clearResult() {
  if (busy.value) return
  work.value = null
  listing.value = []
  movie.value = null
  selectedChapterIds.value = []
  error.value = ''
  notice.value = ''
}

function formatBytes(bytes) {
  if (!bytes) return '0 B'
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

async function loadLibrary(page = 1) {
  libraryLoading.value = true
  libraryError.value = ''
  try {
    library.value = await fetchComicLabLibrary(page, LIBRARY_PAGE_SIZE)
  } catch (err) {
    libraryError.value = err.message || '漫画目录读取失败'
  } finally {
    libraryLoading.value = false
  }
}

function formatDate(timestamp) {
  if (!timestamp) return ''
  return new Date(timestamp).toLocaleString('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  })
}

function openReader(book) {
  readerTargetId.value = book.targetId || 'default'
  readerWorkId.value = book.workId
}

function useTarget(target) {
  targetPanelOpen.value = false
  work.value = null
  listing.value = []
  movie.value = null
  selectedChapterIds.value = []
  error.value = ''
  url.value = target.sampleUrl
  notice.value = `已添加「${target.name}」，作品地址已填入，点击「解析作品」即可继续`
}

onMounted(() => {
  loadLibrary(1)
  loadSavedTargets()
})
</script>

<template>
  <main class="mx-auto max-w-6xl px-6 pb-20 pt-10">
    <div class="animate-fade-up">
      <RouterLink
        to="/"
        class="inline-flex items-center gap-1.5 text-xs font-medium text-slate-500 transition-colors hover:text-slate-800 dark:text-slate-400 dark:hover:text-white"
      >
        <ArrowLeft :size="14" />
        返回首页
      </RouterLink>

      <div class="mt-4 flex flex-wrap items-end justify-between gap-4">
        <div>
          <span
            class="inline-flex items-center gap-1.5 rounded-full border border-rose-200/70 bg-rose-50 px-2.5 py-1 text-[11px] font-medium text-rose-600 dark:border-rose-400/20 dark:bg-rose-400/10 dark:text-rose-300"
          >
            <ShieldCheck :size="12" />
            解析 + 在线观看 · novel-service · 8089
          </span>
          <h1 class="mt-3 text-3xl font-semibold tracking-tight sm:text-4xl">漫画与视频在线解析</h1>
          <p class="mt-2 max-w-2xl text-sm leading-6 text-slate-500 dark:text-slate-400">
            输入站点地址即可解析章节并下载；解析不了或需要登录态的站点，直接在内嵌播放器里在线观看，新域名会自动保存。
          </p>
        </div>
        <button
          type="button"
          class="inline-flex items-center gap-2 rounded-xl border border-slate-200 bg-white/70 px-4 py-2.5 text-sm text-slate-600 shadow-sm transition-colors hover:border-rose-300 hover:text-rose-600 dark:border-white/10 dark:bg-slate-900/60 dark:text-slate-300"
          @click="targetPanelOpen = true"
        >
          <Settings :size="16" />
          靶场设置
        </button>
      </div>
    </div>

    <section
      class="mt-7 flex gap-3 rounded-2xl border border-amber-200/80 bg-amber-50/80 p-4 text-sm text-amber-800 dark:border-amber-400/20 dark:bg-amber-400/10 dark:text-amber-200"
    >
      <ShieldCheck :size="18" class="mt-0.5 shrink-0" />
      <p class="leading-6">
        支持任意公开站点：能解析的漫画 / 视频 / 小说会自动入库并可下载；解析不了、有验证墙或依赖登录态的站点，会直接用内嵌播放器打开官方页面在线观看。
        新访问的域名会自动保存到「靶场设置」，下次点一下即可复用。单次最多下载 {{ MAX_SELECTION }} 个章节。
      </p>
    </section>

    <section
      class="mt-5 rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60 sm:p-6"
    >
      <form @submit.prevent="handleParse">
        <label for="comic-lab-url" class="text-sm font-medium">站点或作品地址</label>
        <div class="mt-2 flex flex-col gap-3 sm:flex-row">
          <input
            id="comic-lab-url"
            v-model="url"
            type="url"
            :disabled="busy"
            :placeholder="SAMPLE_URL"
            class="min-w-0 flex-1 rounded-xl border border-slate-200 bg-white px-4 py-3 text-sm outline-none transition-colors placeholder:text-slate-400 focus:border-rose-400 focus:ring-2 focus:ring-rose-400/20 disabled:opacity-60 dark:border-white/10 dark:bg-slate-950/60 dark:focus:border-rose-400"
          />
          <button
            type="submit"
            :disabled="busy"
            class="inline-flex items-center justify-center gap-2 rounded-xl bg-slate-900 px-5 py-3 text-sm font-medium text-white transition-colors hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
          >
            <Loader2 v-if="loading" :size="16" class="animate-spin" />
            <Search v-else :size="16" />
            {{ loading ? '正在解析' : '解析作品' }}
          </button>
          <button
            v-if="work || listing.length || movie"
            type="button"
            :disabled="busy"
            class="inline-flex items-center justify-center gap-2 rounded-xl border border-slate-200 px-4 py-3 text-sm text-slate-600 transition-colors hover:bg-slate-50 disabled:opacity-60 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
            @click="clearResult"
          >
            <X :size="16" />
            取消
          </button>
          <button
            type="button"
            :disabled="busy || embedLoading"
            class="inline-flex items-center justify-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm font-medium text-rose-600 transition-colors hover:bg-rose-100 disabled:opacity-60 dark:border-rose-400/20 dark:bg-rose-400/10 dark:text-rose-300 dark:hover:bg-rose-400/20"
            @click="handleEmbed"
          >
            <Loader2 v-if="embedLoading" :size="16" class="animate-spin" />
            <Play v-else :size="16" />
            在线观看
          </button>
        </div>
      </form>

      <div v-if="savedTargets.length" class="mt-3 flex flex-wrap items-center gap-2">
        <span class="text-[11px] text-slate-400">已保存站点：</span>
        <button
          v-for="target in savedTargets"
          :key="target.id"
          type="button"
          class="inline-flex max-w-[14rem] items-center gap-1 truncate rounded-full border border-slate-200 bg-white px-2.5 py-1 text-[11px] text-slate-500 transition-colors hover:border-rose-300 hover:text-rose-600 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-400 dark:hover:border-rose-400/50"
          :title="target.sampleUrl"
          @click="useSavedTarget(target)"
        >
          <ShieldCheck :size="11" class="shrink-0" />
          <span class="truncate">{{ target.name }}</span>
        </button>
      </div>

      <p class="mt-2 text-xs leading-5 text-slate-500 dark:text-slate-400">
        能解析的站点会直接列出章节与下载入口；解析不了的站点会自动在内嵌播放器里打开官方页面，线上观看无需先下载。新访问的域名会自动保存到「靶场设置」，下次点上方标签即可复用。
      </p>

      <div
        v-if="error"
        class="mt-4 flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 p-3 text-sm text-red-700 dark:border-red-400/20 dark:bg-red-400/10 dark:text-red-300"
      >
        <AlertCircle :size="17" class="mt-0.5 shrink-0" />
        <span>{{ error }}</span>
      </div>

      <div
        v-if="notice"
        class="mt-4 rounded-xl border border-sky-200 bg-sky-50 p-3 text-sm leading-6 text-sky-700 dark:border-sky-400/20 dark:bg-sky-400/10 dark:text-sky-300"
      >
        {{ notice }}
      </div>

      <div v-if="downloading" class="mt-4 h-1.5 overflow-hidden rounded-full bg-slate-100 dark:bg-white/5">
        <div class="h-full w-2/3 animate-pulse rounded-full bg-gradient-to-r from-rose-500 to-amber-400"></div>
      </div>
    </section>

    <section
      v-if="listing.length"
      class="mt-5 rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60 sm:p-6"
    >
      <div class="flex flex-wrap items-end justify-between gap-3">
        <div>
          <p class="text-[11px] font-medium uppercase tracking-wider text-rose-500">列表页</p>
          <h2 class="mt-1 text-lg font-semibold">共 {{ listing.length }} 部作品，点击任意作品继续解析</h2>
        </div>
        <span class="text-xs text-slate-500 dark:text-slate-400">列表页地址本身不含章节，需先选择作品</span>
      </div>

      <div class="mt-4 grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-4 xl:grid-cols-5">
        <button
          v-for="item in listing"
          :key="item.workId"
          type="button"
          :disabled="busy"
          class="group overflow-hidden rounded-xl border border-slate-200 bg-white text-left transition-colors hover:border-rose-300 disabled:opacity-60 dark:border-white/10 dark:bg-slate-950/60 dark:hover:border-rose-400/50"
          @click="pickListingItem(item)"
        >
          <div class="relative aspect-[3/4] w-full overflow-hidden bg-slate-100 dark:bg-white/5">
            <img
              v-if="item.cover"
              :src="item.cover"
              :alt="item.title"
              loading="lazy"
              referrerpolicy="no-referrer"
              class="h-full w-full object-cover transition-transform duration-300 group-hover:scale-105"
              @error="$event.target.style.display = 'none'"
            />
          </div>
          <div class="p-2.5">
            <p class="line-clamp-2 text-xs font-medium leading-5 text-slate-800 dark:text-slate-100">{{ item.title }}</p>
            <p class="mt-1 text-[11px] text-slate-500 dark:text-slate-400">
              ID {{ item.workId }}<span v-if="item.chapterCount"> · {{ item.chapterCount }} 话</span>
            </p>
          </div>
        </button>
      </div>
    </section>

    <section
      v-if="movie"
      class="mt-5 rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60 sm:p-6"
    >
      <div class="flex flex-col gap-4 sm:flex-row">
        <div v-if="movie.cover" class="w-full shrink-0 overflow-hidden rounded-xl bg-slate-100 dark:bg-white/5 sm:w-44">
          <img
            :src="movie.cover"
            :alt="movie.title"
            referrerpolicy="no-referrer"
            class="h-full w-full object-cover"
            @error="$event.target.style.display = 'none'"
          />
        </div>
        <div class="min-w-0 flex-1">
          <p class="text-[11px] font-medium uppercase tracking-wider text-rose-500">视频 ID · {{ movie.movieId }}</p>
          <h2 class="mt-2 break-words text-lg font-semibold">{{ movie.title }}</h2>
          <p class="mt-2 text-sm text-slate-500 dark:text-slate-400">
            完整时长 {{ movie.duration || formatSeconds(movie.totalSeconds) }} · {{ movie.segmentCount }} 个分片
            <span v-if="movie.totalSeconds"> · 播放列表合计 {{ formatSeconds(movie.totalSeconds) }}</span>
          </p>
          <p class="mt-1 text-xs leading-5 text-slate-500 dark:text-slate-400">
            页面只播放试看片段，这里解析到的是完整版播放列表；点「在线播放」可直接观看完整版（首次会自动下载入库），也可以单独下载文件。
          </p>
          <div class="mt-4 flex flex-wrap items-center gap-3">
            <button
              type="button"
              :disabled="moviePreparing"
              class="inline-flex items-center gap-2 rounded-xl bg-rose-500 px-5 py-3 text-sm font-medium text-white transition-colors hover:bg-rose-600 disabled:opacity-60"
              @click="handleMoviePlay"
            >
              <Play :size="16" />
              {{ moviePreparing ? '正在准备…' : '在线播放' }}
            </button>
            <a
              :href="movieDownloadHref"
              class="inline-flex items-center gap-2 rounded-xl bg-slate-900 px-5 py-3 text-sm font-medium text-white transition-colors hover:bg-slate-700 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
              @click="handleMovieDownload"
            >
              <Download :size="16" />
              下载完整视频
            </a>
          </div>
        </div>
      </div>
    </section>

    <section
      v-if="work"
      class="mt-5 overflow-hidden rounded-2xl border border-slate-200/80 bg-white/80 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
    >
      <div class="border-b border-slate-200/70 p-5 dark:border-white/10 sm:p-6">
        <div class="flex flex-wrap items-start justify-between gap-4">
          <div class="min-w-0">
            <p class="text-[11px] font-medium uppercase tracking-wider text-rose-500">作品 ID · {{ work.workId }}</p>
            <h2 class="mt-2 break-words text-xl font-semibold">{{ work.title }}</h2>
            <p class="mt-2 text-sm text-slate-500 dark:text-slate-400">
              共 {{ work.chapterCount }} 章 · {{ work.vipCount }} 个 VIP 章节 · 已选 {{ selectedCount }} 章
            </p>
          </div>
          <FileArchive :size="30" class="shrink-0 text-rose-400" />
        </div>

        <div class="mt-4 flex flex-wrap gap-2">
          <button
            type="button"
            :disabled="busy || !vipChapters.length"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs font-medium text-slate-600 transition-colors hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
            @click="selectChapters(vipChapters)"
          >
            <CheckSquare :size="14" />
            选择 VIP 章节
          </button>
          <button
            type="button"
            :disabled="busy"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs font-medium text-slate-600 transition-colors hover:bg-slate-50 disabled:opacity-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
            @click="selectChapters(work.chapters)"
          >
            <CheckSquare :size="14" />
            全选（{{ work.chapterCount }}）
          </button>
          <button
            type="button"
            :disabled="busy || !work.chapterCount"
            class="inline-flex items-center gap-1.5 rounded-lg bg-rose-600 px-3 py-2 text-xs font-medium text-white transition-colors hover:bg-rose-500 disabled:cursor-not-allowed disabled:opacity-50"
            @click="handleDownloadAll"
          >
            <Loader2 v-if="downloading" :size="14" class="animate-spin" />
            <Download v-else :size="14" />
            下载全部章节
          </button>
          <button
            type="button"
            :disabled="busy || !selectedCount"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs font-medium text-slate-600 transition-colors hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
            @click="selectedChapterIds = []"
          >
            <Square :size="14" />
            清空选择
          </button>
        </div>
      </div>

      <div class="max-h-[30rem] overflow-y-auto p-3 sm:p-4">
        <label
          v-for="chapter in work.chapters"
          :key="chapter.id"
          class="flex cursor-pointer items-center gap-3 rounded-xl border px-4 py-3 transition-colors"
          :class="
            selectedChapterIds.includes(chapter.id)
              ? 'border-rose-300 bg-rose-50/70 dark:border-rose-400/30 dark:bg-rose-400/10'
              : 'border-transparent hover:bg-slate-50 dark:hover:bg-white/5'
          "
        >
          <input
            type="checkbox"
            :checked="selectedChapterIds.includes(chapter.id)"
            :disabled="busy"
            class="h-4 w-4 shrink-0 accent-rose-500"
            @change="toggleChapter(chapter.id)"
          />
          <span class="min-w-0 flex-1">
            <span class="flex flex-wrap items-center gap-2">
              <span class="font-medium">{{ chapter.title }}</span>
              <span v-if="chapter.type === 2" class="rounded-full bg-sky-100 px-2 py-0.5 text-[10px] font-medium text-sky-700 dark:bg-sky-400/10 dark:text-sky-300">有声漫</span>
              <span
                class="rounded-full px-2 py-0.5 text-[10px] font-medium"
                :class="
                  chapter.vip
                    ? 'bg-amber-100 text-amber-700 dark:bg-amber-400/10 dark:text-amber-300'
                    : 'bg-emerald-100 text-emerald-700 dark:bg-emerald-400/10 dark:text-emerald-300'
                "
              >
                {{ chapter.vip ? 'VIP' : '公开' }}
              </span>
            </span>
            <span class="mt-1 block text-xs text-slate-400">
              章节 ID {{ chapter.id }} · 排序 {{ chapter.sort }} · 标价 {{ chapter.price }}
            </span>
          </span>
        </label>
      </div>

      <div class="border-t border-slate-200/70 p-5 dark:border-white/10 sm:p-6">
        <button
          type="button"
          :disabled="busy || !selectedCount || selectedCount > MAX_SELECTION"
          class="inline-flex w-full items-center justify-center gap-2 rounded-xl bg-rose-600 px-5 py-3 text-sm font-medium text-white shadow-lg shadow-rose-600/20 transition-colors hover:bg-rose-500 disabled:cursor-not-allowed disabled:opacity-50 sm:w-auto"
          @click="handleDownload"
        >
          <Loader2 v-if="downloading" :size="17" class="animate-spin" />
          <Download v-else :size="17" />
          {{ downloading ? '正在生成 ZIP' : `下载所选章节${selectedCount ? `（${selectedCount}）` : ''}` }}
        </button>
        <p class="mt-3 text-xs leading-5 text-slate-400">
          ZIP 按章节 ID 分目录保存；图片保持原顺序，有声漫分片会解密并按播放顺序合并为 TS 文件。全部下载会自动分批，请允许浏览器下载多个文件。
        </p>
      </div>
    </section>

    <section class="mt-10">
      <div class="flex flex-wrap items-end justify-between gap-3">
        <div>
          <span class="inline-flex items-center gap-1.5 text-[11px] font-semibold uppercase tracking-wider text-rose-500">
            <Library :size="14" />
            已下载漫画
          </span>
          <h2 class="mt-2 text-2xl font-semibold tracking-tight">我的漫画目录</h2>
          <p class="mt-1 text-sm text-slate-500 dark:text-slate-400">
            一部作品对应一本，共 {{ library.total }} 本；点击即可按原有顺序在线阅读。
          </p>
        </div>
        <button
          type="button"
          :disabled="libraryLoading"
          class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs text-slate-600 transition-colors hover:bg-slate-50 disabled:opacity-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
          @click="loadLibrary(library.page)"
        >
          <RefreshCw :size="14" :class="{ 'animate-spin': libraryLoading }" />
          刷新目录
        </button>
      </div>

      <div
        v-if="libraryError"
        class="mt-4 flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 p-3 text-sm text-red-700 dark:border-red-400/20 dark:bg-red-400/10 dark:text-red-300"
      >
        <AlertCircle :size="17" class="mt-0.5 shrink-0" />
        {{ libraryError }}
      </div>

      <div v-if="libraryLoading && !library.books.length" class="mt-6 flex items-center justify-center gap-2 py-16 text-sm text-slate-400">
        <Loader2 :size="18" class="animate-spin" />
        正在读取漫画目录
      </div>

      <div
        v-else-if="!library.books.length"
        class="mt-6 rounded-2xl border border-dashed border-slate-300 py-16 text-center dark:border-white/10"
      >
        <BookOpen :size="30" class="mx-auto text-slate-300 dark:text-slate-600" />
        <p class="mt-3 text-sm text-slate-500 dark:text-slate-400">还没有已下载漫画，解析并下载章节后会自动出现在这里。</p>
      </div>

      <div v-if="library.books.length" class="mt-6 grid gap-5 sm:grid-cols-2 lg:grid-cols-3">
        <article
          v-for="book in library.books"
          :key="`${book.targetId}-${book.workId}`"
          class="group overflow-hidden rounded-2xl border border-slate-200/80 bg-white/80 shadow-sm transition-all hover:-translate-y-1 hover:shadow-lg dark:border-white/10 dark:bg-slate-900/60"
        >
          <div class="relative h-44 overflow-hidden bg-slate-100 dark:bg-slate-800">
            <img
              v-if="book.coverUrl"
              :src="book.coverUrl"
              :alt="book.title"
              loading="lazy"
              class="h-full w-full object-cover object-top transition-transform duration-300 group-hover:scale-105"
            />
            <BookOpen v-else :size="36" class="absolute inset-0 m-auto text-slate-300" />
            <span class="absolute bottom-2 right-2 rounded-full bg-slate-950/70 px-2 py-1 text-[10px] text-white backdrop-blur">
              {{ book.chapterCount }} 章 · {{ book.hasVideo ? `${book.imageCount} 段` : (book.hasText ? '小说' : `${book.imageCount} 张`) }}
            </span>
          </div>
          <div class="p-4">
            <p class="text-[10px] font-medium text-rose-500">作品 ID · {{ book.workId }}</p>
            <h3 class="mt-1.5 line-clamp-2 min-h-10 text-sm font-semibold leading-5">{{ book.title }}</h3>
            <p class="mt-2 text-[11px] text-slate-400">更新于 {{ formatDate(book.updatedAt) }}</p>
            <button
              type="button"
              class="mt-4 inline-flex w-full items-center justify-center gap-2 rounded-xl bg-slate-900 px-4 py-2.5 text-xs font-medium text-white transition-colors hover:bg-rose-600 dark:bg-white dark:text-slate-900 dark:hover:bg-rose-500 dark:hover:text-white"
              @click="openReader(book)"
            >
              <BookOpen :size="15" />
              {{ book.hasVideo ? '在线播放' : '在线阅读' }}
            </button>
          </div>
        </article>
      </div>

      <nav v-if="library.totalPages > 1" class="mt-6 flex items-center justify-center gap-4" aria-label="漫画目录分页">
        <button
          type="button"
          :disabled="libraryLoading || library.page <= 1"
          class="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-3 py-2 text-xs disabled:opacity-40 dark:border-white/10"
          @click="loadLibrary(library.page - 1)"
        >
          <ChevronLeft :size="14" />
          上一页
        </button>
        <span class="text-xs tabular-nums text-slate-500 dark:text-slate-400">
          第 {{ library.page }} / {{ library.totalPages }} 页
        </span>
        <button
          type="button"
          :disabled="libraryLoading || library.page >= library.totalPages"
          class="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-3 py-2 text-xs disabled:opacity-40 dark:border-white/10"
          @click="loadLibrary(library.page + 1)"
        >
          下一页
          <ChevronRight :size="14" />
        </button>
      </nav>
    </section>

    <ComicLabReader
      v-if="readerWorkId"
      :target-id="readerTargetId"
      :work-id="readerWorkId"
      @close="readerWorkId = null"
    />
    <ComicLabTargetPanel v-if="targetPanelOpen" @close="targetPanelOpen = false" @use="useTarget" />

    <Teleport to="body">
      <div v-if="embedUrl" class="fixed inset-0 z-50 flex flex-col bg-slate-950/85 backdrop-blur">
        <header class="flex shrink-0 flex-wrap items-center gap-3 border-b border-white/10 px-4 py-3 text-white">
          <div class="min-w-0 flex-1">
            <p class="flex items-center gap-2 text-sm font-medium">
              <Play :size="14" class="text-rose-400" />
              在线观看 · {{ embedHost }}
            </p>
            <p class="truncate text-[11px] text-white/50">{{ embedUrl }}</p>
          </div>
          <a
            :href="embedUrl"
            target="_blank"
            rel="noreferrer noopener"
            class="inline-flex items-center gap-1.5 rounded-lg border border-white/20 px-3 py-1.5 text-xs text-white/80 transition-colors hover:bg-white/10"
          >
            新窗口打开
          </a>
          <button
            type="button"
            class="grid h-8 w-8 place-items-center rounded-lg text-white/70 transition-colors hover:bg-white/10 hover:text-white"
            @click="embedUrl = ''"
          >
            <X :size="18" />
          </button>
        </header>
        <iframe
          :src="embedUrl"
          class="min-h-0 w-full flex-1 border-0 bg-white"
          referrerpolicy="no-referrer"
          allow="autoplay; fullscreen; encrypted-media; picture-in-picture"
          allowfullscreen
        ></iframe>
      </div>
    </Teleport>
  </main>
</template>
