<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import {
  AlertCircle,
  Bookmark,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  ChevronUp,
  Download,
  Globe,
  Images,
  Image as ImageIcon,
  KeyRound,
  Loader2,
  LogIn,
  Package,
  Play,
  RotateCcw,
  Search,
  ShieldCheck,
  Trash2,
  X,
} from 'lucide-vue-next'
import {
  deleteLibraryItem,
  deleteSiteSession,
  downloadGalleryZip,
  downloadGalleryZipUrls,
  fetchComicChapters,
  fetchGalleryToc,
  findAlternatives,
  libraryFileUrl,
  listLibrary,
  listSiteSessions,
  loginSite,
  mediaProxyUrl,
  previewGallery,
  previewGalleryUrls,
  saveFileToDisk,
  saveSiteSession,
  saveToLibrary,
  uploadToLibrary,
  verifySiteSession,
} from '../api/media'
import { clearSites, initSavedSites, loadSites, removeSite, saveSite } from '../utils/mediaSites'
import { loadSetting, saveSetting } from '../api/settings'

const SITES_KIND = 'gallery'

/** 初始先用空值占位，挂载后从服务端设置里读取 */
const url = ref('')
const sites = ref([])
/** 网址搜索：站点的搜索地址模板（含 {keyword}）与关键词，存在服务端 search_templates.gallery */
const searchTemplate = ref('')
const searchKeyword = ref('')
const loading = ref(false)
const error = ref('')
const gallery = ref(null)
const images = ref([])
const loadedPages = ref(0)
const nextPageUrl = ref('')
const loadingMore = ref(false)
const downloading = ref(false)
const downloadMessage = ref('')
const maxPages = ref(20)
const viewerIndex = ref(-1)
const brokenImages = ref(new Set())
/** 代理失败（常见于 CDN 防盗链）时改为浏览器直连原图 */
const directImages = ref(new Set())
const toc = ref(null)
const tocDownloadingUrl = ref('')
const comicDetail = ref(null)
const comicLoading = ref(false)
const comicError = ref('')
const activeChapterUrl = ref('')
/** 当前结果来自「直链 / 多图直链」，下载走直链打包接口 */
const directMode = ref(false)
/** 当前结果来自本地选择 / 拖拽 / 粘贴的图片 */
const localMode = ref(false)
const dragActive = ref(false)
const fileInput = ref(null)
/** 已下载到媒体库的图片，下载后仍可在页面回看；列表由后端提供，不再做本地缓存 */
const library = ref([])
const libraryLoading = ref(false)
/** 媒体库读取失败时提示并可重试，避免服务重启期间列表静默消失 */
const libraryError = ref('')
/** 已下载图片分页：每页 12 张，避免一次渲染过多缩略图 */
const LIBRARY_PAGE_SIZE = 12
const libraryPage = ref(1)
const libraryPageCount = computed(() => Math.max(1, Math.ceil(library.value.length / LIBRARY_PAGE_SIZE)))
const pagedLibrary = computed(() => {
  const page = Math.min(libraryPage.value, libraryPageCount.value)
  return library.value.slice((page - 1) * LIBRARY_PAGE_SIZE, page * LIBRARY_PAGE_SIZE)
})
/** 已下载图片查看器：点击缩略图打开后可左右切换 */
const libViewerIndex = ref(-1)
const libViewerImage = computed(() => library.value[libViewerIndex.value] || null)

const viewerImage = computed(() => images.value[viewerIndex.value] || null)
/** 超过 3 张才需要打包，少量图片或本地图片直接逐张下载 */
const autoZip = computed(() => !localMode.value && images.value.length > 3)
const placeholder = '粘贴图片 / 漫画页面地址，或一行一个粘贴图片直链（如 https://img.example.com/1.jpg）'

/** 需要登录的站点：保存 Cookie 后，解析 / 代理预览 / 打包下载都会自动带上登录态 */
const sessionOpen = ref(false)
const sessions = ref([])
const sessionLoading = ref(false)
/** cookie：粘贴浏览器 Cookie；login：用账号密码提交站点登录表单 */
const sessionMode = ref('cookie')
const sessionBusy = ref(false)
const sessionMessage = ref('')
const sessionError = ref('')
const verifyingHost = ref('')
const sessionForm = ref({ host: '', cookie: '', userAgent: '', note: '' })
const loginForm = ref({
  loginUrl: '',
  username: '',
  password: '',
  usernameField: '',
  passwordField: '',
  verifyUrl: '',
})

/** 当前输入框里的站点域名，用于自动填充与验证登录态 */
function currentHost() {
  const target = splitAddresses(url.value)[0] || ''
  try {
    return new URL(target).host
  } catch (err) {
    return ''
  }
}

async function loadSessions() {
  sessionLoading.value = true
  try {
    sessions.value = await listSiteSessions()
    sessionError.value = ''
  } catch (err) {
    sessionError.value = describeError(err)
  } finally {
    sessionLoading.value = false
  }
}

function toggleSessions() {
  sessionOpen.value = !sessionOpen.value
  if (sessionOpen.value) {
    if (!sessionForm.value.host) {
      sessionForm.value.host = currentHost()
    }
    loadSessions()
  }
}

/** 粘贴 Cookie 保存登录态 */
async function submitCookieSession() {
  sessionError.value = ''
  sessionMessage.value = ''
  const host = (sessionForm.value.host || '').trim() || currentHost()
  const cookie = (sessionForm.value.cookie || '').trim()
  if (!host) {
    sessionError.value = '请填写站点地址或域名'
    return
  }
  if (!cookie) {
    sessionError.value = '请粘贴登录后的 Cookie'
    return
  }
  sessionBusy.value = true
  try {
    const saved = await saveSiteSession({
      host,
      cookie,
      userAgent: sessionForm.value.userAgent,
      note: sessionForm.value.note,
    })
    sessionMessage.value = `已保存 ${saved.host} 的登录态（${saved.cookieCount} 项 Cookie），现在可以解析该站点需要登录的资源`
    sessionForm.value.cookie = ''
    await loadSessions()
  } catch (err) {
    sessionError.value = describeError(err)
  } finally {
    sessionBusy.value = false
  }
}

/** 账号登录：后端提交站点登录表单并保存 Cookie */
async function submitLogin() {
  sessionError.value = ''
  sessionMessage.value = ''
  const form = loginForm.value
  if (!form.loginUrl.trim()) {
    sessionError.value = '请填写登录页地址'
    return
  }
  if (!form.username.trim() || !form.password) {
    sessionError.value = '请填写账号和密码'
    return
  }
  sessionBusy.value = true
  try {
    const result = await loginSite({
      loginUrl: form.loginUrl.trim(),
      username: form.username.trim(),
      password: form.password,
      usernameField: form.usernameField.trim(),
      passwordField: form.passwordField.trim(),
      verifyUrl: form.verifyUrl.trim(),
    })
    if (result.success) {
      sessionMessage.value = result.verifyMessage
        ? `${result.message}；${result.verifyMessage}`
        : result.message
      form.password = ''
      await loadSessions()
    } else {
      sessionError.value = result.message || '登录失败'
    }
  } catch (err) {
    sessionError.value = describeError(err)
  } finally {
    sessionBusy.value = false
  }
}

/** 用已保存的登录态访问当前输入的页面，确认登录是否还有效 */
async function verifySession(session) {
  sessionError.value = ''
  sessionMessage.value = ''
  const target = (splitAddresses(url.value)[0] || '').trim()
  if (!/^https?:\/\//i.test(target)) {
    sessionError.value = '请先把需要登录才能看的页面地址填到上方输入框，再点「验证」'
    return
  }
  verifyingHost.value = session.host
  try {
    const result = await verifySiteSession(target)
    if (result.verified) {
      sessionMessage.value = `${session.host}：${result.message}`
    } else {
      sessionError.value = `${session.host}：${result.message}`
    }
  } catch (err) {
    sessionError.value = describeError(err)
  } finally {
    verifyingHost.value = ''
  }
}

async function removeSession(session) {
  sessionError.value = ''
  try {
    await deleteSiteSession(session.host)
    sessionMessage.value = `已删除 ${session.host} 的登录态`
    await loadSessions()
  } catch (err) {
    sessionError.value = describeError(err)
  }
}

/** 换源：原站点是登录 / VIP 付费墙时，用作品名到其他公开站点找同一部作品 */
const altOpen = ref(false)
const altLoading = ref(false)
const altKeyword = ref('')
const altItems = ref([])
const altMessage = ref('')
const altWarnings = ref([])
/** 换源站点搜索模板（含 {keyword}），保存在服务端设置里 */
const sourceTemplates = ref([])
const sourceTemplateInput = ref('')

/** 模板里的域名，用于展示 */
function templateHost(template) {
  try {
    return new URL(template.replace('{keyword}', 'x')).host
  } catch (err) {
    return template.replace(/^https?:\/\//, '').split('/')[0]
  }
}

/** 常用站点的根地址，换源时后端会自动发现其站内搜索 */
function savedSiteOrigins() {
  const set = new Set()
  sites.value.forEach((site) => {
    try {
      set.add(new URL(site.url).origin)
    } catch (err) {
      // 忽略非法地址
    }
  })
  return [...set].slice(0, 6)
}

/** 换源来源标签 */
function sourceLabel(source) {
  if (source === 'template') {
    return '站点模板'
  }
  return source === 'site' ? '常用站点' : '搜索引擎'
}

async function loadAlternatives({ auto = false } = {}) {
  if (altLoading.value) {
    return
  }
  altOpen.value = true
  altLoading.value = true
  altMessage.value = ''
  altWarnings.value = []
  try {
    const data = await findAlternatives({
      url: auto ? splitAddresses(url.value)[0] || '' : '',
      keyword: altKeyword.value.trim(),
      templates: sourceTemplates.value,
      sites: savedSiteOrigins(),
    })
    altKeyword.value = data.keyword || altKeyword.value
    altItems.value = data.items || []
    altWarnings.value = data.warnings || []
    altMessage.value = altItems.value.length
      ? `找到 ${altItems.value.length} 个公开来源，点「解析」直接打开`
      : '没有找到公开来源，可换个更短的作品名，或添加你常用站点的搜索模板'
  } catch (err) {
    altItems.value = []
    altMessage.value = describeError(err)
  } finally {
    altLoading.value = false
  }
}

/** 解析失败原因是登录 / 付费墙时，自动给出换源建议 */
function maybeSuggestAlternatives(message) {
  if (/VIP|付费|会员|充值|登录|未在页面|未识别到|拿不到图片/.test(message || '')) {
    loadAlternatives({ auto: true })
  }
}

function openAlternative(item) {
  url.value = item.url
  altOpen.value = false
  handleParse()
}

/** 添加换源站点搜索模板：{keyword} 会被替换成作品名 */
async function addSourceTemplate() {
  altMessage.value = ''
  const value = (sourceTemplateInput.value || '').trim()
  if (!value.includes('{keyword}')) {
    altMessage.value = '模板需要包含 {keyword}，例如 https://site.com/search?q={keyword}'
    return
  }
  if (sourceTemplates.value.includes(value)) {
    altMessage.value = '该模板已存在'
    return
  }
  sourceTemplates.value = [...sourceTemplates.value, value]
  sourceTemplateInput.value = ''
  try {
    await saveSetting('source_templates', sourceTemplates.value)
  } catch (err) {
    altMessage.value = '模板只在本次有效（保存失败）：' + describeError(err)
  }
}

async function removeSourceTemplate(template) {
  sourceTemplates.value = sourceTemplates.value.filter((item) => item !== template)
  try {
    await saveSetting('source_templates', sourceTemplates.value)
  } catch (err) {
    // 保存失败不影响本次使用
  }
}

function proxy(url, referer) {
  return mediaProxyUrl(url, { referer })
}

function displayUrl(image) {
  if (image.localFile) {
    return image.url
  }
  return directImages.value.has(image.url) ? image.url : proxy(image.url, image.pageUrl)
}

/** 代理取不到图时先尝试浏览器直连，仍失败才标记为坏图 */
function onImageError(image) {
  if (!directImages.value.has(image.url)) {
    directImages.value = new Set(directImages.value).add(image.url)
    return
  }
  markBroken(image.url)
}

/** 重置解析相关状态，回到初始界面 */
function resetParsed() {
  releaseLocalImages()
  localMode.value = false
  gallery.value = null
  images.value = []
  toc.value = null
  comicDetail.value = null
  comicError.value = ''
  activeChapterUrl.value = ''
  loadedPages.value = 0
  nextPageUrl.value = ''
  brokenImages.value = new Set()
  directImages.value = new Set()
  viewerIndex.value = -1
  directMode.value = false
}

/** 关闭当前解析结果，保留输入地址方便修改后重新解析 */
function clearResults() {
  resetParsed()
  error.value = ''
  downloadMessage.value = ''
}

/** 读取上次使用的搜索地址模板（服务端设置，失败时返回空串） */
async function loadSearchTemplate() {
  try {
    const all = await loadSetting('search_templates')
    return all?.gallery || ''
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
    error.value = '请先填写搜索地址模板，例如 https://huaban.com/search?q={keyword}'
    return
  }
  if (!template.includes('{keyword}')) {
    error.value = '搜索地址模板需要包含 {keyword} 占位符，例如 https://huaban.com/search?q={keyword}'
    return
  }
  if (!keyword) {
    error.value = '请输入搜索关键词'
    return
  }
  try {
    const all = (await loadSetting('search_templates')) || {}
    await saveSetting('search_templates', { ...all, gallery: template })
  } catch (err) {
    // 服务端暂时不可用时只在本次使用，不阻塞搜索
    console.warn('搜索模板保存失败：', err)
  }
  url.value = template.split('{keyword}').join(encodeURIComponent(keyword))
  await handleParse()
}

/**
 * 统一解析入口：同时按「单页图集」和「目录」解析当前地址，
 * 再根据结果自动判断走哪条流程（目录 → 作品 → 章节 → 图片）。
 */
async function handleParse() {
  error.value = ''
  downloadMessage.value = ''
  resetParsed()

  const targets = splitAddresses(url.value)
  if (!targets.length) {
    error.value = '请输入图片 / 漫画页面地址，或一行一个粘贴图片直链'
    return
  }
  const invalid = targets.filter((item) => !/^https?:\/\//i.test(item))
  if (invalid.length) {
    error.value = `有 ${invalid.length} 个地址不是 http(s) 链接：${invalid[0]}`
    return
  }
  loading.value = true
  // 多行输入或图片文件地址：按图片直链处理
  if (targets.length > 1 || looksLikeImageUrl(targets[0])) {
    try {
      await loadDirectImages(targets)
    } catch (err) {
      error.value = describeError(err)
      maybeSuggestAlternatives(error.value)
    } finally {
      loading.value = false
    }
    return
  }
  const target = targets[0]
  try {
    const [pageResult, tocResult] = await Promise.allSettled([
      previewGallery(target),
      fetchGalleryToc(target),
    ])
    const page = pageResult.status === 'fulfilled' ? pageResult.value : null
    const tocData = tocResult.status === 'fulfilled' ? tocResult.value : null
    const list = (page?.images || []).map((item) => ({ ...item, pageUrl: page.pageUrl }))
    const tocItems = tocData?.items || []

    // 目录页的条目封面基本就等于页面上那些缩略图；单页详情页的图与目录条目封面大多无关
    const imageUrls = new Set(list.map((item) => item.url))
    const matchedCovers = tocItems.filter((item) => item.cover && imageUrls.has(item.cover)).length
    const isDirectory = Boolean(tocData) && tocItems.length >= 4
      && (list.length === 0 || (matchedCovers >= 2 && matchedCovers >= Math.ceil(tocItems.length * 0.7)))

    if (isDirectory) {
      applyToc(tocData)
      return
    }
    // 单图 / 封面页：先看能否按漫画作品页解析出章节
    if (list.length <= 1 && await loadComicChapters(page?.pageUrl || target, true)) {
      return
    }
    if (list.length >= 1) {
      applyGallery(page, list)
      return
    }
    if (tocData && tocItems.length >= 2) {
      applyToc(tocData)
      return
    }
    if (pageResult.status === 'rejected') {
      throw pageResult.reason
    }
    throw new Error('未解析到图片或章节，请确认地址可访问')
  } catch (err) {
    error.value = describeError(err)
    maybeSuggestAlternatives(error.value)
  } finally {
    loading.value = false
  }
}

function applyGallery(page, list) {
  gallery.value = page
  images.value = list
  loadedPages.value = 1
  nextPageUrl.value = page.nextPageUrl || ''
  savePageSite(page.pageUrl || url.value.trim(), page.title)
}

function applyToc(data) {
  toc.value = data
  savePageSite(data.pageUrl || url.value.trim(), data.title)
}

function savePageSite(pageUrl, title) {
  saveSite(SITES_KIND, { url: pageUrl, title }).then((list) => {
    sites.value = list
  })
}

/** 加载漫画作品的章节列表 */
async function loadComicChapters(rawUrl, silent = false) {
  comicError.value = ''
  if (!silent) {
    comicDetail.value = null
  }
  comicLoading.value = true
  try {
    const data = await fetchComicChapters(rawUrl)
    if (!data.chapters?.length) {
      if (!silent) {
        comicDetail.value = data
        comicError.value = '未解析到章节，请尝试其他作品页'
      }
      return false
    }
    comicDetail.value = data
    sites.value = await saveSite(SITES_KIND, { url: data.pageUrl || rawUrl, title: data.title })
    return true
  } catch (err) {
    if (!silent) {
      comicError.value = describeError(err)
    }
    return false
  } finally {
    comicLoading.value = false
  }
}

function openChapter(chapter) {
  activeChapterUrl.value = chapter.url
  url.value = chapter.url
  handleParse()
}

function useSite(site) {
  url.value = site.url
  handleParse()
}

function openTocItem(item) {
  url.value = item.url
  handleParse()
}

/** 目录里直接下载某个条目：按当前页数上限打包 ZIP */
async function downloadTocItem(item) {
  if (tocDownloadingUrl.value) {
    return
  }
  tocDownloadingUrl.value = item.url
  error.value = ''
  downloadMessage.value = ''
  try {
    const result = await downloadGalleryZip(item.url, Number(maxPages.value))
    downloadMessage.value = `已开始下载 ${result.filename}（${formatSize(result.size)}）`
  } catch (err) {
    error.value = describeError(err)
  } finally {
    tocDownloadingUrl.value = ''
  }
}

async function removeSiteItem(siteUrl) {
  sites.value = await removeSite(SITES_KIND, siteUrl)
}

async function clearAllSites() {
  sites.value = await clearSites(SITES_KIND)
}

async function loadNextPage() {
  if (!nextPageUrl.value || loadingMore.value) {
    return
  }
  const target = nextPageUrl.value
  loadingMore.value = true
  error.value = ''
  try {
    const data = await previewGallery(target)
    images.value = [
      ...images.value,
      ...(data.images || []).map((item) => ({ ...item, pageUrl: data.pageUrl })),
    ]
    loadedPages.value += 1
    nextPageUrl.value = data.nextPageUrl && data.nextPageUrl !== data.pageUrl ? data.nextPageUrl : ''
  } catch (err) {
    error.value = describeError(err)
  } finally {
    loadingMore.value = false
  }
}

async function handleDownload() {
  if (downloading.value) {
    return
  }
  downloadMessage.value = ''
  error.value = ''
  // 本地图片无法在后端打包，超过 3 张也逐张保存
  if (images.value.some((item) => item.localFile)) {
    downloadEach()
    return
  }
  // 3 张以内逐张下载，超过 3 张才打包，避免为了少量图片解压
  if (images.value.length > 0 && images.value.length <= 3) {
    downloadEach()
    return
  }
  downloading.value = true
  try {
    const result = directMode.value
      ? await downloadGalleryZipUrls(images.value.map((item) => item.url))
      : await downloadGalleryZip(url.value.trim(), Number(maxPages.value))
    downloadMessage.value = `已开始下载 ${result.filename}（${formatSize(result.size)}）`
    // 打包时后端同时把图片存入媒体库，这里刷新「已下载」区域
    libraryPage.value = 1
    await loadLibrary()
  } catch (err) {
    error.value = describeError(err)
  } finally {
    downloading.value = false
  }
}

/** 下载单张图：本地图片先保存文件，同时上传媒体库，保证下方「已下载」可见 */
async function downloadSingle(image) {
  if (image.localFile) {
    const anchor = document.createElement('a')
    anchor.href = image.url
    anchor.download = image.name || 'image'
    document.body.appendChild(anchor)
    anchor.click()
    anchor.remove()
    try {
      await uploadToLibrary(image.localFile, 'image')
      libraryPage.value = 1
      await loadLibrary()
    } catch (err) {
      // 本地文件已保存到电脑，入库失败不影响下载
    }
    return
  }
  try {
    const item = await saveToLibrary(image.url, { referer: image.pageUrl, kind: 'image' })
    await saveLibraryFile('image', item.name)
    libraryPage.value = 1
    await loadLibrary()
  } catch (err) {
    // 入库失败时退回代理直链：先把图片取成 Blob 再上传媒体库，保证列表里能看到
    try {
      const response = await fetch(mediaProxyUrl(image.url, { referer: image.pageUrl }))
      if (!response.ok) {
        throw new Error(`接口返回 HTTP ${response.status}`)
      }
      const blob = await response.blob()
      const file = new File([blob], image.name || 'image', { type: blob.type || 'image/jpeg' })
      const item = await uploadToLibrary(file, 'image')
      await saveLibraryFile('image', item.name)
      libraryPage.value = 1
      await loadLibrary()
    } catch (saveErr) {
      error.value = describeError(saveErr)
    }
  }
}

/** 下载媒体库里的文件：经浏览器直接写盘，避免被迅雷等下载器接管 */
async function saveLibraryFile(kind, name) {
  await saveFileToDisk(libraryFileUrl(kind, name), name)
}

async function loadLibrary(retry = 1) {
  libraryLoading.value = true
  try {
    library.value = await listLibrary('image')
    libraryError.value = ''
    // 删除或刷新后把页码收回到有效范围
    libraryPage.value = Math.min(Math.max(1, libraryPage.value), libraryPageCount.value)
  } catch (err) {
    // 后端刚重启时可能瞬时连不上，短暂重试一次再报错
    if (retry > 0) {
      setTimeout(() => loadLibrary(retry - 1), 1500)
    } else {
      // 仍失败时保留内存里已加载的列表，至少不会整块消失
      libraryError.value = library.value.length
        ? '媒体服务暂时不可用，当前显示的是上次的下载记录'
        : describeError(err)
    }
  } finally {
    libraryLoading.value = false
  }
}

/** 从别的页面 / 标签切回来、窗口重新获得焦点时刷新，保证列表与磁盘一致 */
function refreshLibraryOnReturn() {
  loadLibrary(1)
}

async function removeLibraryItem(item) {
  try {
    await deleteLibraryItem('image', item.name)
    await loadLibrary()
  } catch (err) {
    error.value = describeError(err)
  }
}

async function downloadLibraryItem(item) {
  try {
    await saveLibraryFile('image', item.name)
  } catch (err) {
    error.value = describeError(err)
  }
}

function downloadEach() {
  images.value.forEach((image, index) => {
    setTimeout(() => downloadSingle(image), index * 400)
  })
  downloadMessage.value = `已开始逐张下载 ${images.value.length} 张图片`
}

/** 拆分输入：支持一行一个，也支持空格 / 逗号分隔 */
function splitAddresses(text) {
  return (text || '')
    .split(/[\s,，]+/)
    .map((item) => item.trim())
    .filter(Boolean)
}

/** 图片文件直链（常见图片后缀），用于自动判断走直链而非页面解析 */
function looksLikeImageUrl(link) {
  const path = (link || '').split('?')[0].toLowerCase()
  return /\.(jpe?g|png|webp|gif|bmp|avif|svg)$/.test(path)
}

/** 图片直链 / 多图直链：交给后端校验资源类型并预览 */
async function loadDirectImages(urls) {
  const data = await previewGalleryUrls(urls)
  gallery.value = { ...data, pageUrl: '', nextPageUrl: '' }
  images.value = (data.images || []).map((item) => ({ ...item, pageUrl: '' }))
  loadedPages.value = 1
  nextPageUrl.value = ''
  brokenImages.value = new Set()
  directImages.value = new Set()
  viewerIndex.value = -1
  directMode.value = true
}

function openViewer(index) {
  viewerIndex.value = index
}

/** 释放本地图片的临时地址，避免内存泄漏 */
function releaseLocalImages() {
  images.value.forEach((item) => {
    if (item.localFile) {
      URL.revokeObjectURL(item.url)
    }
  })
}

/** 选择 / 拖拽 / 粘贴 本地图片后直接进入预览 */
function addLocalFiles(fileList) {
  const files = Array.from(fileList || []).filter((file) => file.type.startsWith('image/'))
  if (!files.length) {
    error.value = '请选择图片文件（png / jpg / webp 等）'
    return
  }
  releaseLocalImages()
  error.value = ''
  downloadMessage.value = ''
  toc.value = null
  comicDetail.value = null
  comicError.value = ''
  gallery.value = { title: '本地图片', pageUrl: '', nextPageUrl: '', warnings: [] }
  images.value = files.map((file, index) => ({
    url: URL.createObjectURL(file),
    pageUrl: '',
    name: file.name || `image-${index + 1}`,
    localFile: file,
  }))
  localMode.value = true
  directMode.value = false
  loadedPages.value = 1
  nextPageUrl.value = ''
  brokenImages.value = new Set()
  directImages.value = new Set()
  viewerIndex.value = -1
}

function onPickFiles(event) {
  addLocalFiles(event.target.files)
  event.target.value = ''
}

function onDrop(event) {
  dragActive.value = false
  addLocalFiles(event.dataTransfer?.files)
}

/** 监听粘贴板里的图片，Ctrl+V 直接加入预览 */
function onPaste(event) {
  const items = event.clipboardData?.items
  if (!items) {
    return
  }
  const files = []
  for (const item of items) {
    if (item.kind === 'file' && item.type.startsWith('image/')) {
      const file = item.getAsFile()
      if (file) {
        files.push(file)
      }
    }
  }
  if (files.length) {
    event.preventDefault()
    addLocalFiles(files)
  }
}

function closeViewer() {
  viewerIndex.value = -1
}

function step(delta) {
  if (!images.value.length) {
    return
  }
  viewerIndex.value = (viewerIndex.value + delta + images.value.length) % images.value.length
}

/** 打开已下载图片查看器，按媒体库中的顺序左右切换 */
function openLibraryViewer(item) {
  const index = library.value.findIndex((entry) => entry.name === item.name)
  libViewerIndex.value = index < 0 ? 0 : index
}

function closeLibraryViewer() {
  libViewerIndex.value = -1
}

function stepLibrary(delta) {
  if (!library.value.length) {
    return
  }
  libViewerIndex.value = (libViewerIndex.value + delta + library.value.length) % library.value.length
}

function markBroken(imageUrl) {
  const next = new Set(brokenImages.value)
  next.add(imageUrl)
  brokenImages.value = next
}

function onKeydown(event) {
  // 已下载图片查看器优先响应方向键
  if (libViewerIndex.value >= 0) {
    if (event.key === 'Escape') {
      closeLibraryViewer()
    } else if (event.key === 'ArrowRight') {
      stepLibrary(1)
    } else if (event.key === 'ArrowLeft') {
      stepLibrary(-1)
    }
    return
  }
  if (viewerIndex.value < 0) {
    return
  }
  if (event.key === 'Escape') {
    closeViewer()
  } else if (event.key === 'ArrowRight') {
    step(1)
  } else if (event.key === 'ArrowLeft') {
    step(-1)
  }
}

function formatSize(size) {
  if (!size) {
    return '0 B'
  }
  if (size < 1024 * 1024) {
    return `${(size / 1024).toFixed(0)} KB`
  }
  return `${(size / 1024 / 1024).toFixed(1)} MB`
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

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('paste', onPaste)
  window.addEventListener('focus', refreshLibraryOnReturn)
  document.addEventListener('visibilitychange', onVisibilityChange)
  loadLibrary()
  loadSessions()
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
  loadSetting('source_templates')
    .then((list) => {
      if (Array.isArray(list)) {
        sourceTemplates.value = list.filter((item) => typeof item === 'string')
      }
    })
    .catch(() => {})
})
onUnmounted(() => {
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('paste', onPaste)
  window.removeEventListener('focus', refreshLibraryOnReturn)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  releaseLocalImages()
})

function onVisibilityChange() {
  if (document.visibilityState === 'visible') {
    refreshLibraryOnReturn()
  }
}
</script>

<template>
  <div class="space-y-5">
    <!-- 解析输入 -->
    <section
      class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
    >
      <div class="flex items-center gap-2.5">
        <span
          class="grid h-9 w-9 place-items-center rounded-xl bg-fuchsia-500/10 text-fuchsia-500 ring-1 ring-fuchsia-500/20"
        >
          <Images :size="17" />
        </span>
        <div>
          <p class="text-sm font-semibold">在线浏览图片 / 漫画</p>
          <p class="mt-0.5 text-xs text-slate-400">
            一个输入框自动识别：页面地址、单图直链、多图直链、目录与漫画章节
          </p>
        </div>
      </div>

      <div class="mt-4 flex flex-col gap-2 sm:flex-row">
        <textarea
          v-model="url"
          rows="2"
          :placeholder="placeholder"
          class="w-full resize-y rounded-xl border border-slate-200 bg-white px-3.5 py-2.5 text-sm leading-6 outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:focus:border-fuchsia-400/60"
          @keydown.ctrl.enter="handleParse"
        ></textarea>
        <div class="flex shrink-0 gap-2">
          <button
            type="button"
            class="inline-flex flex-1 items-center justify-center gap-1.5 rounded-xl bg-slate-900 px-4 py-2.5 text-sm font-medium text-white transition-colors hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
            :disabled="loading"
            @click="handleParse"
          >
            <Loader2 v-if="loading" :size="15" class="animate-spin" />
            <ImageIcon v-else :size="15" />
            {{ loading ? '解析中' : '解析' }}
          </button>
        </div>
      </div>
      <p class="mt-2 text-[11px] text-slate-400">
        反爬站点可在浏览器右键图片「复制图片地址」，一行一个粘贴到上面直接解析；Ctrl+Enter 也可解析
      </p>

      <!-- 网址搜索：用站点自己的搜索地址生成结果页，再按图集解析 -->
      <div class="mt-3 rounded-xl border border-slate-200/80 bg-slate-50/60 p-3 dark:border-white/10 dark:bg-white/5">
        <div class="flex flex-col gap-2 sm:flex-row">
          <input
            v-model="searchTemplate"
            type="text"
            placeholder="搜索地址模板：https://huaban.com/search?q={keyword}"
            class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
          />
          <input
            v-model="searchKeyword"
            type="text"
            placeholder="关键词"
            class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100 sm:w-40"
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
          把站点搜索框地址粘进来，把关键词替换成 {keyword}，搜索后自动按图集解析
        </p>
      </div>

      <div v-if="sites.length" class="mt-3">
        <div class="flex items-center justify-between">
          <p class="flex items-center gap-1 text-[11px] font-medium text-slate-400">
            <Bookmark :size="12" class="text-fuchsia-500" />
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
              class="inline-flex min-w-0 items-center gap-1.5 px-2.5 py-1.5 text-slate-600 transition-colors hover:text-fuchsia-600 dark:text-slate-300"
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

      <!-- 需要登录的站点：保存登录态后，解析 / 预览 / 下载自动带上 Cookie -->
      <div class="mt-3 rounded-xl border border-slate-200/80 bg-slate-50/60 dark:border-white/10 dark:bg-white/5">
        <button
          type="button"
          class="flex w-full items-center justify-between gap-2 px-3 py-2.5 text-left"
          @click="toggleSessions"
        >
          <span class="flex items-center gap-1.5 text-xs font-medium text-slate-600 dark:text-slate-300">
            <KeyRound :size="13" class="text-amber-500" />
            需要登录的站点
            <span
              v-if="sessions.length"
              class="rounded-full bg-amber-500/10 px-1.5 py-0.5 text-[10px] text-amber-600 dark:text-amber-400"
            >
              已保存 {{ sessions.length }}
            </span>
          </span>
          <ChevronUp v-if="sessionOpen" :size="14" class="text-slate-400" />
          <ChevronDown v-else :size="14" class="text-slate-400" />
        </button>

        <div v-if="sessionOpen" class="border-t border-slate-200/70 px-3 py-3 dark:border-white/10">
          <p class="text-[11px] leading-5 text-slate-400">
            保存登录态后，解析、预览与打包下载都会自动带上 Cookie，可抓取登录后才可见的漫画 / 图片
          </p>

          <div class="mt-2 flex gap-1.5">
            <button
              type="button"
              class="rounded-lg px-2.5 py-1 text-[11px] transition-colors"
              :class="sessionMode === 'cookie'
                ? 'bg-slate-900 text-white dark:bg-white dark:text-slate-900'
                : 'border border-slate-200 text-slate-500 hover:bg-white dark:border-white/10 dark:text-slate-400'"
              @click="sessionMode = 'cookie'"
            >
              粘贴 Cookie
            </button>
            <button
              type="button"
              class="rounded-lg px-2.5 py-1 text-[11px] transition-colors"
              :class="sessionMode === 'login'
                ? 'bg-slate-900 text-white dark:bg-white dark:text-slate-900'
                : 'border border-slate-200 text-slate-500 hover:bg-white dark:border-white/10 dark:text-slate-400'"
              @click="sessionMode = 'login'"
            >
              账号登录
            </button>
          </div>

          <!-- 粘贴浏览器 Cookie -->
          <div v-if="sessionMode === 'cookie'" class="mt-2 space-y-2">
            <div class="flex flex-col gap-2 sm:flex-row">
              <input
                v-model="sessionForm.host"
                type="text"
                placeholder="站点地址或域名：https://www.example.com"
                class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
              />
              <input
                v-model="sessionForm.note"
                type="text"
                placeholder="备注（可选）"
                class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100 sm:w-40"
              />
            </div>
            <textarea
              v-model="sessionForm.cookie"
              rows="3"
              placeholder="粘贴登录后的 Cookie：浏览器登录后按 F12 → Network → 任一请求的请求头 Cookie，形如 sessionid=xxx; token=yyy"
              class="w-full resize-y rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs leading-5 outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
            ></textarea>
            <div class="flex flex-col gap-2 sm:flex-row">
              <input
                v-model="sessionForm.userAgent"
                type="text"
                placeholder="User-Agent（可选，登录态与 UA 绑定时才需要）"
                class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
              />
              <button
                type="button"
                class="inline-flex shrink-0 items-center justify-center gap-1.5 rounded-lg bg-slate-900 px-4 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
                :disabled="sessionBusy"
                @click="submitCookieSession"
              >
                <Loader2 v-if="sessionBusy" :size="13" class="animate-spin" />
                <ShieldCheck v-else :size="13" />
                保存登录态
              </button>
            </div>
          </div>

          <!-- 账号登录（表单登录站点） -->
          <div v-else class="mt-2 space-y-2">
            <input
              v-model="loginForm.loginUrl"
              type="text"
              placeholder="登录页地址：https://www.example.com/login"
              class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
            />
            <div class="grid gap-2 sm:grid-cols-2">
              <input
                v-model="loginForm.username"
                type="text"
                placeholder="账号"
                class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
              />
              <input
                v-model="loginForm.password"
                type="password"
                placeholder="密码"
                class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
              />
              <input
                v-model="loginForm.usernameField"
                type="text"
                placeholder="账号输入框 name（可选，留空自动识别）"
                class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
              />
              <input
                v-model="loginForm.passwordField"
                type="text"
                placeholder="密码输入框 name（可选）"
                class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
              />
              <input
                v-model="loginForm.verifyUrl"
                type="text"
                placeholder="验证地址（可选，填需要登录才能看的作品页）"
                class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-fuchsia-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100 sm:col-span-2"
              />
            </div>
            <button
              type="button"
              class="inline-flex w-full items-center justify-center gap-1.5 rounded-lg bg-slate-900 px-4 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
              :disabled="sessionBusy"
              @click="submitLogin"
            >
              <Loader2 v-if="sessionBusy" :size="13" class="animate-spin" />
              <LogIn v-else :size="13" />
              登录并保存
            </button>
            <p class="text-[11px] text-slate-400">
              仅支持表单登录；有图形验证码 / 滑块 / 前端 JS 登录的站点请改用「粘贴 Cookie」
            </p>
          </div>

          <p v-if="sessionMessage" class="mt-2 flex items-start gap-1.5 text-xs text-emerald-500">
            <ShieldCheck :size="13" class="mt-0.5 shrink-0" />
            {{ sessionMessage }}
          </p>
          <p v-if="sessionError" class="mt-2 flex items-start gap-1.5 text-xs text-rose-500">
            <AlertCircle :size="13" class="mt-0.5 shrink-0" />
            {{ sessionError }}
          </p>

          <div v-if="sessions.length" class="mt-3 space-y-1.5">
            <p class="flex items-center gap-1 text-[11px] font-medium text-slate-400">
              <ShieldCheck :size="12" class="text-emerald-500" />
              已保存登录态
            </p>
            <div
              v-for="session in sessions"
              :key="session.host"
              class="flex items-center gap-2 rounded-lg border border-slate-200 bg-white px-2 py-1.5 text-xs dark:border-white/10 dark:bg-slate-950/40"
            >
              <Globe :size="12" class="shrink-0 text-emerald-500" />
              <div class="min-w-0 flex-1">
                <p class="truncate font-medium text-slate-600 dark:text-slate-300">{{ session.host }}</p>
                <p class="truncate text-[10px] text-slate-400">
                  {{ session.cookieCount }} 项 · {{ session.updatedAt }}
                  <span v-if="session.note"> · {{ session.note }}</span>
                </p>
              </div>
              <button
                type="button"
                class="inline-flex shrink-0 items-center gap-0.5 rounded-md border border-slate-200 px-1.5 py-1 text-[10px] text-slate-500 transition-colors hover:border-emerald-300 hover:text-emerald-600 disabled:cursor-not-allowed disabled:opacity-50 dark:border-white/10 dark:text-slate-400"
                :disabled="verifyingHost === session.host"
                @click="verifySession(session)"
              >
                <Loader2 v-if="verifyingHost === session.host" :size="10" class="animate-spin" />
                <ShieldCheck v-else :size="10" />
                验证
              </button>
              <button
                type="button"
                class="grid h-full shrink-0 place-items-center rounded-md border border-slate-200 px-1.5 py-1 text-slate-300 transition-colors hover:border-rose-200 hover:text-rose-500 dark:border-white/10"
                title="删除登录态"
                @click="removeSession(session)"
              >
                <Trash2 :size="10" />
              </button>
            </div>
          </div>
          <p v-else-if="sessionLoading" class="mt-2 flex items-center gap-1.5 text-[11px] text-slate-400">
            <Loader2 :size="11" class="animate-spin" />
            正在读取已保存的登录态
          </p>
        </div>
      </div>

      <p v-if="error" class="mt-3 flex items-start gap-1.5 text-xs text-rose-500">
        <AlertCircle :size="14" class="mt-0.5 shrink-0" />
        {{ error }}
      </p>

      <!-- 换源：登录 / VIP 付费墙时用作品名找其他公开来源 -->
      <div class="mt-3 rounded-xl border border-slate-200/80 bg-slate-50/60 dark:border-white/10 dark:bg-white/5">
        <button
          type="button"
          class="flex w-full items-center justify-between gap-2 px-3 py-2.5 text-left"
          @click="altOpen = !altOpen"
        >
          <span class="flex items-center gap-1.5 text-xs font-medium text-slate-600 dark:text-slate-300">
            <Search :size="13" class="text-sky-500" />
            换源找免费版本
            <span
              v-if="altItems.length"
              class="rounded-full bg-sky-500/10 px-1.5 py-0.5 text-[10px] text-sky-600 dark:text-sky-400"
            >
              {{ altItems.length }} 个来源
            </span>
          </span>
          <span class="flex items-center gap-2">
            <span class="hidden text-[11px] text-slate-400 sm:inline">VIP / 需登录看不到时用</span>
            <ChevronUp v-if="altOpen" :size="14" class="text-slate-400" />
            <ChevronDown v-else :size="14" class="text-slate-400" />
          </span>
        </button>

        <div v-if="altOpen" class="border-t border-slate-200/70 px-3 py-3 dark:border-white/10">
          <div class="flex flex-col gap-2 sm:flex-row">
            <input
              v-model="altKeyword"
              type="text"
              placeholder="作品名：留空则按上方地址自动识别"
              class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-sky-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
              @keydown.enter="loadAlternatives()"
            />
            <button
              type="button"
              class="inline-flex shrink-0 items-center justify-center gap-1.5 rounded-lg bg-slate-900 px-4 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-700 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
              :disabled="altLoading"
              @click="loadAlternatives()"
            >
              <Loader2 v-if="altLoading" :size="13" class="animate-spin" />
              <Search v-else :size="13" />
              换源检索
            </button>
          </div>

          <div class="mt-2">
            <div class="flex flex-wrap items-center gap-1.5">
              <span class="text-[11px] text-slate-400">站点模板：</span>
              <span
                v-for="tpl in sourceTemplates"
                :key="tpl"
                class="inline-flex items-center overflow-hidden rounded-lg border border-slate-200 bg-white text-[11px] dark:border-white/10 dark:bg-slate-950/60"
              >
                <span class="px-2 py-1 text-slate-500 dark:text-slate-400" :title="tpl">
                  {{ templateHost(tpl) }}
                </span>
                <button
                  type="button"
                  class="border-l border-slate-200/70 px-1.5 py-1 text-slate-300 transition-colors hover:text-rose-500 dark:border-white/10"
                  title="移除模板"
                  @click="removeSourceTemplate(tpl)"
                >
                  <X :size="10" />
                </button>
              </span>
              <span v-if="!sourceTemplates.length" class="text-[11px] text-slate-400">
                未添加，仅使用搜索引擎结果
              </span>
            </div>
            <div class="mt-1.5 flex flex-col gap-2 sm:flex-row">
              <input
                v-model="sourceTemplateInput"
                type="text"
                placeholder="添加站点搜索模板：https://site.com/search?q={keyword}"
                class="w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs outline-none transition-colors placeholder:text-slate-400 focus:border-sky-400 dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-100"
                @keydown.enter="addSourceTemplate"
              />
              <button
                type="button"
                class="inline-flex shrink-0 items-center justify-center rounded-lg border border-slate-200 px-3 py-2 text-xs text-slate-500 transition-colors hover:border-sky-300 hover:text-sky-600 dark:border-white/10 dark:text-slate-400"
                @click="addSourceTemplate"
              >
                添加
              </button>
            </div>
          </div>

          <p v-if="altMessage" class="mt-2 flex items-start gap-1.5 text-xs text-slate-500 dark:text-slate-400">
            <Loader2 v-if="altLoading" :size="12" class="mt-0.5 shrink-0 animate-spin" />
            <AlertCircle v-else :size="12" class="mt-0.5 shrink-0 text-slate-400" />
            {{ altMessage }}
          </p>
          <p v-for="warning in altWarnings" :key="warning" class="mt-1 text-[11px] text-amber-500">
            {{ warning }}
          </p>

          <div v-if="altItems.length" class="mt-2 grid max-h-[18rem] gap-1.5 overflow-y-auto sm:grid-cols-2">
            <div
              v-for="item in altItems"
              :key="item.url"
              class="flex items-center gap-2 rounded-lg border border-slate-200 bg-white px-2 py-1.5 dark:border-white/10 dark:bg-slate-950/40"
            >
              <div class="min-w-0 flex-1">
                <p class="truncate text-xs text-slate-600 dark:text-slate-300" :title="item.url">
                  {{ item.title }}
                </p>
                <p class="truncate text-[10px] text-slate-400">
                  {{ item.host }} · {{ sourceLabel(item.source) }}
                </p>
              </div>
              <button
                type="button"
                class="inline-flex shrink-0 items-center gap-0.5 rounded-md border border-slate-200 px-1.5 py-1 text-[10px] text-slate-500 transition-colors hover:border-sky-300 hover:text-sky-600 dark:border-white/10 dark:text-slate-400"
                @click="openAlternative(item)"
              >
                <Play :size="10" />
                解析
              </button>
            </div>
          </div>
          <p class="mt-2 text-[11px] text-slate-400">只检索公开资源，不破解登录与付费内容</p>
        </div>
      </div>

      <!-- 本地图片：选择 / 拖拽 / 粘贴 -->
      <div
        class="mt-4 cursor-pointer rounded-xl border border-dashed px-4 py-5 text-center transition-colors"
        :class="dragActive
          ? 'border-fuchsia-400 bg-fuchsia-50/70 dark:border-fuchsia-400/60 dark:bg-fuchsia-500/10'
          : 'border-slate-300/80 bg-slate-50/60 hover:border-fuchsia-300 dark:border-white/15 dark:bg-white/5 dark:hover:border-fuchsia-400/40'"
        @dragover.prevent="dragActive = true"
        @dragleave="dragActive = false"
        @drop.prevent="onDrop"
        @click="fileInput?.click()"
      >
        <p class="flex items-center justify-center gap-1.5 text-xs font-medium text-slate-500 dark:text-slate-300">
          <ImageIcon :size="14" class="text-fuchsia-500" />
          本地图片：点击选择文件，或拖拽到这里，或直接 Ctrl+V 粘贴
        </p>
        <p class="mt-1 text-[11px] text-slate-400">支持 png / jpg / webp / gif，可一次多个</p>
        <input
          ref="fileInput"
          type="file"
          accept="image/*"
          multiple
          class="hidden"
          @change="onPickFiles"
        />
      </div>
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
            共 {{ toc.itemCount || toc.items.length }} 项，点击任一项开始阅读
          </p>
        </div>
        <button
          type="button"
          class="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2.5 py-1.5 text-xs text-slate-500 transition-colors hover:bg-slate-50 dark:border-white/10 dark:text-slate-400 dark:hover:bg-white/5"
          @click="clearResults"
        >
          <X :size="12" />
          收起
        </button>
      </div>

      <p
        v-if="downloadMessage && !gallery"
        class="mt-3 flex items-center gap-1.5 text-xs text-emerald-500"
      >
        <Package :size="13" />
        {{ downloadMessage }}
      </p>

      <div class="mt-3 grid max-h-[26rem] gap-2 overflow-y-auto sm:grid-cols-2 lg:grid-cols-3">
        <div
          v-for="item in toc.items"
          :key="item.url"
          class="flex items-center gap-2 rounded-xl border border-slate-200/70 bg-white p-2 transition-colors hover:border-fuchsia-300 dark:border-white/10 dark:bg-slate-950/40 dark:hover:border-fuchsia-400/30"
        >
          <button
            type="button"
            class="flex min-w-0 flex-1 items-center gap-2.5 text-left"
            :title="item.title"
            @click="openTocItem(item)"
          >
            <span
              class="grid h-14 w-14 shrink-0 place-items-center overflow-hidden rounded-lg bg-slate-100 text-slate-300 dark:bg-white/5 dark:text-slate-600"
            >
              <img
                v-if="item.cover"
                :src="proxy(item.cover, toc.pageUrl)"
                :alt="item.title"
                class="h-full w-full object-cover"
                loading="lazy"
                @error="item.cover = ''"
              />
              <ImageIcon v-else :size="18" />
            </span>
            <span class="line-clamp-2 flex-1 text-xs leading-5 text-slate-600 dark:text-slate-300">
              {{ item.title }}
            </span>
          </button>
          <div class="flex shrink-0 flex-col gap-1">
            <button
              type="button"
              class="inline-flex items-center justify-center gap-0.5 rounded-md border border-slate-200 px-1.5 py-1 text-[10px] text-slate-500 transition-colors hover:border-fuchsia-300 hover:text-fuchsia-600 dark:border-white/10 dark:text-slate-400"
              @click="openTocItem(item)"
            >
              <Play :size="10" />
              预览
            </button>
            <button
              type="button"
              class="inline-flex items-center justify-center gap-0.5 rounded-md border border-slate-200 px-1.5 py-1 text-[10px] text-slate-500 transition-colors hover:border-fuchsia-300 hover:text-fuchsia-600 disabled:cursor-not-allowed disabled:opacity-50 dark:border-white/10 dark:text-slate-400"
              :disabled="tocDownloadingUrl === item.url"
              @click="downloadTocItem(item)"
            >
              <Loader2 v-if="tocDownloadingUrl === item.url" :size="10" class="animate-spin" />
              <Download v-else :size="10" />
              下载
            </button>
          </div>
        </div>
      </div>
    </section>

    <!-- 漫画章节列表 -->
    <section
      v-if="comicDetail"
      class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
    >
      <div class="flex flex-wrap items-start justify-between gap-3">
        <div class="flex min-w-0 items-start gap-3">
          <span
            class="grid h-20 w-16 shrink-0 place-items-center overflow-hidden rounded-lg bg-slate-100 text-slate-300 dark:bg-white/5 dark:text-slate-600"
          >
            <img
              v-if="comicDetail.cover"
              :src="proxy(comicDetail.cover, comicDetail.pageUrl)"
              :alt="comicDetail.title"
              class="h-full w-full object-cover"
              @error="comicDetail.cover = ''"
            />
            <ImageIcon v-else :size="20" />
          </span>
          <div class="min-w-0">
            <p class="truncate text-sm font-semibold">{{ comicDetail.title || '未命名漫画' }}</p>
            <p class="mt-1 flex flex-wrap items-center gap-1.5 text-xs text-slate-400">
              共 {{ comicDetail.chapterCount || comicDetail.chapters.length }} 话 · 点击章节开始阅读
              <Loader2 v-if="comicLoading" :size="12" class="animate-spin" />
            </p>
            <p v-if="comicError" class="mt-1 text-xs text-rose-500">{{ comicError }}</p>
            <p v-if="activeChapterUrl" class="mt-1 text-xs text-fuchsia-500">已打开章节，向右下方查看图片</p>
          </div>
        </div>
        <button
          type="button"
          class="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2.5 py-1.5 text-xs text-slate-500 transition-colors hover:bg-slate-50 dark:border-white/10 dark:text-slate-400 dark:hover:bg-white/5"
          @click="clearResults"
        >
          <X :size="12" />
          收起
        </button>
      </div>

      <div class="mt-3 grid max-h-[20rem] grid-cols-2 gap-1.5 overflow-y-auto sm:grid-cols-3 lg:grid-cols-5">
        <button
          v-for="chapter in comicDetail.chapters"
          :key="chapter.url"
          type="button"
          class="truncate rounded-lg border px-2 py-1.5 text-left text-xs transition-colors"
          :class="
            chapter.url === activeChapterUrl
              ? 'border-fuchsia-400 bg-fuchsia-500/10 font-medium text-fuchsia-600 dark:text-fuchsia-300'
              : 'border-slate-200 text-slate-600 hover:bg-slate-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5'
          "
          :title="chapter.title"
          @click="openChapter(chapter)"
        >
          {{ chapter.title }}
        </button>
      </div>
    </section>

    <!-- 解析结果 -->
    <section v-if="gallery" class="space-y-4">
      <div
        class="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-slate-200/80 bg-white/80 px-5 py-4 backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
      >
        <div class="min-w-0">
          <p class="truncate text-sm font-semibold">{{ gallery.title || '未命名图集' }}</p>
          <p class="mt-1 text-xs text-slate-400">
            已加载 {{ loadedPages }} 页 · 共 {{ images.length }} 张图
            <span v-if="nextPageUrl" class="text-fuchsia-500">· 检测到下一页</span>
          </p>
          <p v-if="gallery.warnings?.length" class="mt-1 text-xs text-amber-500">
            {{ gallery.warnings.join('；') }}
          </p>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs font-medium text-slate-600 transition-colors hover:border-slate-300 hover:bg-slate-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
            @click="openViewer(0)"
          >
            <Play :size="14" />
            开始阅读
          </button>
          <select
            v-if="!directMode"
            v-model="maxPages"
            class="rounded-lg border border-slate-200 bg-white px-2 py-2 text-xs text-slate-600 outline-none dark:border-white/10 dark:bg-slate-950/60 dark:text-slate-300"
            title="打包时连续抓取的页数"
          >
            <option :value="1">仅当前页</option>
            <option :value="5">连续 5 页</option>
            <option :value="10">连续 10 页</option>
            <option :value="20">连续 20 页</option>
            <option :value="50">连续 50 页</option>
          </select>
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg bg-fuchsia-600 px-3 py-2 text-xs font-medium text-white transition-colors hover:bg-fuchsia-500 disabled:cursor-not-allowed disabled:opacity-60"
            :disabled="downloading"
            :title="autoZip ? '图片超过 3 张，自动打包为 ZIP' : '图片不超过 3 张，直接逐张下载'"
            @click="handleDownload"
          >
            <Loader2 v-if="downloading" :size="14" class="animate-spin" />
            <Package v-else-if="autoZip" :size="14" />
            <Download v-else :size="14" />
            {{ downloading ? '打包中' : autoZip ? '打包下载 ZIP' : `下载全部（${images.length} 张）` }}
          </button>
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs text-slate-500 transition-colors hover:border-rose-300 hover:text-rose-500 dark:border-white/10 dark:text-slate-400"
            @click="clearResults"
          >
            <X :size="14" />
            取消
          </button>
        </div>
      </div>

      <p v-if="downloadMessage" class="flex items-center gap-1.5 text-xs text-emerald-500">
        <Download :size="14" />
        {{ downloadMessage }}
      </p>

      <div v-if="gallery.warnings?.length" class="space-y-1">
        <p v-for="warning in gallery.warnings" :key="warning" class="text-xs text-amber-500">
          · {{ warning }}
        </p>
      </div>

      <!-- 图片网格 -->
      <div class="grid grid-cols-2 gap-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5">
        <div
          v-for="(image, index) in images"
          :key="`${image.url}-${index}`"
          role="button"
          tabindex="0"
          class="group relative aspect-[3/4] cursor-pointer overflow-hidden rounded-xl border border-slate-200/80 bg-slate-100 text-left dark:border-white/10 dark:bg-slate-900"
          @click="openViewer(index)"
          @keydown.enter="openViewer(index)"
        >
          <img
            v-if="!brokenImages.has(image.url)"
            :src="displayUrl(image)"
            :alt="`第 ${index + 1} 张`"
            loading="lazy"
            referrerpolicy="no-referrer"
            class="h-full w-full object-cover transition-transform duration-300 group-hover:scale-105"
            @error="onImageError(image)"
          />
          <span
            v-else
            class="flex h-full w-full items-center justify-center text-[11px] text-slate-400"
          >
            图片加载失败
          </span>
          <span
            class="absolute bottom-1.5 left-1.5 rounded-md bg-slate-900/70 px-1.5 py-0.5 text-[10px] font-medium text-white"
          >
            {{ index + 1 }}
          </span>
          <!-- 悬停显示图片地址 -->
          <span
            class="pointer-events-none absolute left-1.5 right-9 top-1.5 max-h-10 overflow-hidden break-all rounded bg-slate-900/80 px-1.5 py-1 text-[10px] leading-tight text-white opacity-0 transition-opacity duration-200 group-hover:opacity-100"
            :title="image.url"
          >
            {{ image.url }}
          </span>
          <button
            type="button"
            class="absolute right-1.5 top-1.5 grid h-7 w-7 place-items-center rounded-lg bg-slate-900/60 text-white opacity-0 transition-opacity hover:bg-slate-900/85 focus:opacity-100 group-hover:opacity-100"
            title="下载这张原图"
            @click.stop="downloadSingle(image)"
          >
            <Download :size="13" />
          </button>
        </div>
      </div>

      <div v-if="nextPageUrl" class="flex justify-center">
        <button
          type="button"
          class="inline-flex items-center gap-1.5 rounded-xl border border-slate-200 bg-white px-4 py-2 text-xs font-medium text-slate-600 transition-colors hover:border-slate-300 hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-60 dark:border-white/10 dark:bg-white/5 dark:text-slate-300 dark:hover:bg-white/10"
          :disabled="loadingMore"
          @click="loadNextPage"
        >
          <Loader2 v-if="loadingMore" :size="14" class="animate-spin" />
          <RotateCcw v-else :size="14" />
          {{ loadingMore ? '加载中' : '加载下一页' }}
        </button>
      </div>
    </section>

    <!-- 已下载图片 -->
    <section
      v-if="library.length || libraryLoading || libraryError"
      class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur dark:border-white/10 dark:bg-slate-900/60"
    >
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div class="flex items-center gap-2">
          <span class="grid h-8 w-8 place-items-center rounded-xl bg-emerald-500/10 text-emerald-500 ring-1 ring-emerald-500/20">
            <Download :size="15" />
          </span>
          <div>
            <p class="text-sm font-semibold">已下载图片</p>
            <p class="mt-0.5 text-[11px] text-slate-400">下载后自动保存在媒体库，可随时回看或再次下载</p>
          </div>
        </div>
        <div class="flex items-center gap-2">
          <span v-if="libraryLoading" class="text-[11px] text-slate-400">
            <Loader2 :size="12" class="mr-1 inline animate-spin" />加载中
          </span>
          <span class="rounded-full bg-slate-100 px-2 py-0.5 text-[11px] text-slate-500 dark:bg-white/10 dark:text-slate-300">
            {{ library.length }} 张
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

      <p
        v-if="libraryError"
        class="mt-3 flex flex-wrap items-center gap-2 rounded-lg bg-amber-50 px-3 py-2 text-[11px] text-amber-700 dark:bg-amber-400/10 dark:text-amber-300"
      >
        <AlertCircle :size="13" />
        媒体库读取失败：{{ libraryError }}
        <button type="button" class="underline" @click="loadLibrary(1)">重试</button>
      </p>

      <div class="mt-3 grid grid-cols-3 gap-2 sm:grid-cols-4 md:grid-cols-5">
        <div
          v-for="item in pagedLibrary"
          :key="item.name"
          class="group relative overflow-hidden rounded-lg border border-slate-200/70 bg-slate-100 dark:border-white/10 dark:bg-white/5"
          :title="libraryFileUrl('image', item.name)"
        >
          <button type="button" class="block w-full cursor-zoom-in" @click="openLibraryViewer(item)">
            <img
              :src="libraryFileUrl('image', item.name)"
              :alt="item.name"
              loading="lazy"
              class="h-24 w-full object-cover transition-transform duration-300 group-hover:scale-105"
            />
          </button>
          <div class="absolute inset-x-0 bottom-0 truncate bg-gradient-to-t from-slate-900/80 to-transparent px-1.5 pb-1 pt-4 text-[10px] text-white">
            {{ item.name }}
          </div>
          <div class="absolute right-1 top-1 flex gap-1 opacity-0 transition-opacity group-hover:opacity-100">
            <button
              type="button"
              class="grid h-6 w-6 place-items-center rounded-md bg-slate-900/70 text-white hover:bg-emerald-600"
              title="下载"
              @click.stop="downloadLibraryItem(item)"
            >
              <Download :size="11" />
            </button>
            <button
              type="button"
              class="grid h-6 w-6 place-items-center rounded-md bg-slate-900/70 text-white hover:bg-rose-600"
              title="删除"
              @click.stop="removeLibraryItem(item)"
            >
              <Trash2 :size="11" />
            </button>
          </div>
        </div>
      </div>

      <!-- 分页：已下载图片较多时逐页查看 -->
      <div v-if="libraryPageCount > 1" class="mt-3 flex items-center justify-center gap-2">
        <button
          type="button"
          class="rounded-lg border border-slate-200 px-2.5 py-1 text-[11px] text-slate-600 transition-colors hover:border-slate-300 disabled:cursor-not-allowed disabled:opacity-50 dark:border-white/10 dark:text-slate-300"
          :disabled="libraryPage <= 1"
          @click="libraryPage -= 1"
        >
          上一页
        </button>
        <span class="text-[11px] text-slate-500 dark:text-slate-400">
          {{ Math.min(libraryPage, libraryPageCount) }} / {{ libraryPageCount }}
        </span>
        <button
          type="button"
          class="rounded-lg border border-slate-200 px-2.5 py-1 text-[11px] text-slate-600 transition-colors hover:border-slate-300 disabled:cursor-not-allowed disabled:opacity-50 dark:border-white/10 dark:text-slate-300"
          :disabled="libraryPage >= libraryPageCount"
          @click="libraryPage += 1"
        >
          下一页
        </button>
      </div>
    </section>

    <!-- 阅读器 -->
    <Teleport to="body">
      <div
        v-if="viewerImage"
        class="fixed inset-0 z-50 flex flex-col bg-slate-950/95 backdrop-blur"
        @click.self="closeViewer"
      >
        <div class="flex items-center justify-between px-4 py-3 text-slate-200">
          <p class="text-xs">
            {{ viewerIndex + 1 }} / {{ images.length }}
          </p>
          <div class="flex items-center gap-2">
            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-lg bg-white/10 px-3 py-1.5 text-xs transition-colors hover:bg-white/20"
              title="下载这张原图"
              @click="downloadSingle(viewerImage)"
            >
              <Download :size="14" />
              下载这张
            </button>
            <button
              type="button"
              class="grid h-9 w-9 place-items-center rounded-lg bg-white/10 transition-colors hover:bg-white/20"
              @click="closeViewer"
            >
              <X :size="18" />
            </button>
          </div>
        </div>

        <div class="relative flex flex-1 items-center justify-center overflow-hidden px-2 pb-4">
          <button
            type="button"
            class="absolute left-2 z-10 grid h-10 w-10 place-items-center rounded-full bg-white/10 text-white transition-colors hover:bg-white/20"
            @click="step(-1)"
          >
            <ChevronLeft :size="20" />
          </button>
          <img
            :src="displayUrl(viewerImage)"
            :alt="`第 ${viewerIndex + 1} 张`"
            referrerpolicy="no-referrer"
            class="max-h-full max-w-full rounded-lg object-contain"
            @error="onImageError(viewerImage)"
          />
          <button
            type="button"
            class="absolute right-2 z-10 grid h-10 w-10 place-items-center rounded-full bg-white/10 text-white transition-colors hover:bg-white/20"
            @click="step(1)"
          >
            <ChevronRight :size="20" />
          </button>
        </div>
      </div>
    </Teleport>

    <!-- 已下载图片查看器：左右切换 -->
    <Teleport to="body">
      <div
        v-if="libViewerImage"
        class="fixed inset-0 z-50 flex flex-col bg-slate-950/95 backdrop-blur"
        @click.self="closeLibraryViewer"
      >
        <div class="flex items-center justify-between gap-3 px-4 py-3 text-slate-200">
          <p class="min-w-0 truncate text-xs">
            {{ libViewerIndex + 1 }} / {{ library.length }} · {{ libViewerImage.name }}
          </p>
          <div class="flex shrink-0 items-center gap-2">
            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-lg bg-white/10 px-3 py-1.5 text-xs transition-colors hover:bg-white/20"
              title="下载这张图片"
              @click="downloadLibraryItem(libViewerImage)"
            >
              <Download :size="14" />
              下载
            </button>
            <button
              type="button"
              class="grid h-9 w-9 place-items-center rounded-lg bg-white/10 transition-colors hover:bg-white/20"
              @click="closeLibraryViewer"
            >
              <X :size="18" />
            </button>
          </div>
        </div>

        <div class="relative flex flex-1 items-center justify-center overflow-hidden px-2 pb-4">
          <button
            v-if="library.length > 1"
            type="button"
            class="absolute left-2 z-10 grid h-10 w-10 place-items-center rounded-full bg-white/10 text-white transition-colors hover:bg-white/20"
            @click="stepLibrary(-1)"
          >
            <ChevronLeft :size="20" />
          </button>
          <img
            :src="libraryFileUrl('image', libViewerImage.name)"
            :alt="libViewerImage.name"
            class="max-h-full max-w-full rounded-lg object-contain"
          />
          <button
            v-if="library.length > 1"
            type="button"
            class="absolute right-2 z-10 grid h-10 w-10 place-items-center rounded-full bg-white/10 text-white transition-colors hover:bg-white/20"
            @click="stepLibrary(1)"
          >
            <ChevronRight :size="20" />
          </button>
        </div>
      </div>
    </Teleport>
  </div>
</template>
