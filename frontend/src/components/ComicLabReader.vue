<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import {
  AlertCircle,
  BookOpen,
  ChevronLeft,
  ChevronRight,
  List,
  Loader2,
  X,
} from 'lucide-vue-next'
import { comicLabImageUrl, fetchComicLabBook } from '../api/comicLab'
import mpegts from 'mpegts.js'

const props = defineProps({
  targetId: { type: String, required: true },
  workId: { type: Number, required: true },
})
const emit = defineEmits(['close'])

const book = ref(null)
const chapterId = ref(null)
const mode = ref('scroll')
const pageIndex = ref(0)
const loading = ref(true)
const error = ref('')
const content = ref(null)
const textContent = ref('')
const textLoading = ref(false)
const previousBodyOverflow = document.body.style.overflow

const chapters = computed(() => book.value?.chapters || [])
const chapter = computed(() => chapters.value.find((item) => item.id === chapterId.value) || null)
const images = computed(() => chapter.value?.images || [])
const currentImage = computed(() => images.value[pageIndex.value] || '')
const currentImageUrl = computed(() => currentImage.value ? imageUrl(currentImage.value) : '')
const isVideoChapter = computed(() => images.value.some((filename) => isVideo(filename)))
const isTextChapter = computed(() => images.value.some((filename) => isText(filename)))

function isText(filename) {
  return String(filename || '').toLowerCase().endsWith('.txt')
}

function isVideo(filename) {
  const name = String(filename || '').toLowerCase()
  return name.endsWith('.ts') || name.endsWith('.mp4')
}

/** 只有裸 TS 才需要 mpegts.js 转封装；MP4 走原生播放器，进度条可任意拖动。 */
function isTsFile(filename) {
  return String(filename || '').toLowerCase().endsWith('.ts')
}

// 单段有声漫不可能超过 12 小时，超过即判定为旧版合并下载导致的时长异常。
const ABNORMAL_DURATION_SECONDS = 12 * 3600

function formatDuration(totalSeconds) {
  if (!Number.isFinite(totalSeconds) || totalSeconds < 0) return '未知'
  const total = Math.floor(totalSeconds)
  const h = Math.floor(total / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
}

function checkAbnormalDuration(element) {
  const duration = element.duration
  if (!Number.isFinite(duration) || duration <= 0) return
  if (duration > ABNORMAL_DURATION_SECONDS) {
    error.value = `该有声漫章节为旧版合并下载，播放器显示时长异常（${formatDuration(duration)}）。请关闭阅读器，回到上方重新解析作品并重新下载该章节；新版会按播放列表分段保存为 001.ts、002.ts，时长即可恢复正常。`
  }
}

function destroyTsPlayer(element) {
  const durationHandler = element._comicLabDurationHandler
  if (durationHandler) {
    element.removeEventListener('durationchange', durationHandler)
    element.removeEventListener('loadedmetadata', durationHandler)
    element._comicLabDurationHandler = null
  }
  const player = element._comicLabTsPlayer
  if (!player) return
  element._comicLabTsPlayer = null
  player.pause()
  player.unload()
  player.detachMediaElement()
  player.destroy()
}

function attachTsPlayer(element, url) {
  destroyTsPlayer(element)
  if (!url) return
  if (!mpegts.isSupported()) {
    error.value = '当前浏览器不支持 MSE，无法在线播放 TS；请下载 ZIP 后使用本地播放器'
    return
  }
  try {
    const player = mpegts.createPlayer(
      { type: 'mpegts', isLive: false, url },
      {
        enableWorker: true,
        // 长视频必须按需加载：原来 lazyLoad 关掉，mpegts.js 会一路把整个 TS 转封装进
        // MSE SourceBuffer，撑到配额抛 QuotaExceededError 后它只会挂起转封装任务，
        // 而挂起路径不注册 timeupdate，永远不会恢复——于是长视频播到缓冲末尾（约 9 分钟）就卡死。
        lazyLoad: true,
        lazyLoadMaxDuration: 3 * 60,
        lazyLoadRecoverDuration: 30,
        // 播过去的老数据及时清掉，避免累积撑爆配额
        autoCleanupSourceBuffer: true,
        autoCleanupMaxBackwardDuration: 3 * 60,
        autoCleanupMinBackwardDuration: 2 * 60,
      },
    )
    element._comicLabTsPlayer = player
    player.on(mpegts.Events.ERROR, (_type, _details, info) => {
      if (!element._comicLabTsPlayer) return
      error.value = `有声漫播放失败：${info?.msg || '媒体加载或转封装失败'}`
      destroyTsPlayer(element)
    })
    player.attachMediaElement(element)
    player.load()
    const durationHandler = () => checkAbnormalDuration(element)
    element._comicLabDurationHandler = durationHandler
    element.addEventListener('durationchange', durationHandler)
    element.addEventListener('loadedmetadata', durationHandler)
  } catch (err) {
    error.value = `有声漫播放初始化失败：${err.message || '未知错误'}`
    destroyTsPlayer(element)
  }
}

const vMpegts = {
  mounted(element, binding) {
    attachTsPlayer(element, binding.value)
  },
  updated(element, binding) {
    if (binding.value !== binding.oldValue) {
      attachTsPlayer(element, binding.value)
    }
  },
  beforeUnmount(element) {
    destroyTsPlayer(element)
  },
}

async function loadBook() {
  loading.value = true
  error.value = ''
  try {
    book.value = await fetchComicLabBook(props.targetId, props.workId)
    if (!chapters.value.length) {
      error.value = '这本漫画还没有已下载章节'
      return
    }
    chapterId.value = chapters.value[0].id
    // 有声漫可能包含多个独立播放列表，默认单段播放，避免同时加载多个大文件。
    mode.value = isVideoChapter.value ? 'page' : 'scroll'
  } catch (err) {
    error.value = err.message || '漫画目录读取失败'
  } finally {
    loading.value = false
  }
}

function imageUrl(filename) {
  return comicLabImageUrl(props.targetId, props.workId, chapterId.value, filename)
}

/** 小说章节只有一个 .txt 文件，直接取文本渲染 */
async function loadText() {
  const filename = images.value[0]
  if (!filename || !isText(filename)) {
    textContent.value = ''
    return
  }
  textLoading.value = true
  textContent.value = ''
  try {
    const response = await fetch(imageUrl(filename))
    if (!response.ok) {
      throw new Error(`正文读取失败（HTTP ${response.status}）`)
    }
    textContent.value = await response.text()
  } catch (err) {
    error.value = err.message || '正文读取失败'
  } finally {
    textLoading.value = false
  }
}

watch(chapterId, () => {
  if (isTextChapter.value) {
    loadText()
  } else {
    textContent.value = ''
  }
})

function resetScroll() {
  nextTick(() => content.value?.scrollTo({ top: 0, behavior: 'auto' }))
}

function resetReaderPosition() {
  pageIndex.value = 0
  resetScroll()
}

function setMode(value) {
  mode.value = value
  resetScroll()
}

function previousPage() {
  if (pageIndex.value <= 0) return
  pageIndex.value--
  resetScroll()
}

function nextPage() {
  if (pageIndex.value >= images.value.length - 1) return
  pageIndex.value++
  resetScroll()
}

function handleKeydown(event) {
  if (event.key === 'Escape') {
    emit('close')
  } else if (mode.value === 'page' && event.key === 'ArrowLeft') {
    previousPage()
  } else if (mode.value === 'page' && event.key === 'ArrowRight') {
    nextPage()
  }
}

onMounted(() => {
  document.body.style.overflow = 'hidden'
  window.addEventListener('keydown', handleKeydown)
  loadBook()
})

onUnmounted(() => {
  document.body.style.overflow = previousBodyOverflow
  window.removeEventListener('keydown', handleKeydown)
})
</script>

<template>
  <Teleport to="body">
    <div class="fixed inset-0 z-50 flex h-screen flex-col bg-slate-950 text-white" role="dialog" aria-modal="true">
      <header class="shrink-0 border-b border-white/10 bg-slate-900/95 px-4 py-3 backdrop-blur sm:px-6">
        <div class="mx-auto flex max-w-7xl flex-wrap items-center gap-3">
          <BookOpen :size="20" class="shrink-0 text-rose-400" />
          <div class="min-w-0 flex-1">
            <h2 class="truncate text-sm font-semibold sm:text-base">{{ book?.title || '正在打开漫画' }}</h2>
            <p class="mt-0.5 text-[11px] text-slate-400">
              {{ chapter ? `${chapter.title} · ${images.length} ${isVideoChapter ? '段视频' : (isTextChapter ? '章正文' : '张图片')}` : '按目录顺序阅读' }}
            </p>
          </div>

          <select
            v-if="chapters.length"
            v-model="chapterId"
            class="max-w-40 rounded-lg border border-white/10 bg-slate-800 px-2.5 py-2 text-xs outline-none"
            aria-label="选择章节"
            @change="resetReaderPosition"
          >
            <option v-for="item in chapters" :key="item.id" :value="item.id">
              {{ item.title }}
            </option>
          </select>

          <div class="inline-flex rounded-lg bg-white/5 p-1 text-xs">
            <button
              type="button"
              class="rounded-md px-2.5 py-1.5"
              :class="mode === 'scroll' ? 'bg-rose-500 text-white' : 'text-slate-300'"
              @click="setMode('scroll')"
            >
              下滑阅读
            </button>
            <button
              type="button"
              class="inline-flex items-center gap-1 rounded-md px-2.5 py-1.5"
              :class="mode === 'page' ? 'bg-rose-500 text-white' : 'text-slate-300'"
              @click="setMode('page')"
            >
              <List :size="13" />
              单页阅读
            </button>
          </div>

          <button
            type="button"
            class="grid h-9 w-9 place-items-center rounded-lg border border-white/10 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
            aria-label="关闭阅读器"
            @click="emit('close')"
          >
            <X :size="18" />
          </button>
        </div>
      </header>

      <div v-if="loading" class="flex flex-1 items-center justify-center gap-2 text-sm text-slate-300">
        <Loader2 :size="20" class="animate-spin" />
        正在读取漫画目录
      </div>

      <div v-else-if="error" class="flex flex-1 items-center justify-center p-6">
        <div class="flex max-w-lg items-start gap-2 rounded-xl border border-red-400/20 bg-red-400/10 p-4 text-sm text-red-200">
          <AlertCircle :size="18" class="mt-0.5 shrink-0" />
          {{ error }}
        </div>
      </div>

      <template v-else-if="chapter">
        <div v-if="isTextChapter" class="min-h-0 flex-1 overflow-y-auto" style="background:#f5f1e8">
          <article class="mx-auto max-w-3xl whitespace-pre-wrap px-5 py-8 text-[15px] leading-8 sm:px-8 sm:text-base" style="color:#1f2937">
            {{ textLoading ? '正在读取正文…' : textContent }}
          </article>
        </div>
        <div v-else ref="content" class="min-h-0 flex-1 overflow-y-auto overscroll-contain">
          <div v-if="mode === 'scroll'" class="mx-auto max-w-4xl bg-black shadow-2xl">
            <template v-for="(filename, index) in images" :key="filename">
              <video
                v-if="isVideo(filename) && isTsFile(filename)"
                v-mpegts="imageUrl(filename)"
                controls
                playsinline
                crossorigin="anonymous"
                preload="metadata"
                class="block max-h-[calc(100vh-10rem)] w-full bg-black"
              />
              <video
                v-else-if="isVideo(filename)"
                :src="imageUrl(filename)"
                controls
                playsinline
                preload="metadata"
                class="block max-h-[calc(100vh-10rem)] w-full bg-black"
              />
              <img
                v-else
                :src="imageUrl(filename)"
                :alt="`${chapter.title} 第 ${index + 1} 张`"
                :loading="index < 3 ? 'eager' : 'lazy'"
                class="block w-full"
              />
            </template>
            <p class="py-6 text-center text-xs text-slate-500">
              {{ isVideoChapter ? '本章播放列表' : '已看完本章' }} · 共 {{ images.length }} {{ isVideoChapter ? '段' : '张' }} · 可在顶部切换章节
            </p>
          </div>

          <div v-else class="flex min-h-full items-center justify-center p-3 sm:p-5">
            <video
              v-if="isVideo(currentImage) && isTsFile(currentImage)"
              :key="`${chapterId}-${pageIndex}`"
              v-mpegts="currentImageUrl"
              controls
              playsinline
              crossorigin="anonymous"
              preload="metadata"
              class="max-h-[calc(100vh-13rem)] w-full bg-black shadow-2xl"
            />
            <video
              v-else-if="isVideo(currentImage)"
              :key="`${chapterId}-${pageIndex}`"
              :src="currentImageUrl"
              controls
              playsinline
              preload="metadata"
              class="max-h-[calc(100vh-13rem)] w-full bg-black shadow-2xl"
            />
            <img
              v-else
              :key="`${chapterId}-${pageIndex}`"
              :src="currentImageUrl"
              :alt="`${chapter.title} 第 ${pageIndex + 1} 张`"
              class="max-h-[calc(100vh-13rem)] max-w-full object-contain shadow-2xl"
            />
          </div>
        </div>

        <footer v-if="mode === 'page' && !isTextChapter" class="shrink-0 border-t border-white/10 bg-slate-900/95 px-4 py-3">
          <div class="mx-auto flex max-w-3xl items-center justify-between gap-3">
            <button
              type="button"
              :disabled="pageIndex === 0"
              class="inline-flex items-center gap-1 rounded-lg border border-white/10 px-3 py-2 text-xs text-slate-200 disabled:cursor-not-allowed disabled:opacity-30"
              @click="previousPage"
            >
              <ChevronLeft :size="15" />
              {{ isVideoChapter ? '上一段' : '上一页' }}
            </button>
            <div class="text-center">
              <p class="text-sm font-medium tabular-nums">{{ pageIndex + 1 }} / {{ images.length }}</p>
              <p class="mt-0.5 hidden text-[10px] text-slate-500 sm:block">方向键 ← → 翻页，Esc 关闭</p>
            </div>
            <button
              type="button"
              :disabled="pageIndex >= images.length - 1"
              class="inline-flex items-center gap-1 rounded-lg bg-rose-600 px-3 py-2 text-xs font-medium text-white disabled:cursor-not-allowed disabled:opacity-30"
              @click="nextPage"
            >
              {{ isVideoChapter ? '下一段' : '下一页' }}
              <ChevronRight :size="15" />
            </button>
          </div>
        </footer>
      </template>
    </div>
  </Teleport>
</template>
