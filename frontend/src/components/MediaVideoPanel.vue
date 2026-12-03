<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import {
  AlertCircle,
  Bookmark,
  Check,
  ChevronLeft,
  Copy,
  Download,
  ExternalLink,
  Film,
  Globe,
  Loader2,
  PlayCircle,
  Trash2,
  Upload,
  X,
} from 'lucide-vue-next'
import { deleteLibraryItem, fetchVideoToc, libraryFileUrl, listLibrary, mediaProxyUrl, previewVideo, saveFileToDisk, saveToLibrary, uploadToLibrary } from '../api/media'
import { clearSites, initSavedSites, loadSites, removeSite, saveSite } from '../utils/mediaSites'
import { loadSetting, saveSetting } from '../api/settings'

const SITES_KIND = 'video'

/** 初始先用空值占位，挂载后从服务端设置里读取 */
const url = ref('')
const sites = ref([])
/** 网址搜索：站点的搜索地址模板（含 {keyword}）与关键词，存在服务端 search_templates.video */
const searchTemplate = ref('')
const searchKeyword = ref('')
const loading = ref(false)
const error = ref('')
const video = ref(null)
const selectedIndex = ref(0)
const copiedUrl = ref('')
const toc = ref(null)
/** 本地视频文件：直接播放，不走解析 */
const localVideo = ref(null)
const videoDrag = ref(false)
const videoInput = ref(null)
const localError = ref('')
/** 本地上传状态：选中视频后可上传到媒体库 */
const uploading = ref(false)
const uploadMessage = ref('')
/** 已下载到媒体库的视频 */
const library = ref([])
const libraryLoading = ref(false)

const selected = computed(() => video.value?.sources?.[selectedIndex.value] || null)
const playUrl = computed(() =>
  selected.value ? mediaProxyUrl(selected.value.url, { referer: video.value?.pageUrl }) : '',
)
const posterUrl = computed(() => {
  if (!video.value?.poster) {
    return ''
  }
  return mediaProxyUrl(video.value.poster, { referer: video.value.pageUrl })
})
const playError = ref('')
/** 解析失败的页面地址：用于「浏览器打开 / 复制地址」等补救操作 */
const failedUrl = ref('')
const copiedPage = ref('')

/* 本地视频：选择 / 拖拽 / 粘贴 */
function releaseLocalVideo() {
  if (!localVideo.value) {
    return
  }
  // 只释放 blob 临时地址，媒体库里的播放地址是后端文件地址
  if (localVideo.value.url?.startsWith('blob:')) {
    URL.revokeObjectURL(localVideo.value.url)
  }
  localVideo.value = null
}

function loadLocalVideo(file) {
  if (!file) {
    return
  }
  const isVideo = file.type.startsWith('video/') || /\.(mp4|m4v|webm|mkv|mov|avi|flv|ts)$/i.test(file.name)
  if (!isVideo) {
    localError.value = '请选择视频文件（mp4 / webm / mkv 等）'
    return
  }
  releaseLocalVideo()
  localError.value = ''
  uploadMessage.value = ''
  error.value = ''
  playError.value = ''
  toc.value = null
  video.value = null
  localVideo.value = {
    url: URL.createObjectURL(file),
    name: file.name || '本地视频',
    size: file.size,
    file,
  }
  // 浏览器不支持的编码（如部分 avi / mkv）交给播放器报错提示
}

/** 把本地选中的视频上传到媒体库，之后可在「已下载视频」回看 */
async function uploadLocalVideo() {
  if (!localVideo.value?.file || uploading.value) {
    return
  }
  uploading.value = true
  uploadMessage.value = ''
  localError.value = ''
  try {
    const item = await uploadToLibrary(localVideo.value.file, 'video')
    uploadMessage.value = `已上传 ${item.name}，可在下方「已下载视频」中回看`
    await loadLibrary()
  } catch (err) {
    localError.value = describeError(err)
  } finally {
    uploading.value = false
  }
}

function onPickVideo(event) {
  loadLocalVideo(event.target.files?.[0])
  event.target.value = ''
}

function onDropVideo(event) {
  videoDrag.value = false
  loadLocalVideo(event.dataTransfer?.files?.[0])
}

/** 剪贴板里带视频文件时直接播放，不影响普通文字粘贴 */
function onPasteVideo(event) {
  const file = Array.from(event.clipboardData?.files || []).find(
    (item) => item.type.startsWith('video/') || /\.(mp4|m4v|webm|mkv|mov)$/i.test(item.name),
  )
  if (file) {
    event.preventDefault()
    loadLocalVideo(file)
  }
}

onMounted(() => {
  window.addEventListener('paste', onPasteVideo)
  loadLibrary()
  // 站点收藏与搜索模板都在服务端，挂载后再回填（localStorage 只做一次性迁移）
  initSavedSites()
    .then(() => {
      sites.value = loadSites(SITES_KIND)
      if (!url.value) {
        url.value = sites.value[0]?.url || ''
      }
    })
    .catch(() => {})
  loadSearchTemplate().then((template) => {
    if (template) {
      searchTemplate.value = template
    }
  })
})
onUnmounted(() => {
  window.removeEventListener('paste', onPasteVideo)
  releaseLocalVideo()
})

/** 读取上次使用的搜索地址模板（服务端设置，失败时返回空串） */
async function loadSearchTemplate() {
  try {
    const all = await loadSetting('search_templates')
    return all?.video || ''
  } catch (err) {
    console.warn('读取搜索模板失败：', err)
    return ''
  }
}

/** 网址搜索：把关键词填进站点搜索地址后，直接走解析流程 */
async function handleSearch() {
  const template = (searchTemplate.value || '').trim()
  const keyword = (searchKeyword.value || '').trim()
  if (!template) {
    error.value = '请先填写搜索地址模板，例如 https://site.com/search?q={keyword}'
    return
  }
  if (!template.includes('{keyword}')) {
    error.value = '搜索地址模板需要包含 {keyword} 占位符，例如 https://site.com/search?q={keyword}'
    return
  }
  if (!keyword) {
    error.value = '请输入搜索关键词'
    return
  }
  try {
    const all = (await loadSetting('search_templates')) || {}
    await saveSetting('search_templates', { ...all, video: template })
  } catch (err) {
    // 服务端暂时不可用时只在本次使用，不阻塞搜索
    console.warn('搜索模板保存失败：', err)
  }
  url.value = template.split('{keyword}').join(encodeURIComponent(keyword))
  await handleParse()
}

/** 统一解析入口：详情页直接播放，列表页展示目录 */
async function handleParse(fromToc = false) {
  error.value = ''
  releaseLocalVideo()
  video.value = null
  playError.value = ''
  selectedIndex.value = 0
  if (!fromToc) {
    toc.value = null
  }
  const targets = splitAddresses(url.value)
  if (!targets.length) {
    error.value = '请输入视频页面地址，或一行一个粘贴视频直链'
    return
  }
  const invalid = targets.filter((item) => !/^https?:\/\//i.test(item))
  if (invalid.length) {
    error.value = `有 ${invalid.length} 个地址不是 http(s) 链接：${invalid[0]}`
    return
  }
  // 多行输入或视频文件直链：直接播放，不再解析页面
  if (targets.length > 1 || typeOfVideoUrl(targets[0])) {
    handleDirect(targets)
    return
  }
  const target = targets[0]
  loading.value = true
  try {
    const preview = await previewVideo(target)
    // 一页里出现多个不同视频，说明是列表页：优先展示目录而不是随手播一个
    if (looksLikeList(preview)) {
      const data = await fetchVideoToc(target).catch(() => null)
      if (data?.items?.length >= 2) {
        toc.value = data
        failedUrl.value = ''
        sites.value = await saveSite(SITES_KIND, { url: data.pageUrl || target, title: data.title })
        return
      }
    }
    video.value = preview
    failedUrl.value = ''
    sites.value = await saveSite(SITES_KIND, { url: preview.pageUrl || target, title: preview.title })
  } catch (err) {
    try {
      const data = await fetchVideoToc(target)
      if (data.items?.length >= 2) {
        toc.value = data
        failedUrl.value = ''
        sites.value = await saveSite(SITES_KIND, { url: data.pageUrl || target, title: data.title })
        return
      }
    } catch (tocErr) {
      // 列表解析也失败时，保留单页解析的报错
    }
    failedUrl.value = target
    error.value = describeError(err)
  } finally {
    loading.value = false
  }
}

/** 浏览器打开解析失败的页面：站点屏蔽服务端时，用浏览器能确认是否真的可访问 */
function openFailedPage() {
  if (failedUrl.value) {
    window.open(failedUrl.value, '_blank', 'noreferrer')
  }
}

/** 复制失败的页面地址，方便换设备 / 换网络继续排查 */
async function copyFailedPage() {
  if (!failedUrl.value) {
    return
  }
  try {
    await navigator.clipboard.writeText(failedUrl.value)
    copiedPage.value = failedUrl.value
    setTimeout(() => {
      if (copiedPage.value === failedUrl.value) {
        copiedPage.value = ''
      }
    }, 1500)
  } catch (err) {
    error.value = '复制失败，请手动选中地址复制'
  }
}

/** 判断解析结果是不是一页里的多个不同视频（列表页） */
function looksLikeList(preview) {
  const names = new Set(
    (preview.sources || []).map((source) => {
      const path = (source.url || '').split('?')[0]
      return path.substring(path.lastIndexOf('/') + 1)
    }),
  )
  return names.size >= 3
}

function useSite(site) {
  url.value = site.url
  handleParse()
}

function openTocItem(item) {
  url.value = item.url
  handleParse(true)
}

/** 从目录进入详情后返回目录 */
function backToToc() {
  video.value = null
  playError.value = ''
}

/** 拆分输入：支持一行一个，也支持空格 / 逗号分隔 */
function splitAddresses(text) {
  return (text || '')
    .split(/[\s,，]+/)
    .map((item) => item.trim())
    .filter(Boolean)
}

/** 识别视频直链格式，网页地址返回空 */
function typeOfVideoUrl(link) {
  const path = (link || '').split('?')[0].toLowerCase()
  const match = /\.([a-z0-9]+)$/.exec(path)
  const ext = match ? match[1] : ''
  if (ext === 'm3u8') {
    return 'm3u8'
  }
  if (['mp4', 'm4v', 'mov', 'webm', 'mkv', 'flv', 'ts', 'avi'].includes(ext)) {
    return ext === 'm4v' || ext === 'mov' ? 'mp4' : ext
  }
  return ''
}

/** 视频直链：直接播放，不走页面解析 */
function handleDirect(links) {
  error.value = ''
  playError.value = ''
  failedUrl.value = ''
  releaseLocalVideo()
  toc.value = null
  video.value = null
  selectedIndex.value = 0
  const sources = []
  let ignored = 0
  for (const link of links) {
    const type = /^https?:\/\//i.test(link) ? typeOfVideoUrl(link) : ''
    if (!type) {
      ignored++
      continue
    }
    sources.push({ url: link, type, downloadable: type !== 'm3u8' })
  }
  if (!sources.length) {
    error.value = '这些地址不是视频直链。网页地址请直接粘贴页面地址，支持 mp4 / m3u8 等直链'
    return
  }
  video.value = {
    title: '视频直链',
    pageUrl: '',
    sources,
    embeds: [],
    warnings: ignored ? [`已忽略 ${ignored} 个非视频地址`] : [],
  }
}

/** 关闭当前解析结果，保留输入地址 */
function clearVideoResult() {
  video.value = null
  toc.value = null
  playError.value = ''
  selectedIndex.value = 0
  error.value = ''
  failedUrl.value = ''
}

function onPlayError() {
  playError.value = '播放失败：该地址可能需要登录、防盗链或编码不受支持，可复制地址用本地播放器打开'
}

function coverOf(item) {
  return item.cover ? mediaProxyUrl(item.cover, { referer: toc.value?.pageUrl }) : ''
}

async function removeSiteItem(siteUrl) {
  sites.value = await removeSite(SITES_KIND, siteUrl)
}

async function clearAllSites() {
  sites.value = await clearSites(SITES_KIND)
}

function selectSource(index) {
  selectedIndex.value = index
  playError.value = ''
}

async function copySource() {
  if (!selected.value) {
    return
  }
  try {
    await navigator.clipboard.writeText(selected.value.url)
    copiedUrl.value = selected.value.url
    setTimeout(() => {
      if (copiedUrl.value === selected.value?.url) {
        copiedUrl.value = ''
      }
    }, 1500)
  } catch (err) {
    error.value = '复制失败，请手动选择地址复制'
  }
}

async function downloadSelected() {
  if (!selected.value?.downloadable) {
    return
  }
  try {
    // 先入库再下载：页面「已下载视频」可见，也能离线回看
    const item = await saveToLibrary(selected.value.url, {
      referer: video.value?.pageUrl,
      kind: 'video',
    })
    await saveLibraryFile('video', item.name)
    await loadLibrary()
  } catch (err) {
    try {
      await saveFileToDisk(
        mediaProxyUrl(selected.value.url, { referer: video.value?.pageUrl, download: true }),
        urlFileName(selected.value.url),
      )
    } catch (saveErr) {
      error.value = describeError(saveErr)
    }
  }
}

/** 下载媒体库里的文件：经浏览器直接写盘，避免被迅雷等下载器接管 */
async function saveLibraryFile(kind, name) {
  await saveFileToDisk(libraryFileUrl(kind, name), name)
}

function urlFileName(link) {
  const path = (link || '').split('?')[0]
  return path.substring(path.lastIndexOf('/') + 1) || 'video.mp4'
}

async function loadLibrary() {
  libraryLoading.value = true
  try {
    library.value = await listLibrary('video')
  } catch (err) {
    // 媒体库读取失败不阻塞主流程
  } finally {
    libraryLoading.value = false
  }
}

function playLibraryItem(item) {
  localError.value = ''
  uploadMessage.value = ''
  localVideo.value = {
    url: libraryFileUrl('video', item.name),
    name: item.name,
    size: item.size,
  }
}

async function removeLibraryItem(item) {
  try {
    await deleteLibraryItem('video', item.name)
    if (localVideo.value?.url === libraryFileUrl('video', item.name)) {
      releaseLocalVideo()
    }
    await loadLibrary()
  } catch (err) {
    error.value = describeError(err)
  }
}

async function downloadLibraryItem(item) {
  try {
    await saveLibraryFile('video', item.name)
  } catch (err) {
    error.value = describeError(err)
  }
}

function describeError(err) {
  if (!err?.message) {
    return '请求失败，请稍后重试'
  }
  if (err.message.includes('Failed to fetch')) {
    return '无法连接媒体服务（novel-service 8089），请确认服务已启动'
  }
  return err.message
}
</script>

<template>
  <div class="space-y-5">
    <section
      class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
    >
      <div class="flex items-center gap-2.5">
        <span
          class="grid h-9 w-9 place-items-center rounded-xl bg-sky-500/10 text-sky-500 ring-1 ring-sky-500/20"
        >
          <Film :size="17" />
        </span>
        <div>
          <p class="text-sm font-semibold">在线预览视频</p>
          <p class="mt-0.5 text-xs text-slate-400">
            一个输入框自动识别：视频播放页、列表页、mp4 / m3u8 直链
          </p>
        </div>
      </div>

      <div class="mt-4 flex flex-col gap-2 sm:flex-row">
        <textarea
          v-model="url"
          rows="2"
          placeholder="粘贴视频播放页地址，或一行一个粘贴视频直链（如 https://cdn.site.com/a.mp4）"
          class="w-full resize-y rounded-xl border border-slate-200 bg-white px-3.5 py-2.5 text-sm leading-6 outline-none transition-colors placeholder:text-slate-400 focus:border-sky-400 dark:border-white/10 dark:bg-slate-950/60 dark:focus:border-sky-400/60"
          @keydown.ctrl.enter="handleParse()"
        ></textarea>
        <div class="flex shrink-0 gap-2">
          <button
            type="button"
            class="inline-flex flex-1 items-center justify-center gap-1.5 rounded-xl bg-slate-900 px-4 py-2.5 text-sm font-medium text-white transition-colors hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
            :disabled="loading"
            @click="handleParse()"
          >
            <Loader2 v-if="loading" :size="15" class="animate-spin" />
            <PlayCircle v-else :size="15" />
            {{ loading ? '解析中' : '解析' }}
          </button>
        </div>
      </div>
      <p class="mt-2 text-[11px] text-slate-400">
        支持 mp4 / m3u8 等直链；网页解析失败时可直接粘贴视频直链，Ctrl+Enter 也可解析
      </p>

      <!-- 网址搜索：用站点自己的搜索地址生成结果页，再按视频页解析 -->
      <div class="mt-3 rounded-xl border border-slate-200/80 bg-slate-50/60 p-3 dark:border-white/10 dark:bg-white/5">
        <div class="flex flex-col gap-2 sm:flex-row">
          <input
            v-model="searchTemplate"
            type="text"
            placeholder="搜索地址模板：https://site.com/search?q={keyword}"
            class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-sky-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
          />
          <input
            v-model="searchKeyword"
            type="text"
            placeholder="关键词"
            class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-sky-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100 sm:w-40"
            @keydown.enter="handleSearch"
          />
          <button
            type="button"
            class="inline-flex shrink-0 items-center justify-center gap-1.5 rounded-lg bg-slate-900 px-4 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
            :disabled="loading"
            @click="handleSearch"
          >
            <Loader2 v-if="loading" :size="13" class="animate-spin" />
            <Globe v-else :size="13" />
            搜索
          </button>
        </div>
        <p class="mt-1.5 text-[11px] text-slate-400">
          把站点搜索框地址粘进来，把关键词替换成 {keyword}，搜索后自动解析结果页
        </p>
      </div>

      <div v-if="sites.length" class="mt-3">
        <div class="flex items-center justify-between">
          <p class="flex items-center gap-1 text-[11px] font-medium text-slate-400">
            <Bookmark :size="12" class="text-sky-500" />
            常用站点（点击直接复用）
          </p>
          <button
            type="button"
            class="inline-flex items-center gap-0.5 text-[11px] text-slate-400 transition-colors hover:text-rose-500"
            @click="clearAllSites"
          >
            <Trash2 :size="11" />
            清空
          </button>
        </div>
        <div class="mt-2 flex flex-wrap gap-1.5">
          <div
            v-for="site in sites"
            :key="site.url"
            class="inline-flex items-center overflow-hidden rounded-lg border border-slate-200 bg-white text-xs dark:border-white/10 dark:bg-slate-950/60"
          >
            <button
              type="button"
              class="inline-flex min-w-0 items-center gap-1.5 px-2.5 py-1.5 text-slate-600 transition-colors hover:text-sky-600 dark:text-slate-300"
              :title="site.url"
              @click="useSite(site)"
            >
              <Globe :size="12" class="shrink-0 text-slate-400" />
              <span class="max-w-[9rem] truncate">{{ site.title || site.host }}</span>
              <span v-if="site.title" class="shrink-0 text-[10px] text-slate-400">{{ site.host }}</span>
            </button>
            <button
              type="button"
              class="grid h-full place-items-center border-l border-slate-200/70 px-1.5 py-1.5 text-slate-300 transition-colors hover:bg-rose-50 hover:text-rose-500 dark:border-white/10 dark:hover:bg-rose-400/10"
              title="移除"
              @click="removeSiteItem(site.url)"
            >
              <X :size="11" />
            </button>
          </div>
        </div>
      </div>

      <p v-if="error" class="mt-3 flex items-start gap-1.5 text-xs text-rose-500">
        <AlertCircle :size="14" class="mt-0.5 shrink-0" />
        {{ error }}
      </p>

      <!-- 解析失败时的补救操作：这类站点常屏蔽服务端访问，引导用浏览器拿直链 -->
      <div
        v-if="failedUrl && error"
        class="mt-2 rounded-xl border border-amber-200/70 bg-amber-50/70 p-3 text-[11px] leading-5 text-amber-700 dark:border-amber-400/20 dark:bg-amber-400/10 dark:text-amber-300"
      >
        <p class="font-medium">还可以这样继续解析：</p>
        <ol class="mt-1 list-decimal space-y-0.5 pl-4">
          <li>点「浏览器打开」确认页面本身能否正常播放；</li>
          <li>能播放时，在播放器上右键选择「复制视频地址」（或复制 m3u8 地址）；</li>
          <li>把直链粘回上面的输入框再点解析，一行一个可批量播放 / 下载。</li>
        </ol>
        <div class="mt-2 flex flex-wrap gap-2">
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-amber-300/70 bg-white px-2.5 py-1.5 text-[11px] font-medium text-amber-700 transition-colors hover:bg-amber-50 dark:border-amber-400/30 dark:bg-transparent dark:text-amber-300"
            @click="openFailedPage"
          >
            <ExternalLink :size="12" />
            浏览器打开
          </button>
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-amber-300/70 bg-white px-2.5 py-1.5 text-[11px] font-medium text-amber-700 transition-colors hover:bg-amber-50 dark:border-amber-400/30 dark:bg-transparent dark:text-amber-300"
            @click="copyFailedPage"
          >
            <Check v-if="copiedPage && copiedPage === failedUrl" :size="12" />
            <Copy v-else :size="12" />
            {{ copiedPage && copiedPage === failedUrl ? '已复制' : '复制页面地址' }}
          </button>
        </div>
      </div>

      <!-- 本地视频：选择 / 拖拽 / 粘贴 -->
      <div
        class="mt-3 cursor-pointer rounded-xl border border-dashed px-4 py-4 text-center transition-colors"
        :class="videoDrag
          ? 'border-sky-400 bg-sky-50/70 dark:border-sky-400/60 dark:bg-sky-500/10'
          : 'border-slate-300/80 bg-slate-50/60 hover:border-sky-300 dark:border-white/15 dark:bg-white/5 dark:hover:border-sky-400/40'"
        @dragover.prevent="videoDrag = true"
        @dragleave="videoDrag = false"
        @drop.prevent="onDropVideo"
        @click="videoInput?.click()"
      >
        <p class="flex items-center justify-center gap-1.5 text-xs font-medium text-slate-500 dark:text-slate-300">
          <Film :size="14" class="text-sky-500" />
          本地视频：点击选择文件，或拖拽到这里，或直接 Ctrl+V 粘贴
        </p>
        <p class="mt-1 text-[11px] text-slate-400">支持 mp4 / webm / mkv 等，选中后可直接播放，也可上传到媒体库</p>
        <input
          ref="videoInput"
          type="file"
          accept="video/*"
          class="hidden"
          @change="onPickVideo"
        />
      </div>
      <p v-if="localError" class="mt-2 text-xs text-rose-500">{{ localError }}</p>
    </section>

    <!-- 本地视频播放 -->
    <section
      v-if="localVideo"
      class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
    >
      <div class="flex flex-wrap items-start justify-between gap-3">
        <div class="min-w-0">
          <p class="truncate text-sm font-semibold">{{ localVideo.name }}</p>
          <p class="mt-0.5 text-xs text-slate-400">
            本地文件 · {{ (localVideo.size / 1024 / 1024).toFixed(1) }} MB
          </p>
        </div>
        <div class="flex shrink-0 items-center gap-2">
          <button
            v-if="localVideo.file"
            type="button"
            class="inline-flex items-center gap-1 rounded-lg border border-sky-200 bg-sky-50 px-2.5 py-1.5 text-[11px] font-medium text-sky-600 transition-colors hover:border-sky-300 hover:bg-sky-100 disabled:cursor-not-allowed disabled:opacity-60 dark:border-sky-400/30 dark:bg-sky-400/10 dark:text-sky-300"
            :disabled="uploading"
            @click="uploadLocalVideo"
          >
            <Loader2 v-if="uploading" :size="12" class="animate-spin" />
            <Upload v-else :size="12" />
            {{ uploading ? '上传中' : '上传到媒体库' }}
          </button>
          <button
            type="button"
            class="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2.5 py-1.5 text-[11px] text-slate-500 transition-colors hover:border-rose-300 hover:text-rose-500 dark:border-white/10"
            @click="releaseLocalVideo"
          >
            <X :size="12" />
            关闭
          </button>
        </div>
      </div>
      <p v-if="uploadMessage" class="mt-2 text-xs text-emerald-500">{{ uploadMessage }}</p>
      <p v-if="localError" class="mt-2 text-xs text-rose-500">{{ localError }}</p>
      <div class="mt-3 overflow-hidden rounded-xl bg-black">
        <video
          :key="localVideo.url"
          :src="localVideo.url"
          controls
          playsinline
          class="max-h-[70vh] w-full"
          @error="onPlayError"
        ></video>
      </div>
      <p v-if="playError" class="mt-2 text-xs text-amber-500">{{ playError }}</p>
    </section>

    <!-- 已下载视频 -->
    <section
      v-if="library.length || libraryLoading"
      class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
    >
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div class="flex items-center gap-2">
          <span class="grid h-8 w-8 place-items-center rounded-xl bg-emerald-500/10 text-emerald-500 ring-1 ring-emerald-500/20">
            <Download :size="15" />
          </span>
          <div>
            <p class="text-sm font-semibold">已下载视频</p>
            <p class="mt-0.5 text-[11px] text-slate-400">保存后可在页面直接播放，无需再次解析站点</p>
          </div>
        </div>
        <div class="flex items-center gap-2">
          <span v-if="libraryLoading" class="text-[11px] text-slate-400">
            <Loader2 :size="12" class="mr-1 inline animate-spin" />加载中
          </span>
          <span class="rounded-full bg-slate-100 px-2 py-0.5 text-[11px] text-slate-500 dark:bg-white/10 dark:text-slate-300">
            {{ library.length }} 个
          </span>
          <button
            type="button"
            class="rounded-lg border border-slate-200 px-2 py-1 text-[11px] text-slate-500 transition-colors hover:border-slate-300 dark:border-white/10"
            @click="loadLibrary"
          >
            刷新
          </button>
        </div>
      </div>

      <ul class="mt-3 space-y-2">
        <li
          v-for="item in library"
          :key="item.name"
          class="flex flex-wrap items-center gap-2 rounded-xl border border-slate-200/70 bg-slate-50/60 px-3 py-2 dark:border-white/10 dark:bg-white/5"
        >
          <Film :size="14" class="shrink-0 text-sky-500" />
          <span class="min-w-0 flex-1 truncate text-xs text-slate-600 dark:text-slate-200">{{ item.name }}</span>
          <span class="text-[11px] text-slate-400">{{ (item.size / 1024 / 1024).toFixed(1) }} MB</span>
          <button
            type="button"
            class="rounded-lg border border-slate-200 px-2 py-1 text-[11px] text-slate-600 transition-colors hover:border-sky-300 hover:text-sky-600 dark:border-white/10"
            @click="playLibraryItem(item)"
          >
            播放
          </button>
          <button
            type="button"
            class="rounded-lg border border-slate-200 px-2 py-1 text-[11px] text-slate-600 transition-colors hover:border-emerald-300 hover:text-emerald-600 dark:border-white/10"
            @click="downloadLibraryItem(item)"
          >
            下载
          </button>
          <button
            type="button"
            class="rounded-lg border border-slate-200 px-2 py-1 text-[11px] text-slate-600 transition-colors hover:border-rose-300 hover:text-rose-500 dark:border-white/10"
            @click="removeLibraryItem(item)"
          >
            删除
          </button>
        </li>
      </ul>
    </section>

    <!-- 目录解析结果 -->
    <section
      v-if="toc"
      class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
    >
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div class="min-w-0">
          <p class="truncate text-sm font-semibold">目录 · {{ toc.title || '未命名' }}</p>
          <p class="mt-1 text-xs text-slate-400">
            共 {{ toc.itemCount || toc.items.length }} 项，点击任一项即可预览，解析出直链后可下载
          </p>
        </div>
        <button
          type="button"
          class="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2.5 py-1.5 text-xs text-slate-500 transition-colors hover:bg-slate-50 dark:border-white/10 dark:text-slate-400 dark:hover:bg-white/5"
          @click="clearVideoResult"
        >
          <X :size="12" />
          收起
        </button>
      </div>

      <div class="mt-3 grid max-h-[26rem] gap-2 overflow-y-auto sm:grid-cols-2 lg:grid-cols-3">
        <button
          v-for="item in toc.items"
          :key="item.url"
          type="button"
          class="flex items-center gap-2.5 rounded-xl border border-slate-200/70 bg-white p-2 text-left transition-colors hover:border-sky-300 hover:bg-sky-50/40 dark:border-white/10 dark:bg-slate-950/40 dark:hover:border-sky-400/30 dark:hover:bg-sky-400/5"
          :title="item.title"
          @click="openTocItem(item)"
        >
          <span
            class="grid h-14 w-14 shrink-0 place-items-center overflow-hidden rounded-lg bg-slate-100 text-slate-300 dark:bg-white/5 dark:text-slate-600"
          >
            <img
              v-if="item.cover"
              :src="coverOf(item)"
              :alt="item.title"
              class="h-full w-full object-cover"
              loading="lazy"
              @error="item.cover = ''"
            />
            <Film v-else :size="18" />
          </span>
          <span class="line-clamp-2 flex-1 text-xs leading-5 text-slate-600 dark:text-slate-300">
            {{ item.title }}
          </span>
          <PlayCircle :size="14" class="shrink-0 text-sky-500" />
        </button>
      </div>
    </section>

    <section v-if="video" class="space-y-4">
      <div
        class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
      >
        <div class="flex flex-wrap items-start justify-between gap-3">
          <div class="min-w-0">
            <button
              v-if="toc"
              type="button"
              class="mb-2 inline-flex items-center gap-1 text-xs text-slate-400 transition-colors hover:text-sky-500"
              @click="backToToc"
            >
              <ChevronLeft :size="13" />
              返回目录
            </button>
            <p class="truncate text-sm font-semibold">{{ video.title || '未命名视频' }}</p>
            <p class="mt-1 text-xs text-slate-400">
              {{ video.sources?.length || 0 }} 个可用地址
              <span v-if="selected">· 当前 {{ selected.type }}</span>
            </p>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs font-medium text-slate-600 transition-colors hover:border-slate-300 hover:bg-slate-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
              @click="copySource"
            >
              <Check v-if="copiedUrl && copiedUrl === selected?.url" :size="14" class="text-emerald-500" />
              <Copy v-else :size="14" />
              {{ copiedUrl && copiedUrl === selected?.url ? '已复制' : '复制地址' }}
            </button>
            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-lg bg-sky-600 px-3 py-2 text-xs font-medium text-white transition-colors hover:bg-sky-500 disabled:cursor-not-allowed disabled:opacity-50"
              :disabled="!selected?.downloadable"
              :title="selected?.downloadable ? '通过服务端转发下载' : 'm3u8 分片暂不支持直接下载'"
              @click="downloadSelected"
            >
              <Download :size="14" />
              下载视频
            </button>
            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs text-slate-500 transition-colors hover:border-rose-300 hover:text-rose-500 dark:border-white/10 dark:text-slate-400"
              @click="clearVideoResult"
            >
              <X :size="14" />
              取消
            </button>
          </div>
        </div>

        <!-- 播放器 -->
        <div v-if="selected?.downloadable" class="mt-4 overflow-hidden rounded-xl bg-black">
          <video
            :key="playUrl"
            :src="playUrl"
            :poster="posterUrl || undefined"
            controls
            playsinline
            class="max-h-[70vh] w-full"
            @error="onPlayError"
          ></video>
        </div>
        <p v-if="playError" class="mt-2 text-xs text-amber-500">{{ playError }}</p>
        <div
          v-else-if="!selected?.downloadable && selected"
          class="mt-4 rounded-xl border border-amber-200/70 bg-amber-50 px-4 py-3 text-xs text-amber-600 dark:border-amber-400/20 dark:bg-amber-400/10 dark:text-amber-300"
        >
          该地址为 {{ selected.type }} 流媒体，浏览器无法直接播放或下载，可复制地址用支持该格式的播放器观看。
        </div>

        <!-- 地址列表 -->
        <div v-if="video.sources?.length" class="mt-4 space-y-2">
          <button
            v-for="(source, index) in video.sources"
            :key="source.url"
            type="button"
            class="flex w-full items-center justify-between gap-3 rounded-xl border px-3.5 py-2.5 text-left text-xs transition-colors"
            :class="
              index === selectedIndex
                ? 'border-sky-300 bg-sky-50 text-sky-700 dark:border-sky-400/30 dark:bg-sky-400/10 dark:text-sky-300'
                : 'border-slate-200 text-slate-600 hover:border-slate-300 hover:bg-slate-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5'
            "
            @click="selectSource(index)"
          >
            <span class="flex min-w-0 items-center gap-2">
              <span class="rounded-md bg-slate-100 px-1.5 py-0.5 text-[10px] font-semibold uppercase dark:bg-white/10">
                {{ source.type }}
              </span>
              <span class="truncate">{{ source.url }}</span>
            </span>
            <span class="shrink-0 text-[10px]" :class="source.downloadable ? 'text-emerald-500' : 'text-slate-400'">
              {{ source.downloadable ? '可播放 / 下载' : '仅地址' }}
            </span>
          </button>
        </div>

        <!-- 嵌入播放器 -->
        <div v-if="video.embeds?.length" class="mt-4">
          <p class="text-xs font-medium text-slate-500 dark:text-slate-400">页面内嵌播放器</p>
          <div class="mt-2 flex flex-wrap gap-2">
            <a
              v-for="embed in video.embeds"
              :key="embed"
              :href="embed"
              target="_blank"
              rel="noreferrer"
              class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs text-slate-600 transition-colors hover:border-slate-300 hover:bg-slate-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
            >
              <ExternalLink :size="13" />
              打开嵌入播放器
            </a>
          </div>
        </div>

        <div v-if="video.warnings?.length" class="mt-4 space-y-1">
          <p v-for="warning in video.warnings" :key="warning" class="text-xs text-amber-500">
            · {{ warning }}
          </p>
        </div>
      </div>
    </section>
  </div>
</template>
