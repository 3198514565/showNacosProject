<script setup>
import { computed, nextTick, onMounted, onUnmounted, reactive, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import {
  AlertCircle,
  ArrowLeft,
  BookOpen,
  BookPlus,
  CheckCircle2,
  ChevronDown,
  Download,
  Globe,
  Loader2,
  RefreshCw,
  RotateCcw,
  Search,
  Sparkles,
  Trash2,
  Upload,
  X,
} from 'lucide-vue-next'
import {
  deleteNovel,
  fetchCategoryBooks,
  fetchImportTask,
  fetchNovels,
  fetchSiteCategories,
  novelDownloadUrl,
  previewNovelImport,
  searchNovels,
  startNovelImport,
  uploadNovelTxt,
} from '../api/novels'

const props = defineProps({
  /* 嵌入娱乐中心时只展示找书 / 导入模块，不重复渲染页面标题与书架 */
  embedded: { type: Boolean, default: false },
})

const novels = ref([])
const loading = ref(false)
const loadError = ref('')
const keyword = ref('')
const router = useRouter()

/* 书架分页：每页 6 本 */
const PAGE_SIZE = 6
const shelfPage = ref(1)
const shelfPageCount = computed(() => Math.max(1, Math.ceil(novels.value.length / PAGE_SIZE)))
const safeShelfPage = computed(() => Math.min(shelfPage.value, shelfPageCount.value))
const pagedNovels = computed(() => {
  const start = (safeShelfPage.value - 1) * PAGE_SIZE
  return novels.value.slice(start, start + PAGE_SIZE)
})

function goShelfPage(page) {
  shelfPage.value = Math.min(Math.max(1, page), shelfPageCount.value)
}

function searchShelf() {
  shelfPage.value = 1
  loadNovels()
}

const form = reactive({
  url: '',
  tocSelector: '',
  contentSelector: '',
  maxChapters: '',
})
const showAdvanced = ref(false)
const showImport = ref(true)
const preview = ref(null)
const previewing = ref(false)
const importing = ref(false)
const retryingId = ref(null)
const importError = ref('')
const tasks = ref([])
const toast = ref('')

const sitePresets = [
  { label: '新笔趣阁 biquge123.uk', value: 'https://www.biquge123.uk' },
  { label: '自定义站点', value: 'custom' },
]
const mode = ref('search')
const searchForm = reactive({
  keyword: '',
  site: sitePresets[0].value,
  customSite: '',
  template: '',
})
const showSearchAdvanced = ref(false)
const searching = ref(false)
const searchError = ref('')
const searchResult = ref(null)
const previewSection = ref(null)

const searchMode = ref('keyword')
const categories = ref([])
const categoriesLoading = ref(false)
const categoryError = ref('')
const selectedCategoryUrl = ref('')
const categoryBooks = ref([])
const categoryLoading = ref(false)
const categoryNextPage = ref('')
const categorySearched = ref(false)
const categorySite = ref('')

let pollTimer = null
let toastTimer = null

const runningCount = computed(() => tasks.value.filter((item) => item.status === 'RUNNING').length)
const shownItems = computed(() =>
  searchMode.value === 'category' ? categoryBooks.value : searchResult.value?.items || [],
)
const currentCategoryName = computed(
  () => categories.value.find((item) => item.url === selectedCategoryUrl.value)?.name || '',
)

onMounted(() => {
  loadNovels()
  window.addEventListener('paste', onNovelPaste)
})

onUnmounted(() => {
  stopPolling()
  if (toastTimer) clearTimeout(toastTimer)
  window.removeEventListener('paste', onNovelPaste)
})

async function loadNovels() {
  loading.value = true
  loadError.value = ''
  try {
    novels.value = await fetchNovels(keyword.value.trim())
  } catch (error) {
    loadError.value = describeError(error)
  } finally {
    loading.value = false
  }
}

/* 本地 TXT 上传：选择 / 拖拽 / 粘贴 */
const uploading = ref(false)
const uploadDrag = ref(false)
const uploadError = ref('')
const uploadMessage = ref('')
const novelInput = ref(null)

async function uploadFile(file) {
  if (!file) {
    return
  }
  if (!/\.txt$/i.test(file.name) && !file.type.startsWith('text/')) {
    uploadError.value = '只支持 TXT 文本文件'
    return
  }
  uploading.value = true
  uploadError.value = ''
  uploadMessage.value = ''
  try {
    const data = await uploadNovelTxt(file)
    uploadMessage.value = `已加入书架：${data.title}（${data.chapterCount} 章，${data.wordCount} 字）`
    await loadNovels()
  } catch (error) {
    uploadError.value = describeError(error)
  } finally {
    uploading.value = false
  }
}

function onNovelPick(event) {
  uploadFile(event.target.files?.[0])
  event.target.value = ''
}

function onNovelDrop(event) {
  uploadDrag.value = false
  uploadFile(event.dataTransfer?.files?.[0])
}

/** 粘贴整段小说文本时直接生成 TXT 上传；输入框内粘贴不受影响 */
function onNovelPaste(event) {
  const target = event.target
  if (target instanceof HTMLElement
    && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.isContentEditable)) {
    return
  }
  const file = Array.from(event.clipboardData?.files || []).find((item) => /\.txt$/i.test(item.name) || item.type.startsWith('text/'))
  if (file) {
    event.preventDefault()
    uploadFile(file)
    return
  }
  const text = event.clipboardData?.getData('text/plain') || ''
  if (text.trim().length > 300) {
    event.preventDefault()
    uploadFile(new File([text], '粘贴文本.txt', { type: 'text/plain' }))
  }
}

async function handleSearch() {
  searchError.value = ''
  searchResult.value = null
  if (!searchForm.keyword.trim()) {
    searchError.value = '请输入书名或作者关键词'
    return
  }
  const siteUrl = searchForm.site === 'custom' ? searchForm.customSite.trim() : searchForm.site
  if (!searchForm.template.trim() && !siteUrl) {
    searchError.value = '请填写站点地址，或填写搜索地址模板'
    return
  }
  searching.value = true
  try {
    searchResult.value = await searchNovels({
      keyword: searchForm.keyword.trim(),
      siteUrl: siteUrl || undefined,
      searchUrlTemplate: searchForm.template.trim() || undefined,
    })
  } catch (error) {
    searchError.value = describeError(error)
  } finally {
    searching.value = false
  }
}

async function importSearchItem(item) {
  form.url = item.sourceUrl
  await handlePreview()
}

function readOnline(item) {
  router.push({ name: 'novel-online', query: { url: item.sourceUrl, title: item.title || '' } })
}

function siteUrlOf() {
  return searchForm.site === 'custom' ? searchForm.customSite.trim() : searchForm.site
}

async function switchSearchMode(next) {
  searchMode.value = next
  if (next === 'category' && (categorySite.value !== siteUrlOf() || !categories.value.length)) {
    await loadCategories()
  }
}

async function loadCategories() {
  categoryError.value = ''
  const siteUrl = siteUrlOf()
  if (!siteUrl) {
    categoryError.value = '请先选择或填写站点地址'
    return
  }
  categoriesLoading.value = true
  try {
    const list = await fetchSiteCategories(siteUrl)
    categories.value = list
    categorySite.value = siteUrl
    if (!list.some((item) => item.url === selectedCategoryUrl.value)) {
      selectedCategoryUrl.value = list[0]?.url || ''
    }
  } catch (error) {
    categoryError.value = describeError(error)
    categories.value = []
  } finally {
    categoriesLoading.value = false
  }
}

function onSiteChange() {
  categories.value = []
  categorySite.value = ''
  selectedCategoryUrl.value = ''
  categoryBooks.value = []
  categoryNextPage.value = ''
  categorySearched.value = false
  categoryError.value = ''
  if (searchMode.value === 'category') {
    loadCategories()
  }
}

async function browseCategory(url) {
  const target = typeof url === 'string' && url ? url : selectedCategoryUrl.value
  if (!target) {
    categoryError.value = '请先选择分类'
    return
  }
  categoryError.value = ''
  categoryLoading.value = true
  categoryNextPage.value = ''
  try {
    const data = await fetchCategoryBooks(target)
    categoryBooks.value = data.items || []
    categoryNextPage.value = data.nextPageUrl || ''
    categorySearched.value = true
  } catch (error) {
    categoryError.value = describeError(error)
    categoryBooks.value = []
  } finally {
    categoryLoading.value = false
  }
}

async function loadMoreCategory() {
  if (!categoryNextPage.value || categoryLoading.value) return
  categoryLoading.value = true
  try {
    const data = await fetchCategoryBooks(categoryNextPage.value)
    categoryBooks.value = [...categoryBooks.value, ...(data.items || [])]
    categoryNextPage.value = data.nextPageUrl || ''
  } catch (error) {
    categoryError.value = describeError(error)
  } finally {
    categoryLoading.value = false
  }
}

async function handlePreview() {
  importError.value = ''
  preview.value = null
  if (!form.url.trim()) {
    importError.value = '请输入小说目录页或章节页地址'
    return
  }
  previewing.value = true
  try {
    preview.value = await previewNovelImport(buildPayload(false))
    await nextTick()
    previewSection.value?.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
  } catch (error) {
    importError.value = describeError(error)
  } finally {
    previewing.value = false
  }
}

async function handleImport() {
  if (!preview.value) return
  const payload = buildPayload(true)
  const title = preview.value.title || '未命名小说'
  try {
    await startTask(payload, title)
    preview.value = null
  } catch (error) {
    // 失败信息已写入 importError，保留预览便于重试
  }
}

/**
 * 提交导入任务；replaceTaskId 用于重试时原地替换失败的任务卡片。
 */
async function startTask(payload, fallbackTitle, options = {}) {
  const { replaceTaskId = null, isRetry = false } = options
  importError.value = ''
  importing.value = true
  try {
    const started = await startNovelImport(payload)
    const title = started.title || fallbackTitle || '未命名小说'
    const entry = { ...started, title, payload }
    if (replaceTaskId) {
      const index = tasks.value.findIndex((item) => item.taskId === replaceTaskId)
      if (index >= 0) {
        tasks.value.splice(index, 1, entry)
      } else {
        tasks.value.unshift(entry)
      }
    } else {
      tasks.value.unshift(entry)
      if (tasks.value.length > 6) {
        tasks.value = tasks.value.slice(0, 6)
      }
    }
    showToast(isRetry ? `已重新导入《${title}》` : `已开始导入《${title}》，可继续搜索其他书籍`)
    ensurePolling()
  } catch (error) {
    importError.value = describeError(error)
    throw error
  } finally {
    importing.value = false
  }
}

function retryTask(item) {
  if (!item?.payload) {
    showToast('缺少原始抓取参数，请重新解析该地址')
    return
  }
  startTask(item.payload, item.title, { replaceTaskId: item.taskId, isRetry: true }).catch(() => {})
}

async function retryNovel(novel) {
  if (!novel?.sourceUrl) {
    showToast('该书籍缺少来源地址，无法重新导入')
    return
  }
  retryingId.value = novel.id
  showImport.value = true
  try {
    await startTask({ url: novel.sourceUrl }, novel.title, { isRetry: true })
  } catch (error) {
    // 错误已写入 importError，这里保持卡片提示
  } finally {
    retryingId.value = null
  }
}

function buildPayload(usePreviewTitle) {
  const payload = { url: form.url.trim() }
  if (usePreviewTitle && preview.value?.title) {
    payload.title = preview.value.title
  }
  if (form.tocSelector.trim()) payload.tocSelector = form.tocSelector.trim()
  if (form.contentSelector.trim()) payload.contentSelector = form.contentSelector.trim()
  const max = Number(form.maxChapters)
  if (Number.isFinite(max) && max > 0) payload.maxChapters = Math.floor(max)
  return payload
}

function ensurePolling() {
  if (!pollTimer) {
    pollTimer = setInterval(pollTasks, 900)
  }
}

/**
 * 同时轮询所有进行中的导入任务，互不影响。
 */
async function pollTasks() {
  const pending = tasks.value.filter((item) => item.status === 'RUNNING')
  if (!pending.length) {
    stopPolling()
    return
  }
  const results = await Promise.all(
    pending.map(async (item) => {
      try {
        return { id: item.taskId, latest: await fetchImportTask(item.taskId) }
      } catch (error) {
        return { id: item.taskId, error }
      }
    }),
  )
  let finished = false
  for (const result of results) {
    const item = tasks.value.find((entry) => entry.taskId === result.id)
    if (!item) continue
    if (result.error) {
      item.status = 'FAILED'
      item.message = describeError(result.error)
      finished = true
      continue
    }
    Object.assign(item, result.latest)
    if (result.latest.status === 'SUCCESS') {
      finished = true
      showToast(`《${result.latest.title || item.title}》导入完成`)
    } else if (result.latest.status === 'FAILED') {
      finished = true
    }
  }
  if (finished) {
    shelfPage.value = 1
    await loadNovels()
  }
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function taskProgress(item) {
  if (!item?.total) return 0
  return Math.min(100, Math.round((item.finished / item.total) * 100))
}

function dismissTask(taskId) {
  tasks.value = tasks.value.filter((item) => item.taskId !== taskId)
  if (!tasks.value.some((item) => item.status === 'RUNNING')) {
    stopPolling()
  }
}

function resetImport() {
  preview.value = null
  importError.value = ''
  form.url = ''
  form.tocSelector = ''
  form.contentSelector = ''
  form.maxChapters = ''
}

async function removeNovel(novel) {
  if (!window.confirm(`确认删除《${novel.title}》及其全部章节？`)) return
  try {
    await deleteNovel(novel.id)
    novels.value = novels.value.filter((item) => item.id !== novel.id)
    showToast('已删除《' + novel.title + '》')
  } catch (error) {
    showToast(describeError(error))
  }
}

function showToast(message) {
  toast.value = message
  if (toastTimer) clearTimeout(toastTimer)
  toastTimer = setTimeout(() => {
    toast.value = ''
  }, 3200)
}

function describeError(error) {
  if (error?.name === 'TypeError') {
    return '接口请求失败，请确认 novel-service（端口 8089）已启动'
  }
  return error?.message || '请求失败，请稍后重试'
}

function formatWords(count) {
  const value = Number(count) || 0
  if (value >= 10000) return `${(value / 10000).toFixed(1)} 万字`
  return `${value} 字`
}

function formatDate(value) {
  if (!value) return ''
  return String(value).replace('T', ' ').slice(0, 10)
}
</script>

<template>
  <main :class="props.embedded ? '' : 'mx-auto max-w-6xl px-6 pb-20 pt-10'">
    <!-- 顶部标题 -->
    <div v-if="!props.embedded" class="animate-fade-up">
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
            class="inline-flex items-center gap-1.5 rounded-full border border-fuchsia-200/70 bg-fuchsia-50 px-2.5 py-1 text-[11px] font-medium text-fuchsia-600 dark:border-fuchsia-400/20 dark:bg-fuchsia-400/10 dark:text-fuchsia-300"
          >
            <BookOpen :size="12" />
            novel-service · 8089
          </span>
          <h1 class="mt-3 text-3xl font-semibold tracking-tight sm:text-4xl">小说阅读</h1>
          <p class="mt-2 max-w-2xl text-sm leading-6 text-slate-500 dark:text-slate-400">
            直接搜索目标站点找书，或粘贴小说目录页地址抓取章节；自动识别目录与正文，支持在线阅读、整本导出 TXT。
          </p>
        </div>

        <div class="flex items-center gap-2 text-xs text-slate-400">
          <Sparkles :size="14" class="text-fuchsia-500" />
          支持普通 HTML 小说站，正文乱码会自动按页面编码识别
        </div>
      </div>
    </div>

    <!-- 本地 TXT 上传 -->
    <section
      class="animate-fade-up rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
      :class="props.embedded ? 'mt-4' : 'mt-6'"
    >
      <div class="flex items-center gap-2.5">
        <span class="grid h-9 w-9 place-items-center rounded-xl bg-sky-500/10 text-sky-500 ring-1 ring-sky-500/20">
          <Upload :size="17" />
        </span>
        <div>
          <p class="text-sm font-semibold">上传 TXT 小说</p>
          <p class="mt-0.5 text-xs text-slate-400">点击选择、拖拽到这里，或直接 Ctrl+V 粘贴小说文本，自动按章节拆分</p>
        </div>
      </div>
      <div
        class="mt-3 cursor-pointer rounded-xl border border-dashed px-4 py-4 text-center transition-colors"
        :class="uploadDrag
          ? 'border-sky-400 bg-sky-50/70 dark:border-sky-400/60 dark:bg-sky-500/10'
          : 'border-slate-300/80 bg-slate-50/60 hover:border-sky-300 dark:border-white/15 dark:bg-white/5 dark:hover:border-sky-400/40'"
        @dragover.prevent="uploadDrag = true"
        @dragleave="uploadDrag = false"
        @drop.prevent="onNovelDrop"
        @click="novelInput?.click()"
      >
        <p class="flex items-center justify-center gap-1.5 text-xs text-slate-500 dark:text-slate-300">
          <Loader2 v-if="uploading" :size="13" class="animate-spin text-sky-500" />
          <Upload v-else :size="13" class="text-sky-500" />
          {{ uploading ? '正在导入…' : '选择 / 拖拽 / 粘贴 TXT 文件（同名文件会覆盖旧内容）' }}
        </p>
        <input
          ref="novelInput"
          type="file"
          accept=".txt,text/plain"
          class="hidden"
          @change="onNovelPick"
        />
      </div>
      <p v-if="uploadMessage" class="mt-2 text-xs text-emerald-500">{{ uploadMessage }}</p>
      <p v-if="uploadError" class="mt-2 text-xs text-rose-500">{{ uploadError }}</p>
    </section>

    <!-- 导入面板 -->
    <section
      class="animate-fade-up overflow-hidden rounded-2xl border border-slate-200/80 bg-white/80 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
      :class="props.embedded ? '' : 'mt-8'"
    >
      <button
        type="button"
        class="flex w-full items-center justify-between gap-3 px-6 py-4 text-left"
        @click="showImport = !showImport"
      >
        <span class="flex items-center gap-2.5">
          <span
            class="grid h-9 w-9 place-items-center rounded-xl bg-fuchsia-500/10 text-fuchsia-500 ring-1 ring-fuchsia-500/20"
          >
            <Globe :size="17" />
          </span>
          <span>
            <span class="block text-sm font-semibold">从网页导入小说</span>
            <span class="mt-0.5 block text-xs text-slate-400">
              先解析目录确认识别结果，再开始抓取，避免导错内容
            </span>
          </span>
        </span>
        <ChevronDown
          :size="18"
          class="shrink-0 text-slate-400 transition-transform"
          :class="{ 'rotate-180': !showImport }"
        />
      </button>

      <div v-show="showImport" class="border-t border-slate-200/70 px-6 py-5 dark:border-white/5">
        <!-- 导入来源切换 -->
        <div class="mb-4 flex flex-wrap items-center gap-2.5">
          <div class="inline-flex rounded-xl bg-slate-100 p-1 text-xs font-medium dark:bg-white/5">
            <button
              type="button"
              class="rounded-lg px-3 py-1.5 transition-colors"
              :class="
                mode === 'search'
                  ? 'bg-white text-slate-900 shadow-sm dark:bg-slate-800 dark:text-white'
                  : 'text-slate-500 hover:text-slate-800 dark:text-slate-400 dark:hover:text-white'
              "
              @click="mode = 'search'"
            >
              站内搜索
            </button>
            <button
              type="button"
              class="rounded-lg px-3 py-1.5 transition-colors"
              :class="
                mode === 'url'
                  ? 'bg-white text-slate-900 shadow-sm dark:bg-slate-800 dark:text-white'
                  : 'text-slate-500 hover:text-slate-800 dark:text-slate-400 dark:hover:text-white'
              "
              @click="mode = 'url'"
            >
              粘贴网址
            </button>
          </div>
          <span class="text-[11px] text-slate-400">
            {{ mode === 'search' ? '用目标站点自带搜索框找书，选中后解析导入' : '已知目录页地址时直接解析导入' }}
          </span>
        </div>

        <!-- 搜索模式 -->
        <div v-if="mode === 'search'">
          <div class="mb-3 flex flex-wrap items-center justify-between gap-2">
            <div class="inline-flex rounded-lg bg-slate-100 p-0.5 text-xs dark:bg-white/5">
              <button
                type="button"
                class="rounded-md px-2.5 py-1 transition-colors"
                :class="
                  searchMode === 'keyword'
                    ? 'bg-white text-slate-900 shadow-sm dark:bg-slate-800 dark:text-white'
                    : 'text-slate-500 hover:text-slate-800 dark:text-slate-400 dark:hover:text-white'
                "
                @click="switchSearchMode('keyword')"
              >
                书名搜索
              </button>
              <button
                type="button"
                class="rounded-md px-2.5 py-1 transition-colors"
                :class="
                  searchMode === 'category'
                    ? 'bg-white text-slate-900 shadow-sm dark:bg-slate-800 dark:text-white'
                    : 'text-slate-500 hover:text-slate-800 dark:text-slate-400 dark:hover:text-white'
                "
                @click="switchSearchMode('category')"
              >
                分类浏览
              </button>
            </div>
            <span class="text-[11px] text-slate-400">
              {{ searchMode === 'category' ? '浏览目标站点分类下的书籍' : '按书名或作者搜索' }}
            </span>
          </div>

          <!-- 书名搜索 -->
          <div v-if="searchMode === 'keyword'">
            <div class="flex flex-col gap-3 sm:flex-row">
              <div class="relative flex-1">
                <Search
                  :size="16"
                  class="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-slate-400"
                />
                <input
                  v-model="searchForm.keyword"
                  type="text"
                  placeholder="输入书名或作者，例如：少年"
                  class="w-full rounded-xl border border-slate-200 bg-white py-2.5 pl-9 pr-3 text-sm outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 focus:ring-2 focus:ring-fuchsia-500/20 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
                  @keyup.enter="handleSearch"
                />
              </div>
              <select
                v-model="searchForm.site"
                class="rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm outline-none focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100 sm:w-48"
                @change="onSiteChange"
              >
                <option v-for="preset in sitePresets" :key="preset.value" :value="preset.value">
                  {{ preset.label }}
                </option>
              </select>
              <button
                type="button"
                class="inline-flex shrink-0 items-center justify-center gap-2 rounded-xl bg-slate-900 px-5 py-2.5 text-sm font-medium text-white transition-colors hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
                :disabled="searching"
                @click="handleSearch"
              >
                <Loader2 v-if="searching" :size="16" class="animate-spin" />
                <Search v-else :size="16" />
                {{ searching ? '搜索中…' : '搜索小说' }}
              </button>
            </div>

            <input
              v-if="searchForm.site === 'custom' && !searchForm.template.trim()"
              v-model="searchForm.customSite"
              type="url"
              placeholder="https://example.com （站点首页，自动识别搜索框）"
              class="mt-3 w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
              @keyup.enter="handleSearch"
            />

            <button
              type="button"
              class="mt-3 inline-flex items-center gap-1 text-xs font-medium text-slate-500 transition-colors hover:text-slate-800 dark:text-slate-400 dark:hover:text-white"
              @click="showSearchAdvanced = !showSearchAdvanced"
            >
              <ChevronDown
                :size="14"
                class="transition-transform"
                :class="{ 'rotate-180': showSearchAdvanced }"
              />
              高级：自定义搜索地址模板
            </button>

            <div v-if="showSearchAdvanced" class="mt-3">
              <input
                v-model="searchForm.template"
                type="text"
                placeholder="https://site.com/search?keyword={keyword} （含 {keyword} 时优先使用）"
                class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-sm outline-none focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60"
              />
            </div>
          </div>

          <!-- 分类浏览 -->
          <div v-else>
            <div class="flex flex-col gap-3 sm:flex-row">
              <select
                v-model="searchForm.site"
                class="rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm outline-none focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100 sm:w-48"
                @change="onSiteChange"
              >
                <option v-for="preset in sitePresets" :key="preset.value" :value="preset.value">
                  {{ preset.label }}
                </option>
              </select>
              <div class="relative flex-1">
                <BookOpen
                  :size="16"
                  class="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-slate-400"
                />
                <select
                  v-model="selectedCategoryUrl"
                  class="w-full rounded-xl border border-slate-200 bg-white py-2.5 pl-9 pr-3 text-sm outline-none focus:border-fuchsia-400 disabled:opacity-60 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
                  :disabled="categoriesLoading || !categories.length"
                  @change="browseCategory()"
                >
                  <option value="" disabled>
                    {{ categoriesLoading ? '正在识别站点分类…' : '选择分类' }}
                  </option>
                  <option v-for="item in categories" :key="item.url" :value="item.url">
                    {{ item.name }}
                  </option>
                </select>
              </div>
              <button
                type="button"
                class="inline-flex shrink-0 items-center justify-center gap-2 rounded-xl bg-slate-900 px-5 py-2.5 text-sm font-medium text-white transition-colors hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
                :disabled="categoryLoading || categoriesLoading || !selectedCategoryUrl"
                @click="browseCategory()"
              >
                <Loader2 v-if="categoryLoading" :size="16" class="animate-spin" />
                <BookOpen v-else :size="16" />
                {{ categoryLoading ? '加载中…' : '浏览' }}
              </button>
            </div>

            <input
              v-if="searchForm.site === 'custom'"
              v-model="searchForm.customSite"
              type="url"
              placeholder="https://example.com （站点首页，自动识别分类）"
              class="mt-3 w-full rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
              @change="onSiteChange"
            />

            <div
              v-if="categoryError"
              class="mt-3 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2.5 text-xs text-rose-600 dark:border-rose-400/20 dark:bg-rose-400/10 dark:text-rose-300"
            >
              <AlertCircle :size="15" class="mt-0.5 shrink-0" />
              <span class="leading-5">{{ categoryError }}</span>
            </div>

            <p
              v-if="categorySearched && !categoryBooks.length && !categoryLoading"
              class="mt-3 text-xs text-slate-400"
            >
              该分类下未识别到书籍，可换一个分类或站点
            </p>
          </div>

          <div
            v-if="searchError"
            class="mt-4 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2.5 text-xs text-rose-600 dark:border-rose-400/20 dark:bg-rose-400/10 dark:text-rose-300"
          >
            <AlertCircle :size="15" class="mt-0.5 shrink-0" />
            <span class="leading-5">{{ searchError }}</span>
          </div>

          <!-- 搜索结果 / 分类结果 -->
          <div
            v-if="shownItems.length"
            class="mt-4 rounded-xl border border-slate-200/80 bg-slate-50/70 p-4 dark:border-white/10 dark:bg-white/5"
          >
            <div class="flex flex-wrap items-center justify-between gap-2">
              <p v-if="searchMode === 'category'" class="text-xs text-slate-500 dark:text-slate-400">
                分类「{{ currentCategoryName || '未命名' }}」共 {{ categoryBooks.length }} 本
              </p>
              <p v-else class="text-xs text-slate-500 dark:text-slate-400">
                在 {{ searchResult?.siteName || '目标站点' }} 找到 {{ searchResult?.total || 0 }} 条结果
                <span class="ml-1 text-slate-400">关键词「{{ searchResult?.keyword }}」</span>
              </p>
              <a
                v-if="searchMode !== 'category' && searchResult?.searchUrl"
                :href="searchResult.searchUrl"
                target="_blank"
                rel="noreferrer"
                class="text-[11px] text-fuchsia-500 hover:underline"
              >
                打开搜索页
              </a>
            </div>

            <ul class="mt-2 divide-y divide-slate-200/70 dark:divide-white/5">
              <li v-for="item in shownItems" :key="item.sourceUrl" class="flex gap-3 py-3">
                <img
                  v-if="item.coverUrl"
                  :src="item.coverUrl"
                  :alt="item.title"
                  referrerpolicy="no-referrer"
                  class="h-20 w-14 shrink-0 rounded-md object-cover ring-1 ring-slate-200 dark:ring-white/10"
                />
                <div
                  v-else
                  class="grid h-20 w-14 shrink-0 place-items-center rounded-md bg-gradient-to-br from-fuchsia-500 to-violet-500 text-sm font-semibold text-white"
                >
                  {{ (item.title || '书').slice(0, 1) }}
                </div>
                <div class="min-w-0 flex-1">
                  <p class="truncate text-sm font-medium" :title="item.title">{{ item.title }}</p>
                  <p class="mt-0.5 text-[11px] text-slate-400">{{ item.author || '佚名' }}</p>
                  <p
                    v-if="item.intro"
                    class="mt-1 line-clamp-2 text-[11px] leading-5 text-slate-500 dark:text-slate-400"
                  >
                    {{ item.intro }}
                  </p>
                </div>
                <div class="flex shrink-0 flex-col items-stretch gap-1.5 self-center">
                  <button
                    type="button"
                    class="inline-flex items-center justify-center gap-1 rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-medium text-white transition-colors hover:bg-slate-700 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
                    @click="readOnline(item)"
                  >
                    <BookOpen :size="14" />
                    在线阅读
                  </button>
                  <button
                    type="button"
                    class="inline-flex items-center justify-center gap-1 rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:border-fuchsia-300 hover:text-fuchsia-600 disabled:opacity-60 dark:border-white/10 dark:bg-slate-900/60 dark:text-slate-300"
                    :disabled="previewing || importing"
                    @click="importSearchItem(item)"
                  >
                    <BookPlus :size="14" />
                    导入
                  </button>
                </div>
              </li>
            </ul>

            <div v-if="searchMode === 'category' && categoryNextPage" class="mt-3 text-center">
              <button
                type="button"
                class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-4 py-2 text-xs font-medium text-slate-600 transition-colors hover:border-fuchsia-300 hover:text-fuchsia-600 disabled:opacity-60 dark:border-white/10 dark:bg-slate-900/60 dark:text-slate-300"
                :disabled="categoryLoading"
                @click="loadMoreCategory"
              >
                <Loader2 v-if="categoryLoading" :size="14" class="animate-spin" />
                {{ categoryLoading ? '加载中…' : '加载下一页' }}
              </button>
            </div>
          </div>
        </div>

        <!-- 网址模式 -->
        <div v-else>
          <div class="flex flex-col gap-3 sm:flex-row">
            <div class="relative flex-1">
              <Globe
                :size="16"
                class="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-slate-400"
              />
              <input
                v-model="form.url"
                type="url"
                placeholder="https://example.com/book/12345/ （小说目录页）"
                class="w-full rounded-xl border border-slate-200 bg-white py-2.5 pl-9 pr-3 text-sm outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 focus:ring-2 focus:ring-fuchsia-500/20 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
                @keyup.enter="handlePreview"
              />
            </div>
            <button
              type="button"
              class="inline-flex shrink-0 items-center justify-center gap-2 rounded-xl bg-slate-900 px-5 py-2.5 text-sm font-medium text-white transition-colors hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
              :disabled="previewing || importing"
              @click="handlePreview"
            >
              <Loader2 v-if="previewing" :size="16" class="animate-spin" />
              <Search v-else :size="16" />
              {{ previewing ? '解析中…' : '解析目录' }}
            </button>
          </div>
        </div>

        <button
          type="button"
          class="mt-3 inline-flex items-center gap-1 text-xs font-medium text-slate-500 transition-colors hover:text-slate-800 dark:text-slate-400 dark:hover:text-white"
          @click="showAdvanced = !showAdvanced"
        >
          <ChevronDown
            :size="14"
            class="transition-transform"
            :class="{ 'rotate-180': showAdvanced }"
          />
          高级选项：自定义目录 / 正文选择器、章节上限
        </button>

        <div v-if="showAdvanced" class="mt-3 grid gap-3 sm:grid-cols-3">
          <label class="block">
            <span class="mb-1 block text-xs text-slate-500 dark:text-slate-400">目录选择器</span>
            <input
              v-model="form.tocSelector"
              type="text"
              placeholder="#list a"
              class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-sm outline-none focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60"
            />
          </label>
          <label class="block">
            <span class="mb-1 block text-xs text-slate-500 dark:text-slate-400">正文选择器</span>
            <input
              v-model="form.contentSelector"
              type="text"
              placeholder="#content"
              class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-sm outline-none focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60"
            />
          </label>
          <label class="block">
            <span class="mb-1 block text-xs text-slate-500 dark:text-slate-400">最多导入章节数</span>
            <input
              v-model="form.maxChapters"
              type="number"
              min="1"
              placeholder="留空则不限制（上限 2000）"
              class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-sm outline-none focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60"
            />
          </label>
        </div>

        <div
          v-if="importError"
          class="mt-4 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2.5 text-xs text-rose-600 dark:border-rose-400/20 dark:bg-rose-400/10 dark:text-rose-300"
        >
          <AlertCircle :size="15" class="mt-0.5 shrink-0" />
          <span class="leading-5">{{ importError }}</span>
        </div>

        <!-- 解析结果 -->
        <div
          v-if="preview"
          ref="previewSection"
          class="mt-4 rounded-xl border border-slate-200/80 bg-slate-50/70 p-4 dark:border-white/10 dark:bg-white/5"
        >
          <div class="flex flex-wrap items-start justify-between gap-3">
            <div>
              <p class="text-sm font-semibold">
                {{ preview.title || '未识别书名' }}
                <span v-if="preview.author" class="ml-2 text-xs font-normal text-slate-400">
                  {{ preview.author }}
                </span>
              </p>
              <p class="mt-1 text-xs text-slate-500 dark:text-slate-400">
                识别到 {{ preview.chapterCount }} 个章节
                <span v-if="preview.singlePage" class="text-amber-600 dark:text-amber-400">
                  · 单页正文模式
                </span>
              </p>
            </div>
            <div class="flex items-center gap-2">
              <button
                type="button"
                class="rounded-lg border border-slate-200 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white dark:border-white/10 dark:text-slate-300"
                @click="resetImport"
              >
                取消
              </button>
              <button
                type="button"
                class="inline-flex items-center gap-1.5 rounded-lg bg-fuchsia-600 px-3.5 py-1.5 text-xs font-medium text-white transition-colors hover:bg-fuchsia-500 disabled:opacity-60"
                :disabled="importing"
                @click="handleImport"
              >
                <Loader2 v-if="importing" :size="14" class="animate-spin" />
                <Download v-else :size="14" />
                {{ importing ? '提交中…' : '开始导入' }}
              </button>
            </div>
          </div>

          <p v-if="preview.intro" class="mt-3 line-clamp-2 text-xs leading-5 text-slate-500 dark:text-slate-400">
            {{ preview.intro }}
          </p>

          <div v-if="preview.sampleTitles?.length" class="mt-3 flex flex-wrap gap-1.5">
            <span
              v-for="title in preview.sampleTitles"
              :key="title"
              class="max-w-[16rem] truncate rounded-md bg-white px-2 py-0.5 text-[11px] text-slate-500 ring-1 ring-slate-200/80 dark:bg-slate-900/60 dark:text-slate-400 dark:ring-white/10"
            >
              {{ title }}
            </span>
            <span v-if="preview.chapterCount > preview.sampleTitles.length" class="px-1 text-[11px] text-slate-400">
              等 {{ preview.chapterCount }} 章
            </span>
          </div>

          <ul v-if="preview.warnings?.length" class="mt-2 space-y-1">
            <li
              v-for="warning in preview.warnings"
              :key="warning"
              class="text-[11px] text-amber-600 dark:text-amber-400"
            >
              · {{ warning }}
            </li>
          </ul>
        </div>

        <!-- 导入任务（支持并行导入） -->
        <div v-if="tasks.length" class="mt-4 space-y-3">
          <div class="flex items-center justify-between px-1">
            <p class="text-xs font-medium text-slate-500 dark:text-slate-400">
              导入任务
              <span v-if="runningCount" class="ml-1 text-sky-500">{{ runningCount }} 个进行中</span>
            </p>
            <button
              type="button"
              class="text-[11px] text-slate-400 transition-colors hover:text-slate-600 dark:hover:text-slate-200"
              @click="tasks = tasks.filter((item) => item.status === 'RUNNING')"
            >
              清除已完成
            </button>
          </div>

          <div
            v-for="item in tasks"
            :key="item.taskId"
            class="rounded-xl border p-4 transition-colors"
            :class="
              item.status === 'SUCCESS'
                ? 'border-emerald-200 bg-emerald-50/70 dark:border-emerald-400/20 dark:bg-emerald-400/10'
                : item.status === 'FAILED'
                  ? 'border-rose-200 bg-rose-50/70 dark:border-rose-400/20 dark:bg-rose-400/10'
                  : 'border-sky-200 bg-sky-50/60 dark:border-sky-400/20 dark:bg-sky-400/10'
            "
          >
            <div class="flex flex-wrap items-center justify-between gap-2">
              <p class="flex min-w-0 items-center gap-2 text-sm font-medium">
                <Loader2 v-if="item.status === 'RUNNING'" :size="15" class="shrink-0 animate-spin text-sky-500" />
                <CheckCircle2 v-else-if="item.status === 'SUCCESS'" :size="15" class="shrink-0 text-emerald-500" />
                <AlertCircle v-else :size="15" class="shrink-0 text-rose-500" />
                <span class="truncate">{{ item.title || '导入中' }}</span>
              </p>
              <div class="flex items-center gap-2">
                <button
                  v-if="item.status === 'FAILED' || item.failed > 0"
                  type="button"
                  class="inline-flex items-center gap-1 rounded-lg border border-amber-300 bg-amber-50 px-2.5 py-1.5 text-xs font-medium text-amber-700 transition-colors hover:bg-amber-100 dark:border-amber-400/30 dark:bg-amber-400/10 dark:text-amber-300 dark:hover:bg-amber-400/20"
                  @click="retryTask(item)"
                >
                  <RotateCcw :size="13" />
                  重新导入
                </button>
                <RouterLink
                  v-if="item.status === 'SUCCESS' && item.novelId"
                  :to="`/novels/${item.novelId}`"
                  class="rounded-lg bg-emerald-600 px-3 py-1.5 text-xs font-medium text-white transition-colors hover:bg-emerald-500"
                >
                  立即阅读
                </RouterLink>
                <button
                  v-if="item.status !== 'RUNNING'"
                  type="button"
                  class="rounded-lg border border-slate-200 px-2.5 py-1.5 text-xs text-slate-500 transition-colors hover:bg-white dark:border-white/10 dark:text-slate-300"
                  title="移除任务"
                  @click="dismissTask(item.taskId)"
                >
                  <X :size="14" />
                </button>
              </div>
            </div>

            <div v-if="item.status === 'RUNNING'" class="mt-3">
              <div class="h-1.5 overflow-hidden rounded-full bg-white/80 dark:bg-slate-800">
                <div
                  class="h-full rounded-full bg-gradient-to-r from-sky-500 to-fuchsia-500 transition-all duration-500"
                  :style="{ width: `${taskProgress(item)}%` }"
                ></div>
              </div>
              <p class="mt-2 text-xs text-slate-500 dark:text-slate-400">
                {{ item.finished }} / {{ item.total }} 章 · 成功 {{ item.success }} · 失败 {{ item.failed }}
              </p>
            </div>

            <p v-else-if="item.message" class="mt-2 text-xs text-slate-600 dark:text-slate-300">
              {{ item.message }}
            </p>

            <div v-if="item.errors?.length" class="mt-2 space-y-1">
              <p
                v-for="error in item.errors"
                :key="error"
                class="text-[11px] leading-5 text-rose-600 dark:text-rose-300"
              >
                · {{ error }}
              </p>
            </div>
          </div>
        </div>
      </div>
    </section>

    <!-- 书架 -->
    <section class="mt-10">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div>
          <p class="text-[11px] font-semibold uppercase tracking-[0.2em] text-fuchsia-500">Library</p>
          <h2 class="mt-1 text-xl font-semibold tracking-tight">
            我的书架
            <span class="ml-1 text-sm font-normal text-slate-400">({{ novels.length }})</span>
          </h2>
        </div>

        <div class="flex items-center gap-2">
          <div class="relative">
            <Search
              :size="14"
              class="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-slate-400"
            />
            <input
              v-model="keyword"
              type="search"
              placeholder="搜索书名 / 作者"
              class="w-44 rounded-lg border border-slate-200 bg-white/70 py-1.5 pl-8 pr-3 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-white/5 sm:w-56"
              @keyup.enter="searchShelf"
            />
          </div>
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white/70 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-300 dark:hover:bg-white/10"
            :disabled="loading"
            @click="loadNovels"
          >
            <RefreshCw :size="13" :class="{ 'animate-spin': loading }" />
            刷新
          </button>
        </div>
      </div>

      <div
        v-if="loadError"
        class="mt-6 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-xs text-rose-600 dark:border-rose-400/20 dark:bg-rose-400/10 dark:text-rose-300"
      >
        <AlertCircle :size="15" class="mt-0.5 shrink-0" />
        <div class="flex-1 leading-5">
          {{ loadError }}
          <button type="button" class="ml-2 underline underline-offset-2" @click="loadNovels">重试</button>
        </div>
      </div>

      <div v-if="loading && !novels.length" class="mt-6 grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
        <div
          v-for="index in 3"
          :key="index"
          class="h-48 animate-pulse rounded-2xl border border-slate-200/70 bg-white/60 dark:border-white/10 dark:bg-slate-900/40"
        ></div>
      </div>

      <div
        v-else-if="!novels.length"
        class="mt-6 rounded-2xl border border-dashed border-slate-300/80 bg-white/50 px-6 py-14 text-center dark:border-white/10 dark:bg-white/5"
      >
        <BookOpen :size="30" class="mx-auto text-slate-300 dark:text-slate-600" />
        <p class="mt-3 text-sm font-medium text-slate-600 dark:text-slate-300">书架还是空的</p>
        <p class="mt-1 text-xs text-slate-400">
          在上方粘贴小说目录页地址，解析后即可导入；也可以先用本地测试站点体验。
        </p>
      </div>

      <div v-else>
        <div class="mt-6 grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
          <article
            v-for="novel in pagedNovels"
            :key="novel.id"
          class="group flex flex-col overflow-hidden rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur transition-all duration-300 hover:-translate-y-1 hover:border-fuchsia-200 hover:shadow-lg hover:shadow-fuchsia-500/5 dark:border-white/10 dark:bg-slate-900/60 dark:hover:border-fuchsia-400/30"
        >
          <div class="flex gap-3.5">
            <div
              class="grid h-16 w-12 shrink-0 place-items-center rounded-lg bg-gradient-to-br from-fuchsia-500 to-violet-500 text-lg font-semibold text-white shadow-inner"
            >
              {{ (novel.title || '书').slice(0, 1) }}
            </div>
            <div class="min-w-0 flex-1">
              <h3 class="truncate text-base font-semibold leading-6" :title="novel.title">
                {{ novel.title }}
              </h3>
              <p class="mt-0.5 truncate text-xs text-slate-400">{{ novel.author || '佚名' }}</p>
              <p class="mt-2 line-clamp-2 text-xs leading-5 text-slate-500 dark:text-slate-400">
                {{ novel.intro || '暂无简介' }}
              </p>
            </div>
          </div>

          <div class="mt-4 flex flex-wrap items-center gap-x-3 gap-y-1 text-[11px] text-slate-400">
            <span>{{ novel.chapterCount || 0 }} 章</span>
            <span>{{ formatWords(novel.wordCount) }}</span>
            <span v-if="novel.updateTime">更新 {{ formatDate(novel.updateTime) }}</span>
          </div>

          <div class="mt-auto flex items-center gap-2 pt-4">
            <RouterLink
              :to="`/novels/${novel.id}`"
              class="inline-flex flex-1 items-center justify-center gap-1.5 rounded-lg bg-slate-900 px-3 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-700 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
            >
              <BookOpen :size="14" />
              阅读
            </RouterLink>
            <a
              :href="novelDownloadUrl(novel.id)"
              class="inline-flex items-center justify-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs font-medium text-slate-600 transition-colors hover:border-slate-300 hover:bg-slate-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
              title="下载整本 TXT"
            >
              <Download :size="14" />
              TXT
            </a>
            <button
              v-if="!novel.chapterCount"
              type="button"
              class="inline-flex items-center justify-center gap-1.5 rounded-lg border border-amber-300 px-3 py-2 text-xs font-medium text-amber-600 transition-colors hover:bg-amber-50 disabled:opacity-60 dark:border-amber-400/30 dark:text-amber-300 dark:hover:bg-amber-400/10"
              title="重新抓取该书的全部章节"
              :disabled="retryingId === novel.id"
              @click="retryNovel(novel)"
            >
              <Loader2 v-if="retryingId === novel.id" :size="14" class="animate-spin" />
              <RotateCcw v-else :size="14" />
              重新导入
            </button>
            <button
              type="button"
              class="grid h-8 w-8 place-items-center rounded-lg text-slate-400 transition-colors hover:bg-rose-50 hover:text-rose-500 dark:hover:bg-rose-400/10"
              title="删除"
              @click="removeNovel(novel)"
            >
              <Trash2 :size="14" />
            </button>
          </div>
        </article>
        </div>

        <!-- 分页 -->
        <div v-if="shelfPageCount > 1" class="mt-6 flex flex-wrap items-center justify-center gap-1.5">
          <button
            type="button"
            class="rounded-lg border border-slate-200 bg-white/70 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white disabled:cursor-not-allowed disabled:opacity-40 dark:border-white/10 dark:bg-white/5 dark:text-slate-300 dark:hover:bg-white/10"
            :disabled="safeShelfPage <= 1"
            @click="goShelfPage(safeShelfPage - 1)"
          >
            上一页
          </button>
          <button
            v-for="page in shelfPageCount"
            :key="page"
            type="button"
            class="h-8 min-w-8 rounded-lg border px-2 text-xs font-medium transition-colors"
            :class="
              page === safeShelfPage
                ? 'border-fuchsia-400 bg-fuchsia-500 text-white'
                : 'border-slate-200 bg-white/70 text-slate-600 hover:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-300 dark:hover:bg-white/10'
            "
            @click="goShelfPage(page)"
          >
            {{ page }}
          </button>
          <button
            type="button"
            class="rounded-lg border border-slate-200 bg-white/70 px-3 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-white disabled:cursor-not-allowed disabled:opacity-40 dark:border-white/10 dark:bg-white/5 dark:text-slate-300 dark:hover:bg-white/10"
            :disabled="safeShelfPage >= shelfPageCount"
            @click="goShelfPage(safeShelfPage + 1)"
          >
            下一页
          </button>
        </div>
      </div>
    </section>

    <!-- 轻提示 -->
    <Transition
      enter-active-class="transition duration-200 ease-out"
      enter-from-class="translate-y-2 opacity-0"
      leave-active-class="transition duration-150 ease-in"
      leave-to-class="translate-y-2 opacity-0"
    >
      <div
        v-if="toast"
        class="fixed bottom-6 right-6 z-50 flex items-center gap-2 rounded-xl border border-slate-200 bg-white px-4 py-2.5 text-xs font-medium text-slate-700 shadow-xl dark:border-white/10 dark:bg-slate-800 dark:text-slate-200"
      >
        <CheckCircle2 :size="14" class="text-emerald-500" />
        {{ toast }}
        <button type="button" class="ml-1 text-slate-400 hover:text-slate-600" @click="toast = ''">
          <X :size="13" />
        </button>
      </div>
    </Transition>
  </main>
</template>
