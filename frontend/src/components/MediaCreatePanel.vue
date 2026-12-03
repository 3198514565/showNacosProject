<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import {
  AlertCircle, CheckCircle2, Download, ExternalLink, ImageIcon, Film, User, History,
  Loader2, RefreshCw, Scissors, Sparkles, Trash2, Wand2, UploadCloud, X, Edit3, ImagePlus, FolderInput,
  RotateCcw, LifeBuoy
} from 'lucide-vue-next'
import { libraryFileUrl, saveFileToDisk, deleteLibraryItem, listLibrary, extractImagePrompt } from '../api/media'
import {
  fetchGenerateStatus, fetchGenerationJob, submitGeneration, fetchCharacters, saveCharacter, removeCharacter,
  fetchWorkflows, fetchWorkflowRequirements, importWorkflow, removeWorkflow,
  fetchGenerationJobs, cancelGenerationJob, retryGenerationJob, reconcileGenerationJob,
  clearFinishedGenerationJobs, replayGeneration
} from '../api/generate'
import { loadSettings, saveSetting } from '../api/settings'

const IMAGE_PRESETS = [
  { value: '768x768', label: '方图 768×768' }, { value: '1024x1024', label: '高清 1024×1024' },
  { value: '768x512', label: '横幅 768×512' }, { value: '512x768', label: '竖幅 512×768' },
  // 保脸/全身照建议用竖幅高清：方图里人物只占中间一条，脸会被压到几十像素，生成出来必然不像
  { value: '832x1216', label: '竖幅 832×1216' }, { value: '1024x1536', label: '竖幅高清 1024×1536' },
]
const VIDEO_PRESETS = [
  { value: '640x384', label: '横屏 640×384' }, { value: '384x640', label: '竖屏 384×640' },
]
const FRAME_OPTIONS = [
  { value: 25, label: '约 1 秒（25 帧）' }, { value: 49, label: '约 2 秒（49 帧）' }, { value: 73, label: '约 3 秒（73 帧）' },
]
const SEGMENT_OPTIONS = [
  { value: 0, label: '自动判断' }, { value: 1, label: '1 段' }, { value: 2, label: '2 段' },
  { value: 3, label: '3 段' }, { value: 4, label: '4 段' }, { value: 6, label: '6 段' },
]

const text = ref('')
const negativeText = ref('')
const savedNegatives = ref([])
const mode = ref('image')
const segmentLimit = ref(0)
const imagePreset = ref('768x768')
const videoPreset = ref('640x384')
const videoFrames = ref(25)
const projectName = ref('')

// 批量修改分类状态
const showCategoryModal = ref(false)
const batchCategoryName = ref('')
const isMovingCategory = ref(false)

// 参考图相关
const refImageName = ref('')
const refImagePreview = ref('')
const uploading = ref(false)
const denoise = ref(0.6)
// 保脸模式：参考图只提供脸，构图交给提示词（需要 ComfyUI-ReActor）
const faceSwap = ref(false)

// 工作流：'' 表示走内置流程，否则为具体工作流 id
const workflows = ref([])
const workflowId = ref('')
const workflowLoading = ref(false)
const importingWorkflow = ref(false)
// 选中工作流后后端返回的输入需求（必填项、缺失模型）
const workflowRequirement = ref(null)
const requirementLoading = ref(false)

const statusInfo = ref(null)
const statusLoading = ref(false)
const segments = ref([])
const error = ref('')
const submitting = ref(false)
const job = ref(null)
const selectedItems = ref([])
const isDeleting = ref(false)
const showNegativeModal = ref(false)
const jumpPage = ref('')

// ================= 五维模块化提示词库 =================
const activePromptTab = ref('character') // character / action / scene / style / lighting
const tabLabels = { character: '角色', action: '动作', scene: '场景', style: '风格', lighting: '光影' }

const promptLibraries = ref({
  character: [],
  action: [],
  scene: [],
  style: [],
  lighting: []
})

const selectedModules = ref({
  character: [], // 角色依然保留最多选2个的逻辑
  action: null,
  scene: null,
  style: null,
  lighting: null
})

// 角色库专用的操作变量
const showAddCharModal = ref(false)
const editingCharId = ref(null)
const newCharName = ref('')
const newCharAvatar = ref('')
const newCharDesc = ref('')
const newCharNegativeDesc = ref('')
const newCharGender = ref('')
// 保存状态：saving 时禁用按钮，notice 只放“保存失败”这类必须留在弹窗里的提示
const charSaving = ref(false)
const charNotice = ref('')
// 轻提示：保存成功 / 服务端不可用时短暂显示在词库下方
const toastText = ref('')
let toastTimer = null

function showToast(message) {
  toastText.value = message
  if (toastTimer) clearTimeout(toastTimer)
  toastTimer = setTimeout(() => { toastText.value = '' }, 5000)
}

// 通用新增词条弹窗（动作、场景等）
const showAddModuleModal = ref(false)
const editingModuleId = ref(null) // 为空代表新增，有值代表编辑
const newModuleText = ref('')     // 统一的批量输入框文本
const moduleSaving = ref(false)   // 保存中禁用按钮
const moduleNotice = ref('')      // 保存失败的提示（留在弹窗里，不自动消失）

// 图片解析状态
const isExtractingPrompt = ref(false)
const showPromptModal = ref(false)
const promptImagePreview = ref('')
const promptText = ref('')
const promptSource = ref('')
const promptMessage = ref('')

// 历史与分页
const allHistoryItems = ref([])
const currentCategory = ref('全部')
const currentPage = ref(1)
const PAGE_SIZE = 10

// 多任务队列
const activeJobsList = ref([])
const pollTimers = {}

const modeReady = computed(() => statusInfo.value?.available ? (mode.value === 'video' ? statusInfo.value.videoReady : statusInfo.value.imageReady) : false)
const isJobActive = (task) => task?.status === 'running' || task?.status === 'queued'
/** 任务状态展示文案，排队中顺带显示前面还有几个 */
function jobStatusLabel(task) {
  if (!task) return ''
  if (task.status === 'queued') return task.queuePosition > 0 ? `排队中（前 ${task.queuePosition} 个）` : '排队中'
  if (task.status === 'running') return '生成中'
  if (task.status === 'done') return '已完成'
  if (task.status === 'partial') return '部分完成'
  if (task.status === 'cancelled') return '已取消'
  return '失败'
}
const running = computed(() => activeJobsList.value.some(isJobActive))
const progress = computed(() => job.value?.total ? Math.round(((job.value.completed + job.value.failed) / job.value.total) * 100) : 0)

const liveItems = computed(() => job.value?.items || [])
const liveDoneCount = computed(() => liveItems.value.filter(i => i.status === 'done' && i.name).length)
/** 当前正在生成的那一段（后端会把正在跑的段标成 running） */
const runningItem = computed(() => liveItems.value.find(item => item.status === 'running') || null)
function liveItemUrl(item) {
  if (item.name) {
    const kind = item.kind || (job.value?.mode === 'video' ? 'video' : 'image')
    return libraryFileUrl(kind, item.name)
  }
  return item.fileUrl || ''
}

// 角色提示语提示
const characterHint = computed(() => {
  const count = selectedModules.value.character.length
  if (count === 0) return '仅使用输入文本'
  return `已选 ${count} 个角色：${selectedModules.value.character.map(c => c.name).join(' + ')}`
})
function clearCharacterSelection() { selectedModules.value.character = [] }

// 只靠已选模块也能出图：选了角色 + 动作时，输入框允许留空
const canGenerateFromModules = computed(() => selectedModules.value.character.length > 0 && !!selectedModules.value.action)

const categories = computed(() => {
  const cats = new Set()
  allHistoryItems.value.forEach(item => {
    const parts = item.name.split('_')
    if (parts.length > 1 && parts[0] !== 'gen') cats.add(parts[0])
    else cats.add('未分类')
  })
  return ['全部', ...Array.from(cats)]
})

const filteredItems = computed(() => {
  if (currentCategory.value === '全部') return allHistoryItems.value
  return allHistoryItems.value.filter(item => {
    const prefix = item.name.split('_')[0]
    if (currentCategory.value === '未分类') return prefix === 'gen' || !item.name.includes('_')
    return prefix === currentCategory.value
  })
})

const paginatedItems = computed(() => {
  const start = (currentPage.value - 1) * PAGE_SIZE
  return filteredItems.value.slice(start, start + PAGE_SIZE)
})
const totalPages = computed(() => Math.ceil(filteredItems.value.length / PAGE_SIZE))

// ================= 核心生命周期 =================
onMounted(() => {
  loadStatus();
  loadHistory();
  // 刷新页面后把服务端的任务列表拉回来：排队中 / 生成中的任务不会凭空消失
  restoreJobs();
  // 词库、负面词、角色全部从服务端读取（本地数据只在启动时做一次性迁移）
  loadLibrariesFromServer();
  loadWorkflows();
  // 用捕获阶段监听：即使输入框等内部元素阻止冒泡，也能收到粘贴
  document.addEventListener('paste', handlePaste, true)
})

onUnmounted(() => {
  document.removeEventListener('paste', handlePaste, true)
  Object.values(pollTimers).forEach(timer => clearInterval(timer))
  if (toastTimer) clearTimeout(toastTimer)
})

// ================= 数据加载与存储 =================
/** 服务端还没有词库时使用的默认词条 */
const DEFAULT_LIBRARIES = {
  action: [{ id: 'a1', name: '站姿', prompt: 'standing gracefully' }],
  scene: [{ id: 's1', name: '纯色背景', prompt: 'simple background' }],
  style: [{ id: 'st1', name: '写实', prompt: 'photorealistic, 8k, raw photo' }],
  lighting: [{ id: 'l1', name: '自然光', prompt: 'natural lighting' }],
}
const OTHER_DIMENSIONS = ['action', 'scene', 'style', 'lighting']

/**
 * 读取服务端词库与负面词。
 * localStorage 里的历史数据已在 api/settings.js 启动时一次性迁移过去，这里不再读本地。
 */
async function loadLibrariesFromServer() {
  try {
    const settings = await loadSettings()
    applyPromptLibraries(settings?.prompt_libraries)
    savedNegatives.value = Array.isArray(settings?.negatives) ? settings.negatives : []
    // 服务端还没有词库：把默认词条写过去，之后的新增 / 编辑才有落点
    if (!settings?.prompt_libraries) {
      await saveOtherLibraries({ silent: true })
    }
  } catch (err) {
    console.warn('词库读取失败：', err)
    applyPromptLibraries(null)
    showToast('⚠ 词库服务不可用（novel-service 8089），当前展示默认词条')
  }
  // 角色走专门的接口，失败时内部已兜底
  syncCharactersFromServer()
}

/** 用服务端返回的词库刷新四维；服务端没给的维度退回默认词条 */
function applyPromptLibraries(data) {
  for (const dim of OTHER_DIMENSIONS) {
    if (data && Array.isArray(data[dim])) {
      promptLibraries.value[dim] = data[dim]
    } else if (data) {
      // 服务端有词库但缺这个维度：说明用户清空过，保持空列表
      promptLibraries.value[dim] = []
    } else {
      promptLibraries.value[dim] = DEFAULT_LIBRARIES[dim].map(item => ({ ...item }))
    }
  }
}

/** 四维词库保存到服务端 */
async function saveOtherLibraries(options = {}) {
  const data = {}
  for (const dim of OTHER_DIMENSIONS) {
    data[dim] = promptLibraries.value[dim]
  }
  try {
    await saveSetting('prompt_libraries', data)
    return true
  } catch (err) {
    console.warn('词库保存到服务端失败：', err)
    if (!options.silent) {
      showToast(`⚠ 词库保存失败：${err?.message || '服务端不可用'}（本次修改未保存）`)
    }
    return false
  }
}

// 通用选择词条
function toggleModuleSelection(type, item) {
  if (type === 'character') {
    // 角色逻辑：多选，最多 2 个
    const exists = selectedModules.value.character.some(c => c.id === item.id)
    if (exists) {
      selectedModules.value.character = selectedModules.value.character.filter(c => c.id !== item.id)
      return
    }
    if (selectedModules.value.character.length >= 2) {
      alert('最多只能同时选择两个角色进行融合！')
      return
    }
    selectedModules.value.character = [...selectedModules.value.character, item]
  } else {
    // 其他维度逻辑：单选
    if (selectedModules.value[type]?.id === item.id) {
      selectedModules.value[type] = null
    } else {
      selectedModules.value[type] = item
    }
  }
}

function isItemSelected(type, item) {
  if (type === 'character') {
    return selectedModules.value.character.some(c => c.id === item.id)
  }
  return selectedModules.value[type]?.id === item.id
}

// 打开新增弹窗（清空状态）
function openAddCurrentModal() {
  moduleNotice.value = ''
  if (activePromptTab.value === 'character') {
    openAddCharModal()
  } else {
    editingModuleId.value = null
    newModuleText.value = ''
    showAddModuleModal.value = true
  }
}

// 保存通用词条
// 打开编辑弹窗（回填数据）
function openEditModuleModal(item, event) {
  event.stopPropagation()
  moduleNotice.value = ''
  editingModuleId.value = item.id
  newModuleText.value = `${item.name} | ${item.prompt}`
  showAddModuleModal.value = true
}

// 保存逻辑（支持批量新增与编辑）
async function saveNewModule() {
  const rawText = newModuleText.value.trim()
  if (!rawText) { alert('内容不能为空！'); return }

  const dim = activePromptTab.value
  const lib = promptLibraries.value[dim]
  // 先留一份快照：写服务端失败时回滚，避免界面显示已新增、刷新后又消失
  const backup = lib.map(item => ({ ...item }))
  moduleNotice.value = ''

  if (editingModuleId.value) {
    // 编辑模式
    const index = lib.findIndex(i => i.id === editingModuleId.value)
    if (index > -1) {
      const [namePart, ...promptParts] = rawText.split('|')
      lib[index].name = namePart.trim()
      lib[index].prompt = promptParts.join('|').trim() || namePart.trim()
    }
  } else {
    // 批量新增模式
    const blocks = rawText.split(/\s*[-－—]{3,}\s*/).filter(b => b.trim() !== '')
    blocks.forEach(block => {
      const [namePart, ...promptParts] = block.split('|')
      const name = namePart.trim()
      const prompt = promptParts.join('|').trim() || name
      if (name && prompt) {
        lib.push({ id: 'mod_' + Date.now() + Math.random().toString(36).slice(2, 6), name, prompt })
      }
    })
  }

  moduleSaving.value = true
  const ok = await saveOtherLibraries()
  moduleSaving.value = false
  if (!ok) {
    // 服务端没写成功：撤销本次修改，并留在弹窗里让用户看到原因
    promptLibraries.value[dim] = backup
    moduleNotice.value = '保存失败，未写入服务端（本次修改已撤销）。请确认 novel-service 已启动后重试。'
    return
  }
  showAddModuleModal.value = false
  showToast(`✅ 已保存到服务端：${tabLabels[dim]}词库`)
}



// 编辑/删除通用词条
async function deleteModuleItem(item, event) {
  event.stopPropagation()
  if (!confirm(`确定要删除「${item.name}」吗？`)) return
  const dim = activePromptTab.value
  const lib = promptLibraries.value[dim]
  const backup = lib.map(i => ({ ...i }))
  promptLibraries.value[dim] = lib.filter(i => i.id !== item.id)
  const ok = await saveOtherLibraries()
  if (!ok) {
    // 删除没写进服务端：恢复列表，避免刷新后又“复活”
    promptLibraries.value[dim] = backup
    return
  }
  // 如果正在被选中，顺便清空
  if (selectedModules.value[dim]?.id === item.id) {
    selectedModules.value[dim] = null
  }
}

// ================= 图片解析 / 角色相关 =================
// (保留你原有的角色相关函数 openAddModal, openEditModal, handleAvatarUpload, saveNewCharacter, deleteCustomCharacter, syncGenderFromDescription, charPrefix, charDescription 等等)
function openAddCharModal() {
  editingCharId.value = null
  newCharName.value = ''
  newCharAvatar.value = ''
  newCharDesc.value = ''
  newCharNegativeDesc.value = ''
  newCharGender.value = ''
  showAddCharModal.value = true
}

function openEditModal(char, event) {
  event.stopPropagation()
  editingCharId.value = char.id
  newCharName.value = char.name
  newCharAvatar.value = char.avatar
  newCharDesc.value = char.description
  newCharNegativeDesc.value = char.negativeDescription || ''
  newCharGender.value = char.gender || ''
  showAddCharModal.value = true
}

function handleAvatarUpload(event) {
  const file = event.target.files[0]
  if (!file) return
  const reader = new FileReader()
  reader.onload = (e) => { newCharAvatar.value = e.target.result }
  reader.readAsDataURL(file)
}

/** 是否为可编辑 / 删除的自定义角色（预设角色由后端内置，不允许改删） */
function isCustomCharacter(item) {
  if (!item) return false
  if (typeof item.custom === 'boolean') return item.custom
  return String(item.id || '').startsWith('custom_')
}

/** 关闭角色弹窗并清空表单 */
function closeCharModal() {
  showAddCharModal.value = false
  editingCharId.value = null
  newCharName.value = ''
  newCharAvatar.value = ''
  newCharDesc.value = ''
  newCharNegativeDesc.value = ''
  newCharGender.value = ''
  charNotice.value = ''
}

/**
 * 头像压缩：上传的通常是原图 base64，直接存会把设置文件撑爆。
 * 超过 120KB 的 data 图片统一缩到 320px、转 JPEG。
 */
async function shrinkAvatar(dataUrl) {
  if (!dataUrl || typeof dataUrl !== 'string' || !dataUrl.startsWith('data:image/')) return dataUrl
  if (dataUrl.startsWith('data:image/svg')) return dataUrl
  if (dataUrl.length <= 120 * 1024) return dataUrl
  try {
    const img = await new Promise((resolve, reject) => {
      const el = new Image()
      el.onload = () => resolve(el)
      el.onerror = () => reject(new Error('头像加载失败'))
      el.src = dataUrl
    })
    const width = img.naturalWidth || img.width
    const height = img.naturalHeight || img.height
    if (!width || !height) return dataUrl
    const scale = Math.min(1, 320 / Math.max(width, height))
    if (scale >= 1) return dataUrl
    const canvas = document.createElement('canvas')
    canvas.width = Math.max(1, Math.round(width * scale))
    canvas.height = Math.max(1, Math.round(height * scale))
    canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height)
    const out = canvas.toDataURL('image/jpeg', 0.85)
    return out.length < dataUrl.length ? out : dataUrl
  } catch (err) {
    console.warn('头像压缩失败，使用原图：', err)
    return dataUrl
  }
}

/** 用新的角色列表替换，并把已选中的角色重新指向新对象，避免引用失效 */
function applyCharacterLibrary(list) {
  promptLibraries.value.character = Array.isArray(list) ? list : []
  if (selectedModules.value && Array.isArray(selectedModules.value.character)) {
    selectedModules.value.character = selectedModules.value.character
        .map(c => promptLibraries.value.character.find(item => item.id === c.id))
        .filter(Boolean)
  }
}

/**
 * 一次性迁移：老版本只存在浏览器 localStorage 里的自定义角色。
 * 迁移到服务端后不再读写本地（失败时保留在列表里，不丢数据）。
 */
function readLegacyCharacters() {
  try {
    const raw = localStorage.getItem('custom_characters')
    if (!raw) return []
    const parsed = JSON.parse(raw)
    if (!Array.isArray(parsed)) return []
    return parsed.filter(item => item && item.id && item.name && item.description
        && String(item.id).startsWith('custom_'))
  } catch (err) {
    console.warn('读取本地历史角色失败：', err)
    return []
  }
}

/**
 * 角色列表以服务端为准：预设角色 + 已保存的自定义角色。
 * 服务端没启动期间新增的角色（以及老版本存在本地的角色）会补传上去，避免看起来“消失”。
 */
async function syncCharactersFromServer() {
  let remote
  try {
    remote = await fetchCharacters()
  } catch (err) {
    console.warn('角色接口不可用，沿用当前列表：', err)
    return
  }
  if (!Array.isArray(remote)) return

  const local = Array.isArray(promptLibraries.value.character) ? promptLibraries.value.character : []
  const remoteIds = new Set(remote.map(c => c.id))

  // 去重后补传：内存里的角色 + 老版本停留在 localStorage 的角色
  const pending = new Map()
  for (const item of [...readLegacyCharacters(), ...local]) {
    if (!item || !item.id || remoteIds.has(item.id)) continue
    pending.set(item.id, item)
  }

  for (const item of pending.values()) {
    try {
      const saved = await saveCharacter(item)
      if (saved && saved.id) {
        remote.push(saved)
        remoteIds.add(saved.id)
      }
    } catch (err) {
      console.warn(`角色「${item.name}」同步到服务端失败，已保留在列表中：`, err)
      remote.push(item)
    }
  }

  applyCharacterLibrary(remote)
}

/** 保存角色：服务端落盘是唯一可信结果，失败时明确提示而不是静默关掉弹窗 */
async function saveNewCharacter() {
  charNotice.value = ''
  if (!newCharName.value.trim() || !newCharDesc.value.trim()) {
    alert('名字和描述不能为空！')
    return
  }
  if (charSaving.value) return
  charSaving.value = true

  try {
    if (!Array.isArray(promptLibraries.value.character)) {
      promptLibraries.value.character = []
    }

    const payload = {
      id: editingCharId.value || ('custom_' + Date.now() + Math.random().toString(36).slice(2, 6)),
      name: newCharName.value.trim(),
      avatar: await shrinkAvatar(newCharAvatar.value),
      description: newCharDesc.value.trim(),
      negativeDescription: newCharNegativeDesc.value.trim(),
      gender: newCharGender.value || ''
    }
    if (!payload.avatar) {
      payload.avatar = 'https://api.dicebear.com/7.x/avataaars/svg?seed=' + encodeURIComponent(payload.name)
    }

    const lib = promptLibraries.value.character
    const index = lib.findIndex(c => c.id === payload.id)

    let saved = null
    let serverError = null
    try {
      saved = await saveCharacter(payload)
    } catch (err) {
      serverError = err
    }

    const merged = { ...(index > -1 ? lib[index] : {}), ...(saved || payload) }
    if (index > -1) lib.splice(index, 1, merged)
    else lib.unshift(merged)
    applyCharacterLibrary([...lib])

    if (saved) {
      activePromptTab.value = 'character'
      closeCharModal()
      showToast('✅ 角色已保存到服务端，刷新 / 换浏览器都不会丢')
    } else if (serverError) {
      // 服务端不可用时不假装成功：弹窗保持打开，把原因写给用户看
      charNotice.value = `保存失败：${serverError.message || '服务端不可用'}。当前角色仅在内存中，刷新后会丢失。`
    }
  } catch (err) {
    console.error('保存角色时发生异常：', err)
    charNotice.value = `保存失败：${err.message || '未知错误'}`
  } finally {
    charSaving.value = false
  }
}

/** 删除角色：服务端删除成功才算真正删除（预设角色由后端记录隐藏） */
async function deleteCustomCharacter(char, event) {
  event.stopPropagation()
  const preset = !isCustomCharacter(char)
  const tip = preset
    ? `确定要删除预设角色「${char.name}」吗？删除后不再出现在列表里。`
    : `确定要删除角色「${char.name}」吗？`
  if (!confirm(tip)) return

  let serverOk = true
  try {
    await removeCharacter(char.id)
  } catch (err) {
    serverOk = false
    console.warn('角色服务端删除失败：', err)
  }

  applyCharacterLibrary(promptLibraries.value.character.filter(c => c.id !== char.id))

  if (serverOk) {
    showToast('✅ 角色已删除')
  } else {
    showToast('⚠ 服务端删除失败，仅从当前列表移除，刷新后可能重新出现')
  }
}

/** 识别性别相关 */
function detectGender(text) {
  const value = text || ''
  if (/\b(1girl|female|woman|girl)\b/i.test(value)) return 'female'
  if (/\b(1boy|male|man|boy)\b/i.test(value)) return 'male'
  return ''
}
function syncGenderFromDescription() {
  const detected = detectGender(newCharDesc.value)
  newCharGender.value = detected
  if (detected === 'female' && !/^\s*1girl/i.test(newCharDesc.value)) newCharDesc.value = '1girl, female, ' + newCharDesc.value
  else if (detected === 'male' && !/^\s*1boy/i.test(newCharDesc.value)) newCharDesc.value = '1boy, male, ' + newCharDesc.value
}
function charPrefix(char) {
  const desc = char.description || ''
  const gender = char.gender || detectGender(desc)
  if (!gender) return ''
  if (gender === 'female' && /^\s*1girl/i.test(desc)) return ''
  if (gender === 'male' && /^\s*1boy/i.test(desc)) return ''
  return gender === 'female' ? '1girl, female, ' : '1boy, male, '
}
/**
 * 规整提示词：去掉空段与多余逗号。
 * 模块拼接时每段后面都带 ", "，输入框留空会留下结尾逗号和连续逗号。
 */
function cleanPrompt(value) {
  return (value || '')
    .split(/[,，]/)
    .map(part => part.trim())
    .filter(Boolean)
    .join(', ')
}

function charDescription(char) {
  const desc = char.description || ''
  const gender = char.gender || detectGender(desc)
  if (gender === 'female') return desc.replace(/^\s*1boy\s*,\s*male\s*,\s*/i, '')
  if (gender === 'male') return desc.replace(/^\s*1girl\s*,\s*female\s*,\s*/i, '')
  return desc
}

// ================= 工作流导入 / 选择 =================
const selectedWorkflow = computed(() => workflows.value.find(item => item.id === workflowId.value) || null)
const localWorkflows = computed(() => workflows.value.filter(item => item.source === 'local'))
const comfyWorkflows = computed(() => workflows.value.filter(item => item.source !== 'local'))

// 选中工作流后后端解析出的需求：字段来自工作流转换后的接口图，工作流里没有的东西就不显示
const requirementFields = computed(() => workflowRequirement.value?.fields || [])
const requirementKeys = computed(() => new Set(requirementFields.value.map(field => field.key)))
const reqNeedsImage = computed(() => requirementKeys.value.has('image') || !!selectedWorkflow.value?.needsImage)
const reqHasSize = computed(() => requirementKeys.value.has('width') && requirementKeys.value.has('height'))
const reqHasDenoise = computed(() => requirementKeys.value.has('denoise'))
const reqHasFrames = computed(() => requirementKeys.value.has('frames'))
const reqNotes = computed(() => workflowRequirement.value?.notes || [])
const reqMissingModels = computed(() => workflowRequirement.value?.missingModels || [])
const reqSummary = computed(() => requirementFields.value.map(field => field.label).join('、'))
const reqFixedSize = computed(() => !!workflowRequirement.value && !reqHasSize.value)

async function loadWorkflowRequirement() {
  const id = workflowId.value
  workflowRequirement.value = null
  if (!id) return
  requirementLoading.value = true
  try {
    const data = await fetchWorkflowRequirements(id)
    if (workflowId.value !== id) return
    workflowRequirement.value = data
    applyRequirementDefaults(data)
  } catch (err) {
    console.warn('读取工作流需求失败：', err)
  } finally {
    if (workflowId.value === id) requirementLoading.value = false
  }
}

/** 用工作流自带的默认值初始化界面（尺寸 / 重绘幅度 / 帧数） */
function applyRequirementDefaults(data) {
  const fields = data?.fields || []
  const denoiseField = fields.find(field => field.key === 'denoise')
  if (typeof denoiseField?.defaultValue === 'number') denoise.value = denoiseField.defaultValue
  const width = fields.find(field => field.key === 'width')?.defaultValue
  const height = fields.find(field => field.key === 'height')?.defaultValue
  if (width && height) {
    const preset = `${width}x${height}`
    if (IMAGE_PRESETS.some(item => item.value === preset)) imagePreset.value = preset
  }
  const frames = fields.find(field => field.key === 'frames')?.defaultValue
  if (frames && FRAME_OPTIONS.some(item => item.value === frames)) videoFrames.value = frames
}

watch(workflowId, loadWorkflowRequirement)

async function loadWorkflows() {
  workflowLoading.value = true
  try {
    const list = await fetchWorkflows()
    workflows.value = Array.isArray(list) ? list : []
    // 选中的工作流被删掉时回退到默认
    if (workflowId.value && !workflows.value.some(item => item.id === workflowId.value)) {
      workflowId.value = ''
    }
  } catch (err) {
    console.warn('工作流列表读取失败：', err)
    workflows.value = []
  } finally {
    workflowLoading.value = false
  }
}

/** 导入 ComfyUI 导出的工作流 JSON（可多选）：只保存到服务端，不自动选中；同名文件直接覆盖 */
async function handleWorkflowFile(event) {
  const files = Array.from(event.target.files || [])
  event.target.value = ''
  if (!files.length) return
  // 用来提示哪些是覆盖（后端按去掉 .json 的文件名落盘）
  const existed = new Set(localWorkflows.value.map(item => item.name))
  importingWorkflow.value = true
  let saved = 0
  let overwritten = 0
  const failed = []
  try {
    for (const file of files) {
      try {
        const raw = await file.text()
        let parsed
        try {
          parsed = JSON.parse(raw)
        } catch (err) {
          throw new Error('不是合法的 JSON 文件')
        }
        await importWorkflow({ name: file.name, workflow: parsed })
        const base = file.name.replace(/\.json$/i, '').trim()
        if (existed.has(base)) overwritten++
        existed.add(base)
        saved++
      } catch (err) {
        failed.push(`${file.name}：${err.message || '导入失败'}`)
      }
    }
    await loadWorkflows()
    if (saved > 0) {
      const extra = overwritten ? `，其中 ${overwritten} 个同名文件已覆盖` : ''
      const failTip = failed.length ? `，${failed.length} 个失败（${failed.join('；')}）` : ''
      showToast(`✅ 已导入 ${saved} 个工作流${extra}${failTip}`)
    } else {
      showToast(`⚠ 导入失败：${failed.join('；') || '未知错误'}`)
    }
  } finally {
    importingWorkflow.value = false
  }
}

/** 只删页面导入的工作流（source=local） */
async function deleteWorkflowItem(item, event) {
  event.preventDefault()
  event.stopPropagation()
  if (!confirm(`确定删除导入的工作流「${item.name}」吗？`)) return
  try {
    await removeWorkflow(item.id)
    if (workflowId.value === item.id) workflowId.value = ''
    await loadWorkflows()
    showToast('✅ 工作流已删除')
  } catch (err) {
    showToast(`⚠ 删除失败：${err.message || '未知错误'}`)
  }
}

function switchMode(next) {
  mode.value = next
  if (next === 'video') faceSwap.value = false
  // 工作流本身需要参考图时，切换模式不要清掉已经上传的图
  if (!reqNeedsImage.value) clearRefImage()
}

// ================= 生成逻辑 =================
async function handleGenerate() {
  error.value = ''
  // 选了角色 + 动作时允许输入框留空，用模块拼提示词
  if (!text.value.trim() && !canGenerateFromModules.value) {
    error.value = '请先粘贴要生成的内容，或选择「角色 + 动作」后直接生成'
    return
  }
  if (statusInfo.value && !modeReady.value) { error.value = '本机 ComfyUI 没有可用的生成模型'; return }
  if (reqMissingModels.value.length) {
    error.value = `工作流「${selectedWorkflow.value?.name || ''}」在本机缺少模型：${reqMissingModels.value.join('、')}`
    return
  }
  if (mode.value === 'image2image' && !refImageName.value) { error.value = '请先上传一张参考图'; return }
  if (faceSwap.value && !refImageName.value) { error.value = '保脸模式需要先上传一张脸部参考图'; return }
  if (reqNeedsImage.value && !refImageName.value) {
    error.value = `工作流「${selectedWorkflow.value?.name || ''}」需要参考图，请上传一张图片`
    return
  }

  handleSplit()
  await new Promise(resolve => setTimeout(resolve, 50))
  submitting.value = true

  try {
    const preset = mode.value === 'video' ? videoPreset.value : imagePreset.value
    const [w, h] = preset.split('x').map(Number)
    const finalSegments = segments.value.length > 0 ? segments.value.length : 1

    // 👇 核心升级：五维模块化智能拼接
    let globalPrefix = ""
    if (selectedModules.value.style) globalPrefix += selectedModules.value.style.prompt + ", "
    if (selectedModules.value.lighting) globalPrefix += selectedModules.value.lighting.prompt + ", "
    if (selectedModules.value.scene) globalPrefix += selectedModules.value.scene.prompt + ", "

    const pickedChars = selectedModules.value.character
    let charPrompt = ""
    let fusionNegative = ""
    // 双人模式下，角色外貌单独通过 characterPrompts 传给后端做区域控制；全局文本只保留场景/动作
    let characterPrompts = []
    // 角色性别加权 token：用 (1boy:1.3) / (1girl:1.3) 强制性别锚点，权重越高越不容易串扰
    const genderToken = (c) => {
      const g = c.gender || detectGender(c.description || '')
      if (g === 'female') return '(1girl:1.3)'
      if (g === 'male') return '(1boy:1.3)'
      return '(1person:1.3)'
    }
    if (pickedChars.length === 1) {
      charPrompt = charPrefix(pickedChars[0]) + charDescription(pickedChars[0]) + ', '
    } else if (pickedChars.length === 2) {
      const firstDesc = charDescription(pickedChars[0])
      const secondDesc = charDescription(pickedChars[1])
      // 严格物理隔离句式：两人外貌用 wearing 锁死，并通过括号+权重彻底切开，避免特征串扰
      characterPrompts = [
        `${genderToken(pickedChars[0])} wearing ${firstDesc}`,
        `${genderToken(pickedChars[1])} wearing ${secondDesc}`,
      ]
      // 全局文本不再用 and 把两人连在一起，只声明"同一场景"，动作由用户输入决定
      charPrompt = `two characters in one scene, `
      // 防分屏 + 防特征融合 + 防服装串扰的强力负面词
      fusionNegative = 'split screen, two panels, collage, multiple views, border, divided, separate, alone, duplicate face, twins, fused characters, mixed clothing, clothes swapping, male with female clothes, female with male clothes, character bleeding, two heads on one body, morphing, bad anatomy, merged faces, gender confusion'
    }
    globalPrefix += charPrompt

    if (selectedModules.value.action) globalPrefix += selectedModules.value.action.prompt + ", "

    // 兜底体验：用户没选风格时自动补高画质保底词，避免只输入“一只猫”出低清图
    const qualitySuffix = selectedModules.value.style ? '' : 'masterpiece, best quality, highly detailed, '

    const charNegative = pickedChars.map(c => c.negativeDescription).filter(Boolean).join(', ')
    const hasInteraction = /interact|together|hug|holding hands|hand in hand|embrac|kiss|dance|talking|facing|looking at|stand(ing)? (next to|side by side)|sit(ting)? (next to|together)/i

    // 输入框留空时（仅用角色 + 动作），也合成一段提示词
    const promptSegments = segments.value.length > 0 ? segments.value : [{ positive: '', negative: '' }]

    const finalText = promptSegments.map(seg => {
      // 双人模式下用户没写任何互动词时，补一段亲密互动引导，避免两人各做各的
      const interactionPrefix = pickedChars.length === 2 && !hasInteraction.test(seg.positive)
          ? 'standing close together, interacting naturally, ' : ''
      // 用户的动作描述（seg.positive）放在两人外貌之后，作为全局动作指令
      const fullPositive = cleanPrompt(globalPrefix + qualitySuffix + interactionPrefix + seg.positive)
      const combinedNeg = [seg.negative, charNegative, fusionNegative, negativeText.value].filter(Boolean).join(', ')
      if (combinedNeg) return `${fullPositive} [负面: ${cleanPrompt(combinedNeg)}]`
      return fullPositive
    }).join('\n\n')

    const finalNegativeText = [negativeText.value, fusionNegative].filter(Boolean).join(', ')

    // 工作流自己决定读哪些输入：工作流里没有的项（尺寸 / 重绘幅度 / 帧数）就不传，
    // 否则界面上的设置看着生效、实际被忽略。
    const sendSize = !workflowRequirement.value || reqHasSize.value
    const sendFrames = (mode.value === 'video' || reqHasFrames.value) ? videoFrames.value : 0
    const sendRefImage = (mode.value === 'image2image' || reqNeedsImage.value || faceSwap.value) ? (refImageName.value || null) : null
    const sendDenoise = (mode.value === 'image2image' || reqHasDenoise.value) ? denoise.value : null

    const data = await submitGeneration({
      text: finalText,
      mode: mode.value === 'video' ? 'video' : 'image',
      segments: finalSegments,
      width: sendSize ? w : 0,
      height: sendSize ? h : 0,
      frames: sendFrames,
      projectName: projectName.value,
      refImage: sendRefImage,
      denoise: sendDenoise,
      negativeText: finalNegativeText,
      characterPrompts: characterPrompts.length === 2 ? characterPrompts : null,
      // 保脸模式：按提示词重新构图，再用参考图的脸替换
      faceSwap: faceSwap.value,
      // 不选工作流时不传，后端走内置流程
      workflow: workflowId.value || undefined
    })

    const task = { ...data, status: isJobActive(data) ? data.status : 'running' }
    activeJobsList.value = [task, ...activeJobsList.value.filter(t => t.id !== task.id)]
    selectedItems.value = []
    if (!job.value || !isJobActive(job.value)) job.value = task
    startPolling(task.id)
  } catch (err) { error.value = err.message || '提交失败' }
  finally { submitting.value = false }
}

// ================= 分割、图片解析、任务队列等辅助逻辑 (保持原样) =================
function handleSplit() {
  const value = text.value.trim()
  if (!value) { segments.value = []; return }
  const rawParts = segmentLimit.value === 1 ? [value] : value.split(/\s*[-－—]{3,}\s*/).filter(p => p.trim() !== '')
  segments.value = rawParts.map(part => {
    const regex = /(?:负面词?|负向词?)\s*[:：]?\s*([\s\S]+)/i
    const match = part.match(regex)
    if (match) {
      const negative = match[1].trim()
      const positive = part.replace(match[0], '').trim()
      if (negative) saveNegativeToHistory(negative)
      return { positive, negative: negative || '' }
    } else {
      return { positive: part.trim(), negative: '' }
    }
  })
}

async function loadStatus() {
  statusLoading.value = true
  try { statusInfo.value = await fetchGenerateStatus() } catch (err) { statusInfo.value = { available: false, message: '连接失败' } } finally { statusLoading.value = false }
}
async function loadHistory() {
  try {
    const images = await listLibrary('image')
    const videos = await listLibrary('video')
    const all = [...images.map(i => ({...i, kind: 'image'})), ...videos.map(v => ({...v, kind: 'video'}))]
    if (all.length > 0) {
      all.sort((a, b) => b.updatedAt - a.updatedAt)
      allHistoryItems.value = all.map((item, index) => ({
        index: index + 1, text: item.description || '暂无提示词', negative: item.negativeDescription || '', status: 'done',
        kind: item.kind, name: item.name, size: item.size,
        // 生成参数快照：有参数才显示「再来一张」
        params: item.params || null
      }))
    }
  } catch (err) { console.error('加载历史失败', err) }
}

async function processImageFile(file) {
  if (!file) return
  refImagePreview.value = URL.createObjectURL(file)
  uploading.value = true
  try {
    const formData = new FormData()
    formData.append('file', file)
    const res = await fetch('/api/media/upload-reference', { method: 'POST', body: formData })
    const data = await res.json().catch(() => null)
    if (res.ok && data?.code === 0 && data.data) {
      refImageName.value = data.data
      showToast('✅ 参考图已就绪')
    } else {
      error.value = `参考图上传失败：${data?.message || ('HTTP ' + res.status)}`
      clearRefImage()
    }
  } catch (err) {
    error.value = `参考图上传失败：${err.message || '网络异常，请确认后端已启动'}`
    clearRefImage()
  } finally { uploading.value = false }
}

async function handleFileUpload(event) {
  const file = event.target.files[0]
  if (!file) return
  await processImageFile(file)
  event.target.value = ''
}

/** 从剪贴板事件里取出图片文件：files 优先，items 兜底（不同浏览器两者只给一个） */
function pastedImageFiles(event) {
  const data = event.clipboardData
  if (!data) return []
  const files = []
  if (data.files && data.files.length) {
    for (const file of data.files) {
      if (file.type && file.type.startsWith('image/')) files.push(file)
    }
  }
  if (files.length === 0 && data.items) {
    for (const item of data.items) {
      if (item.kind === 'file' && item.type && item.type.startsWith('image/')) {
        const file = item.getAsFile()
        if (file) files.push(file)
      }
    }
  }
  return files
}

async function handlePaste(event) {
  const files = pastedImageFiles(event)
  if (files.length === 0) return
  // 图片解析弹窗开着时，粘贴优先用于解析
  if (showPromptModal.value) {
    event.preventDefault()
    await parsePromptFile(files[0])
    return
  }
  // 参考图区域可见时接收粘贴：图生图，或所选工作流要求输入图
  if (mode.value !== 'image2image' && !reqNeedsImage.value) return
  event.preventDefault()
  await processImageFile(files[0])
}

// 有些浏览器（或焦点不在可编辑区域时）不会触发 paste 事件，提供一个按钮直接读剪贴板
const clipboardReading = ref(false)
async function pasteFromClipboard() {
  if (!navigator.clipboard?.read) {
    showToast('当前浏览器不支持读取剪贴板，请直接按 Ctrl+V')
    return
  }
  clipboardReading.value = true
  try {
    const items = await navigator.clipboard.read()
    for (const item of items) {
      const type = item.types.find(t => t.startsWith('image/'))
      if (type) {
        const blob = await item.getType(type)
        const ext = type.split('/')[1] || 'png'
        await processImageFile(new File([blob], `clipboard-${Date.now()}.${ext}`, { type }))
        return
      }
    }
    showToast('剪贴板里没有图片')
  } catch (err) {
    showToast(`读取剪贴板失败：${err.message || '请直接 Ctrl+V 粘贴'}`)
  } finally {
    clipboardReading.value = false
  }
}

function clearRefImage() { refImageName.value = ''; refImagePreview.value = '' }

function viewJob(task) { job.value = task }

/** 刷新页面后恢复任务列表：还在跑的任务继续轮询，不用重新提交 */
async function restoreJobs() {
  try {
    const list = await fetchGenerationJobs()
    if (!Array.isArray(list) || list.length === 0) return
    activeJobsList.value = list
    const active = list.find(isJobActive)
    if (!job.value) job.value = active || list[0]
    list.filter(isJobActive).forEach(task => startPolling(task.id))
  } catch (err) {
    console.warn('恢复任务列表失败', err)
  }
}

/** 清理已结束任务：后端记录一起删掉，否则刷新后又会冒出来 */
async function clearFinishedJobs() {
  try {
    await clearFinishedGenerationJobs()
  } catch (err) {
    showToast(`⚠ 清理失败：${err.message || '未知错误'}`)
  }
  activeJobsList.value = activeJobsList.value.filter(isJobActive)
  if (job.value && !isJobActive(job.value)) job.value = activeJobsList.value[0] || null
}

// 任务操作（取消 / 重试 / 找回）共用一个忙碌标记，避免连点
const jobActionBusy = ref('')

/** 把服务端返回的最新任务同步到列表与进度面板 */
function patchJob(data) {
  if (!data?.id) return
  const index = activeJobsList.value.findIndex(t => t.id === data.id)
  if (index !== -1) activeJobsList.value[index] = { ...data }
  if (job.value?.id === data.id) job.value = { ...data }
  // 取消后任务可能仍在收尾，继续轮询到真正结束
  if (isJobActive(data) && !pollTimers[data.id]) startPolling(data.id)
}

/** 取消任务：排队中的立刻取消；执行中的会中断 ComfyUI 当前这张 */
async function cancelJob(task) {
  if (!task || !isJobActive(task)) return
  jobActionBusy.value = task.id
  try {
    const data = await cancelGenerationJob(task.id)
    patchJob(data)
    showToast('已请求取消，当前这张结束后停止')
  } catch (err) {
    showToast(`⚠ 取消失败：${err.message || '未知错误'}`)
  } finally {
    jobActionBusy.value = ''
  }
}

/** 只重试失败段，已成功的图保留；默认换种子 */
async function retryJobFailed(task, sameSeed = false) {
  if (!task) return
  jobActionBusy.value = task.id
  try {
    const data = await retryGenerationJob(task.id, { newSeed: !sameSeed })
    patchJob(data)
    showToast(sameSeed ? '已按原种子重新排队' : '已换种子重新排队重试失败段')
  } catch (err) {
    showToast(`⚠ 重试失败：${err.message || '未知错误'}`)
  } finally {
    jobActionBusy.value = ''
  }
}

/** 找回：查 ComfyUI 历史记录，把已产出但没下载成功的图补回媒体库 */
async function recoverJob(task) {
  if (!task) return
  jobActionBusy.value = task.id
  try {
    const before = task.completed || 0
    const data = await reconcileGenerationJob(task.id)
    patchJob(data)
    const gained = (data.completed || 0) - before
    showToast(gained > 0 ? `✅ 已找回 ${gained} 张丢失的图` : '没有找到可补回的产物')
    if (gained > 0) { await loadHistory(); currentPage.value = 1 }
  } catch (err) {
    showToast(`⚠ 找回失败：${err.message || '未知错误'}`)
  } finally {
    jobActionBusy.value = ''
  }
}

/** 再来一张：按媒体库里保存的生成参数重新提交，默认换随机种子 */
async function replayItem(item) {
  if (!item?.params) { showToast('这张图没有保存生成参数，无法再来一张'); return }
  try {
    const data = await replayGeneration({ kind: item.kind, name: item.name })
    const task = { ...data }
    activeJobsList.value = [task, ...activeJobsList.value.filter(t => t.id !== task.id)]
    if (!job.value || !isJobActive(job.value)) job.value = task
    startPolling(task.id)
    showToast('已按这张图的参数重新排队（换了随机种子）')
  } catch (err) {
    showToast(`⚠ 再来一张失败：${err.message || '未知错误'}`)
  }
}

function startPolling(id) {
  if (pollTimers[id]) clearInterval(pollTimers[id])
  let misses = 0
  pollTimers[id] = setInterval(async () => {
    try {
      const data = await fetchGenerationJob(id)
      misses = 0
      const index = activeJobsList.value.findIndex(t => t.id === id)
      if (index !== -1) activeJobsList.value[index] = { ...data }
      if (job.value?.id === id) job.value = { ...data }
      if (!isJobActive(data)) {
        clearInterval(pollTimers[id]); delete pollTimers[id]
        if (!activeJobsList.value.some(isJobActive)) {
          setTimeout(async () => { await loadHistory(); currentPage.value = 1 }, 1000)
        }
      }
    } catch (err) {
      const msg = err?.message || ''
      // 服务重启 / 任务过期后后端会返回“任务不存在”，此时不能继续显示“生成中”
      if (/任务不存在|已过期|HTTP 404/.test(msg)) {
        markJobLost(id, '任务已丢失（服务重启或任务过期），请重新点击「开始生成」')
        return
      }
      // 偶发网络抖动：连续失败 3 次（约 6 秒）再判定为失败
      misses += 1
      if (misses >= 3) {
        markJobLost(id, `任务 ${id.slice(0, 6)} 轮询失败：${msg || '网络异常'}`)
      }
    }
  }, 2000)
}

/** 把前端里这个任务标记为失败，避免界面永远停在「生成中」 */
function markJobLost(id, message) {
  if (pollTimers[id]) {
    clearInterval(pollTimers[id])
    delete pollTimers[id]
  }
  const patch = (task) => ({
    ...task,
    status: 'failed',
    message,
    items: (task.items || []).map(item =>
      item.status === 'running' || item.status === 'pending'
        ? { ...item, status: 'failed', error: message }
        : item
    )
  })
  const index = activeJobsList.value.findIndex(t => t.id === id)
  if (index !== -1) activeJobsList.value[index] = patch(activeJobsList.value[index])
  if (job.value?.id === id) job.value = patch(job.value)
  error.value = message
}

// 图片解析相关
function openPromptModal() {
  showPromptModal.value = true
  promptImagePreview.value = ''
  promptText.value = ''
  promptSource.value = ''
  promptMessage.value = ''
}
function handlePromptImage(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (file) parsePromptFile(file)
}
async function parsePromptFile(file) {
  isExtractingPrompt.value = true
  promptMessage.value = ''
  try {
    const { dataUrl, result } = await parseImageFile(file)
    promptImagePreview.value = dataUrl
    promptText.value = (result.prompt || '').trim()
    promptSource.value = result.source || ''
    promptMessage.value = result.message || ''
  } catch (err) {
    promptMessage.value = err.message || '图片解析失败，请稍后重试'
  } finally { isExtractingPrompt.value = false }
}
function readFileAsDataUrl(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onloadend = () => resolve(reader.result)
    reader.onerror = reject
    reader.readAsDataURL(file)
  })
}
async function parseImageFile(file) {
  const [dataUrl, result] = await Promise.all([readFileAsDataUrl(file), extractImagePrompt(file)])
  return { dataUrl, result }
}
function applyPromptAsCharacter() {
  if (!promptText.value.trim()) return
  newCharAvatar.value = promptImagePreview.value
  editingCharId.value = null
  newCharName.value = '角色_' + new Date().getTime().toString().slice(-4)
  newCharDesc.value = promptText.value.trim()
  newCharNegativeDesc.value = ''
  syncGenderFromDescription()
  showPromptModal.value = false
  showAddCharModal.value = true
}
async function handleExtractFromImage(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  isExtractingPrompt.value = true
  try {
    const { dataUrl, result } = await parseImageFile(file)
    newCharAvatar.value = dataUrl
    editingCharId.value = null
    newCharName.value = '角色_' + new Date().getTime().toString().slice(-4)
    newCharDesc.value = (result.prompt || '').trim()
    newCharNegativeDesc.value = ''
    syncGenderFromDescription()
    showAddCharModal.value = true
    if (result.message) alert(result.message)
  } catch (err) {
    alert(err.message || '图片解析失败，请稍后重试')
  } finally { isExtractingPrompt.value = false }
}

// 负面词库管理（数据在服务端设置项 negatives）
async function persistNegatives() {
  try {
    await saveSetting('negatives', savedNegatives.value)
    return true
  } catch (err) {
    console.warn('负面词库保存到服务端失败：', err)
    showToast('⚠ 负面词保存失败：服务端不可用，刷新后可能丢失')
    return false
  }
}

async function saveNegativeToHistory(val) {
  if (!val) return
  const str = val.trim()
  if (!str) return
  if (savedNegatives.value.some(item => item.trim() === str)) return
  savedNegatives.value.unshift(str)
  if (savedNegatives.value.length > 15) savedNegatives.value.pop()
  await persistNegatives()
}
async function removeNegativeFromHistory(val) {
  if (!confirm(`确定要从常用词库中删除「${val}」吗？`)) return
  savedNegatives.value = savedNegatives.value.filter(item => item !== val)
  await persistNegatives()
}
async function clearAllNegatives() {
  if (!confirm('确定要清空所有历史负面词库吗？')) return
  savedNegatives.value = []
  await persistNegatives()
  showNegativeModal.value = false
}
function applySavedNegative(val) { negativeText.value = val }

// 分类、图片操作、分页
function openCategoryModal() {
  if (selectedItems.value.length === 0) return
  batchCategoryName.value = ''
  showCategoryModal.value = true
}
async function handleBatchChangeCategory() {
  if (!batchCategoryName.value.trim()) { alert('请输入新的分类名称'); return }
  isMovingCategory.value = true
  try {
    const res = await fetch('/api/media/library/change-category', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ category: batchCategoryName.value.trim(), files: selectedItems.value })
    })
    const data = await res.json()
    if (data.code === 0) {
      showCategoryModal.value = false; selectedItems.value = []; await loadHistory()
      currentCategory.value = batchCategoryName.value.trim(); currentPage.value = 1
    } else alert('修改分类失败：' + data.message)
  } catch (err) { alert('网络请求失败') } finally { isMovingCategory.value = false }
}

async function setImageAsCharacter(item) {
  editingCharId.value = null
  newCharName.value = '角色_' + new Date().getTime().toString().slice(-4)
  try {
    const response = await fetch(itemUrl(item))
    const blob = await response.blob()
    const reader = new FileReader()
    reader.onloadend = () => {
      newCharAvatar.value = reader.result
      const safeText = item.text || ''
      const splitRegex = /\[(?:负面|负向)词?\s*[:：]\s*([\s\S]+?)\]/
      const match = safeText.match(splitRegex)
      if (match) {
        newCharDesc.value = safeText.replace(match[0], '').trim()
        newCharNegativeDesc.value = match[1].trim()
      } else {
        newCharDesc.value = safeText.trim(); newCharNegativeDesc.value = ''
      }
      syncGenderFromDescription()
      showAddCharModal.value = true
    }
    reader.readAsDataURL(blob)
  } catch (err) {
    newCharAvatar.value = itemUrl(item); alert('自动获取图片失败，请手动上传头像')
    newCharDesc.value = (item.text || '').trim(); newCharNegativeDesc.value = ''
    syncGenderFromDescription(); showAddCharModal.value = true
  }
}

function itemUrl(item) { return libraryFileUrl(item.kind, item.name) }
async function downloadItem(item) { try { await saveFileToDisk(libraryFileUrl(item.kind, item.name, true), item.name) } catch (err) { alert('下载失败') } }
function openItem(item) { window.open(itemUrl(item), '_blank', 'noreferrer') }

function isSelected(item) { return selectedItems.value.some(i => i.name === item.name) }
function toggleSelect(item) {
  const index = selectedItems.value.findIndex(i => i.name === item.name)
  if (index > -1) selectedItems.value.splice(index, 1)
  else selectedItems.value.push({ kind: item.kind, name: item.name })
}
function toggleSelectAllCurrentPage() {
  const currentPageNames = paginatedItems.value.map(i => i.name)
  const allSelected = currentPageNames.every(name => selectedItems.value.some(i => i.name === name))
  if (allSelected) selectedItems.value = selectedItems.value.filter(i => !currentPageNames.includes(i.name))
  else {
    paginatedItems.value.forEach(item => {
      if (!selectedItems.value.some(i => i.name === item.name)) selectedItems.value.push({ kind: item.kind, name: item.name })
    })
  }
}

function goToPage() {
  const pageNum = parseInt(jumpPage.value)
  if (isNaN(pageNum) || pageNum < 1 || pageNum > totalPages.value) {
    alert(`请输入 1 到 ${totalPages.value} 之间的有效页码`); jumpPage.value = ''; return
  }
  currentPage.value = pageNum; jumpPage.value = ''
}
function goToFirstPage() { currentPage.value = 1 }

async function handleBatchDelete() {
  if (selectedItems.value.length === 0) return
  if (!confirm(`确定要删除选中的 ${selectedItems.value.length} 个文件吗？`)) return
  isDeleting.value = true
  try {
    for (const file of selectedItems.value) { await deleteLibraryItem(file.kind, file.name).catch(err => console.error(err)) }
    selectedItems.value = []
    await loadHistory()
    if (paginatedItems.value.length === 0 && currentPage.value > 1) { currentPage.value-- }
  } catch (err) { alert('删除失败') } finally { isDeleting.value = false }
}

async function copyPrompt(promptText) {
  try { await navigator.clipboard.writeText(promptText); console.log('✅ 复制成功') }
  catch (err) {
    const textarea = document.createElement('textarea'); textarea.value = promptText
    document.body.appendChild(textarea); textarea.select(); document.execCommand('copy'); document.body.removeChild(textarea)
    console.log('✅ 复制成功（兼容模式）')
  }
}
</script>

<template>
  <div class="space-y-5">
    <!-- 输入区 -->
    <section class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm backdrop-blur">
      <div class="flex flex-wrap items-center justify-between gap-3 mb-4">
        <div class="inline-flex rounded-lg bg-slate-100 p-1">
          <button v-for="opt in [{ k: 'image', l: '文生图' }, { k: 'image2image', l: '图生图' }, { k: 'video', l: '视频' }]" :key="opt.k" @click="switchMode(opt.k)" class="rounded-md px-3 py-1.5 text-xs font-medium transition-colors" :class="mode === opt.k ? 'bg-white text-slate-900 shadow-sm' : 'text-slate-500 hover:text-slate-800'">{{ opt.l }}</button>
        </div>
        <div class="flex items-center gap-2">
          <button type="button" class="inline-flex items-center gap-1.5 rounded-lg border border-sky-200 bg-sky-50 px-2.5 py-1.5 text-[11px] font-medium text-sky-600 transition-colors hover:bg-sky-100" @click="openPromptModal"><ImagePlus :size="12" />图片解析</button>
          <button type="button" class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 px-2.5 py-1.5 text-[11px] text-slate-500 transition-colors hover:border-slate-300" :disabled="statusLoading" @click="loadStatus"><Loader2 v-if="statusLoading" :size="12" class="animate-spin" /><RefreshCw v-else :size="12" />检测 ComfyUI</button>
        </div>
      </div>

      <!-- 保脸模式：参考图只提供脸，构图交给文字提示词 -->
      <div v-if="mode !== 'video'" class="mb-4 rounded-xl border border-fuchsia-200 bg-fuchsia-50/70 px-3 py-2">
        <label class="flex cursor-pointer items-center gap-2 text-xs font-medium text-fuchsia-700">
          <input v-model="faceSwap" type="checkbox" class="h-4 w-4 rounded border-fuchsia-300 accent-fuchsia-500" />
          <span>保脸模式：用参考图的脸，按文字描述生成新画面</span>
        </label>
        <p v-if="faceSwap" class="mt-1 pl-6 text-[11px] text-fuchsia-600">
          描述里只写身体、动作、服装、场景即可——系统会自动加上「用参考图的脸」这句；走 Qwen-Image-Edit，重绘幅度不生效
        </p>
        <p v-if="faceSwap" class="mt-1 pl-6 text-[11px] text-amber-600">
          尺寸建议选「竖幅高清 1024×1536」：方图里人物只占中间一条，脸被压到几十像素，出来一定不像
        </p>
        <p v-else class="mt-1 pl-6 text-[11px] text-slate-500">
          勾选后可用「这个人 + 任意描述」出图，脸不会跑
        </p>
      </div>

      <div v-if="mode === 'image2image' || reqNeedsImage || faceSwap" class="mb-4 flex gap-4">
        <div v-if="refImagePreview" class="relative h-32 w-32 shrink-0 overflow-hidden rounded-xl border border-slate-200 group">
          <img :src="refImagePreview" class="h-full w-full object-cover" />
          <div class="absolute inset-0 bg-black/50 opacity-0 group-hover:opacity-100 flex items-center justify-center transition-opacity"><button @click="clearRefImage" class="text-white hover:text-rose-400"><X :size="20" /></button></div>
        </div>
        <label v-else class="flex h-32 w-32 shrink-0 cursor-pointer flex-col items-center justify-center rounded-xl border-2 border-dashed border-slate-300 bg-slate-50 transition-colors hover:border-fuchsia-400 hover:bg-fuchsia-50">
          <UploadCloud v-if="!uploading" :size="24" class="text-slate-400 mb-2" /><Loader2 v-else :size="24" class="text-fuchsia-500 mb-2 animate-spin" />
          <span class="text-[10px] text-slate-500 text-center px-2 font-medium">点击上传 或<br>Ctrl+V 粘贴图片</span>
          <input type="file" accept="image/*" class="hidden" @change="handleFileUpload" />
        </label>
        <div class="flex flex-col justify-center space-y-2 text-xs">
          <div v-if="refImageName" class="text-emerald-500 flex items-center gap-1"><CheckCircle2 :size="14"/> 参考图已就绪</div>
          <button v-else type="button" @click="pasteFromClipboard" :disabled="clipboardReading || uploading" class="inline-flex w-fit items-center gap-1 rounded-lg border border-fuchsia-200 bg-fuchsia-50 px-2 py-1 text-[11px] text-fuchsia-600 hover:bg-fuchsia-100 disabled:opacity-50"><Loader2 v-if="clipboardReading" :size="11" class="animate-spin" /><UploadCloud v-else :size="11" />从剪贴板粘贴</button>
          <div v-if="reqNeedsImage" class="text-slate-500">该工作流必须提供一张输入图片</div>
          <template v-if="!workflowRequirement || reqHasDenoise">
            <template v-if="!faceSwap">
              <p class="text-slate-500">重绘幅度 (Denoise)</p>
              <input type="range" min="0.1" max="0.9" step="0.05" v-model.number="denoise" class="w-40 accent-fuchsia-500" />
              <div class="text-[10px] text-slate-400">数值越小越像原图，越大 AI 发挥空间越大</div>
            </template>
            <div v-else class="text-[10px] text-slate-400">保脸模式：按提示词重新生成画面，参考图只决定长相，重绘幅度不生效</div>
          </template>
        </div>
      </div>

      <div class="flex items-center gap-2 mb-3">
        <span class="text-xs text-slate-500 whitespace-nowrap">分类：</span>
        <input v-model="projectName" type="text" placeholder="留空则为未分类" class="flex-1 rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm outline-none focus:border-fuchsia-400" />
      </div>

      <!-- 工作流：不选就用后端默认（按内容自动推荐 / 内置流程） -->
      <div class="mb-3 flex flex-wrap items-center gap-2">
        <span class="text-xs text-slate-500 whitespace-nowrap">工作流：</span>
        <select
            v-model="workflowId"
            :disabled="workflowLoading"
            class="max-w-full rounded-xl border border-slate-200 bg-white px-2.5 py-2 text-xs text-slate-700 outline-none focus:border-fuchsia-400 disabled:opacity-60"
        >
          <option value="">默认（内置流程，不使用工作流）</option>
          <optgroup v-if="localWorkflows.length" label="已导入（需手动选择才会使用）">
            <option v-for="item in localWorkflows" :key="item.id" :value="item.id">
              {{ item.name }} · {{ item.kind === 'video' ? '视频' : '图片' }}{{ item.needsImage ? ' + 参考图' : '' }}
            </option>
          </optgroup>
          <optgroup v-if="comfyWorkflows.length" label="ComfyUI 已保存">
            <option v-for="item in comfyWorkflows" :key="item.id" :value="item.id">
              {{ item.name }} · {{ item.kind === 'video' ? '视频' : '图片' }}{{ item.needsImage ? ' + 参考图' : '' }}
            </option>
          </optgroup>
        </select>
        <label class="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-sky-200 bg-sky-50 px-2.5 py-2 text-[11px] font-medium text-sky-600 transition-colors hover:bg-sky-100">
          <Loader2 v-if="importingWorkflow" :size="12" class="animate-spin" />
          <FolderInput v-else :size="12" />
          {{ importingWorkflow ? '导入中...' : '导入工作流 JSON（可多选）' }}
          <input type="file" accept="application/json,.json" class="hidden" multiple @change="handleWorkflowFile" />
        </label>
        <button
            v-if="selectedWorkflow && selectedWorkflow.source === 'local'"
            type="button"
            class="inline-flex items-center gap-1 rounded-lg border border-rose-200 bg-rose-50 px-2.5 py-2 text-[11px] text-rose-500 transition-colors hover:bg-rose-100"
            @click="deleteWorkflowItem(selectedWorkflow, $event)"
        ><Trash2 :size="12" />删除该工作流</button>
        <span v-if="workflowLoading" class="text-[11px] text-slate-400">读取中...</span>
      </div>
      <div
          v-if="workflowRequirement || requirementLoading"
          class="mb-3 space-y-1.5 rounded-xl border px-3 py-2 text-[11px]"
          :class="reqMissingModels.length ? 'border-rose-200 bg-rose-50' : 'border-slate-200 bg-slate-50'"
      >
        <p v-if="requirementLoading" class="text-slate-400">正在读取这个工作流需要的输入...</p>
        <template v-else>
          <p class="text-slate-600">
            <span class="font-medium">工作流需要：</span>{{ reqSummary || '没有可注入的输入' }}
          </p>
          <p v-if="reqNeedsImage && !refImageName" class="text-amber-600">还需要上传一张参考图</p>
          <p v-if="reqFixedSize" class="text-amber-600">这个工作流用自己的固定尺寸，下面的分辨率设置不会生效</p>
          <p v-for="note in reqNotes" :key="note" class="text-amber-600">· {{ note }}</p>
          <p v-for="item in reqMissingModels" :key="item" class="text-rose-600">✕ 本机缺少：{{ item }}</p>
        </template>
      </div>

      <!-- 👇 五维模块化提示词构建器 -->
      <div class="mb-4 rounded-xl border border-slate-200 bg-slate-50/50 p-4 dark:border-white/10 dark:bg-white/5">
        <!-- Tab 头 -->
        <div class="flex flex-wrap items-center justify-between gap-2 border-b border-slate-200 pb-2 mb-3 dark:border-white/10">
          <div class="flex flex-wrap gap-1">
            <button
                v-for="(label, key) in tabLabels"
                :key="key"
                @click="activePromptTab = key"
                class="rounded-md px-3 py-1.5 text-xs font-medium transition-colors"
                :class="activePromptTab === key ? 'bg-white text-slate-900 shadow-sm dark:bg-slate-700 dark:text-white' : 'text-slate-500 hover:text-slate-800 dark:text-slate-400 dark:hover:text-slate-200'"
            >
              {{ label }}
            </button>
          </div>
          <div class="flex items-center gap-3">
            <button @click="openAddCurrentModal" class="text-xs text-sky-500 hover:text-sky-600 font-medium">+ 新增{{ tabLabels[activePromptTab] }}</button>
          </div>
        </div>

        <!-- 卡片列表 -->
        <div class="flex gap-3 overflow-x-auto pb-2 scrollbar-thin">
          <!-- 如果是角色 Tab，显示“无角色”选项 -->
          <div
              v-if="activePromptTab === 'character'"
              @click="clearCharacterSelection"
              class="flex flex-col items-center justify-center h-20 w-16 shrink-0 rounded-xl border-2 border-dashed cursor-pointer transition-colors bg-white dark:bg-slate-800"
              :class="selectedModules.character.length === 0 ? 'border-fuchsia-400 bg-fuchsia-50' : 'border-slate-200 hover:border-slate-300'"
          >
            <CheckCircle2 v-if="selectedModules.character.length === 0" :size="14" class="mb-1 text-fuchsia-500" />
            <span class="text-[10px] text-slate-500">无角色</span>
          </div>

          <!-- 通用卡片循环 -->
          <div
              v-for="item in promptLibraries[activePromptTab]"
              :key="item.id"
              @click="toggleModuleSelection(activePromptTab, item)"
              class="relative flex flex-col items-center justify-start w-20 h-24 shrink-0 rounded-xl border-2 overflow-hidden cursor-pointer transition-all group bg-white dark:bg-slate-800"
              :class="isItemSelected(activePromptTab, item) ? 'border-fuchsia-500 shadow-md ring-2 ring-fuchsia-200' : 'border-slate-200 hover:border-slate-300'"
          >
            <!-- 图片区（只有角色有头像） -->
            <div class="w-full h-16 overflow-hidden border-b border-slate-100 dark:border-slate-700">
              <img v-if="activePromptTab === 'character'" :src="item.avatar" class="w-full h-full object-cover transition-transform group-hover:scale-110" />
              <div v-else class="w-full h-full flex items-center justify-center bg-slate-50 dark:bg-slate-700">
                <span class="text-xl font-bold opacity-30 text-fuchsia-500">{{ item.name.substring(0, 1) }}</span>
              </div>
            </div>
            <!-- 名字 -->
            <div class="w-full py-1 px-1 text-center bg-white dark:bg-slate-800">
              <span class="text-[10px] text-slate-700 dark:text-slate-300 font-medium truncate block w-full">{{ item.name }}</span>
            </div>
            <!-- 选中状态 -->
            <div v-if="isItemSelected(activePromptTab, item)" class="absolute top-1 left-1 bg-fuchsia-500 text-white rounded-full p-0.5 shadow-sm z-20">
              <CheckCircle2 :size="12" />
            </div>
            <!-- 悬浮操作按钮 -->
            <div class="absolute top-1 right-1 flex flex-col gap-1 opacity-0 group-hover:opacity-100 transition-all z-20">
              <!-- 角色的编辑（仅自定义）/ 删除（自定义与预设都可删） -->
              <template v-if="activePromptTab === 'character'">
                <button v-if="isCustomCharacter(item)" @click.stop="openEditModal(item, $event)" class="bg-black/60 text-white rounded-full p-1 hover:bg-sky-500 transition-all shadow-sm"><Edit3 :size="10"/></button>
                <button @click.stop="deleteCustomCharacter(item, $event)" class="bg-black/60 text-white rounded-full p-1 hover:bg-rose-500 transition-all shadow-sm"><X :size="10"/></button>
              </template>
              <!-- 👇 非角色模块的编辑/删除 -->
              <template v-else-if="activePromptTab !== 'character'">
                <button @click.stop="openEditModuleModal(item, $event)" class="bg-black/60 text-white rounded-full p-1 hover:bg-sky-500 transition-all shadow-sm"><Edit3 :size="10"/></button>
                <button @click.stop="deleteModuleItem(item, $event)" class="bg-black/60 text-white rounded-full p-1 hover:bg-rose-500 transition-all shadow-sm"><X :size="10"/></button>
              </template>
            </div>

            <!-- 悬浮气泡 -->
            <div class="absolute bottom-full mb-2 hidden group-hover:block w-48 bg-slate-800 text-white text-[10px] p-2 rounded-lg z-50 shadow-xl pointer-events-none break-words">
              {{ item.description || item.prompt }}
            </div>
          </div>
        </div>
      </div>

      <!-- 保存 / 服务端状态轻提示 -->
      <p v-if="toastText" class="mb-2 rounded-lg border px-3 py-2 text-[11px] leading-5" :class="toastText.startsWith('✅') ? 'border-emerald-200 bg-emerald-50 text-emerald-700' : 'border-amber-200 bg-amber-50 text-amber-700'">{{ toastText }}</p>

      <!-- 双人模式互动提示 -->
      <div v-if="selectedModules.character.length === 2" class="mb-2 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-[11px] leading-5 text-amber-700">
        💡 提示：双人模式已开启，请在下方输入框详细描述两人的互动动作（例如：男孩抱着女孩，两人深情对视），否则 AI 可能会让他们各做各的。
      </div>

      <textarea v-model="text" rows="4" :placeholder="canGenerateFromModules ? '可留空：直接用已选的角色 + 动作生成，也可以补充场景或互动描述。' : '粘贴内容，用 --- 分割段落。'" class="w-full resize-y rounded-xl border border-slate-200 bg-white px-3.5 py-2.5 text-sm leading-6 outline-none transition-colors focus:border-fuchsia-400"></textarea>
      <p v-if="canGenerateFromModules && !text.trim()" class="mt-1 text-[11px] text-emerald-600">输入框可以留空，将用「角色 + 动作」拼提示词生成。</p>

      <!-- 全局负面词面板 -->
      <div class="mt-2 space-y-2">
        <div class="flex flex-wrap items-center gap-2">
          <button @click="showNegativeModal = true" class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs text-slate-600 hover:border-sky-300 hover:text-sky-500 transition-colors"><History :size="14" /> 词库管理 ({{ savedNegatives.length }})</button>
          <button @click="negativeText = 'low quality, blurry, bad anatomy, extra digits'" class="rounded border border-slate-200 bg-slate-50 px-2 py-1 text-[10px] text-slate-500 hover:bg-rose-50 hover:text-rose-500 transition-colors">+ 质量/人体</button>
          <button @click="negativeText = 'watermark, text, signature, ugly, deformed'" class="rounded border border-slate-200 bg-slate-50 px-2 py-1 text-[10px] text-slate-500 hover:bg-rose-50 hover:text-rose-500 transition-colors">+ 拒绝水印</button>
        </div>
        <div class="flex gap-2">
          <input v-model="negativeText" type="text" placeholder="全局负面词（选填）" class="flex-1 rounded-xl border border-slate-200 bg-white px-3 py-2 text-xs outline-none focus:border-rose-400" />
          <button @click="saveNegativeToHistory(negativeText)" class="rounded-lg border border-slate-200 bg-slate-50 px-3 py-2 text-xs text-slate-600 hover:bg-slate-100 hover:text-rose-500 transition-colors">保存常用</button>
        </div>
      </div>

      <div class="mt-3 flex flex-wrap items-center gap-2 text-xs">
        <select v-if="mode !== 'video'" v-model="imagePreset" :disabled="reqFixedSize" class="rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs text-slate-600 outline-none disabled:opacity-50">
          <option v-for="preset in IMAGE_PRESETS" :key="preset.value" :value="preset.value">{{ preset.label }}</option>
        </select>
        <template v-else>
          <select v-model="videoPreset" class="rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs text-slate-600 outline-none">
            <option v-for="preset in VIDEO_PRESETS" :key="preset.value" :value="preset.value">{{ preset.label }}</option>
          </select>
          <select v-model="videoFrames" class="rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs text-slate-600 outline-none">
            <option v-for="option in FRAME_OPTIONS" :key="option.value" :value="option.value">{{ option.label }}</option>
          </select>
        </template>
        <select v-model="segmentLimit" class="rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs text-slate-600 outline-none">
          <option v-for="option in SEGMENT_OPTIONS" :key="option.value" :value="option.value">{{ option.label }}</option>
        </select>
        <button @click="handleSplit" class="inline-flex items-center gap-1.5 rounded-lg border border-sky-300 bg-sky-50 px-3 py-2 text-sm font-medium text-sky-600 hover:bg-sky-100"><Scissors :size="15" /> 识别分段</button>
        <button type="button" class="ml-auto inline-flex items-center gap-1.5 rounded-lg bg-slate-900 px-4 py-2 text-sm font-medium text-white transition-colors hover:bg-slate-700 disabled:opacity-60" :disabled="submitting || reqMissingModels.length > 0" @click="handleGenerate"><Loader2 v-if="submitting" :size="15" class="animate-spin" /><Sparkles v-else :size="15" />{{ submitting ? '提交中...' : '开始生成' }}</button>
      </div>
      <p v-if="error" class="mt-2 flex items-start gap-1.5 text-xs text-rose-500"><AlertCircle :size="14" class="mt-0.5 shrink-0" />{{ error }}</p>
    </section>

    <!-- 识别预览 -->
    <section v-if="segments.length > 0" class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm">
      <div class="flex items-center gap-2 mb-3"><span class="grid h-8 w-8 place-items-center rounded-xl bg-sky-500/10 text-sky-500 ring-1 ring-sky-500/20"><Scissors :size="15" /></span><p class="text-sm font-semibold">已识别为 {{ segments.length }} 段（自动提取了负面词）</p></div>
      <ul class="space-y-2 max-h-60 overflow-y-auto">
        <li v-for="(segment, index) in segments" :key="index" class="flex flex-col gap-1 rounded-xl border border-slate-200/70 bg-slate-50/60 px-3 py-2">
          <div class="flex items-start gap-2"><span class="mt-0.5 grid h-5 w-5 shrink-0 place-items-center rounded-md bg-slate-200/80 text-[10px] font-semibold text-slate-600">{{ index + 1 }}</span><p class="min-w-0 flex-1 whitespace-pre-wrap break-words text-xs leading-5 text-slate-600">{{ segment.positive || '（仅包含负面词）' }}</p></div>
          <div v-if="segment.negative" class="ml-7 flex items-center gap-1.5"><span class="text-[10px] font-medium text-rose-500 bg-rose-50 px-1.5 py-0.5 rounded border border-rose-100">负向词</span><span class="text-[11px] text-slate-500">{{ segment.negative }}</span></div>
        </li>
      </ul>
    </section>

    <!-- 任务队列 -->
    <section v-if="activeJobsList.length > 0" class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm">
      <div class="flex flex-wrap items-center justify-between gap-2 mb-3"><p class="text-sm font-semibold">任务队列 · {{ activeJobsList.length }} 个<span v-if="running" class="ml-2 text-[11px] font-normal text-sky-500">后台串行生成中...</span></p><button v-if="activeJobsList.some(t => !isJobActive(t))" @click="clearFinishedJobs" class="text-[11px] text-slate-400 underline hover:text-rose-500">清理已完成</button></div>
      <div class="flex flex-wrap gap-2">
        <button v-for="task in activeJobsList" :key="task.id" type="button" @click="viewJob(task)" class="flex items-center gap-2 rounded-xl border px-3 py-2 text-left transition-colors" :class="job?.id === task.id ? 'border-fuchsia-400 bg-fuchsia-50' : 'border-slate-200 bg-white hover:border-slate-300'">
          <span class="h-2 w-2 shrink-0 rounded-full" :class="isJobActive(task) ? 'bg-sky-500 animate-pulse' : task.status === 'done' ? 'bg-emerald-500' : task.status === 'cancelled' ? 'bg-slate-400' : 'bg-rose-500'"></span>
          <span class="text-[11px] font-medium text-slate-600">#{{ task.id.slice(0, 6) }}</span><span class="text-[11px] text-slate-400">{{ task.completed || 0 }}/{{ task.total || 0 }}</span>
          <span class="text-[10px]" :class="isJobActive(task) ? 'text-sky-500' : task.status === 'done' ? 'text-emerald-600' : task.status === 'cancelled' ? 'text-slate-500' : 'text-rose-500'">{{ jobStatusLabel(task) }}</span>
        </button>
      </div>
    </section>

    <!-- 进度条与实时出图 -->
    <section v-if="job" class="rounded-2xl border border-slate-200/80 bg-white/80 p-5 shadow-sm">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div><p class="text-sm font-semibold">生成进度 · {{ job.completed }} / {{ job.total }} 完成<span class="ml-2 text-[11px] font-normal text-slate-400">#{{ job.id.slice(0, 6) }}</span></p></div>
        <span class="rounded-full px-2 py-0.5 text-[11px]" :class="isJobActive(job) ? 'bg-sky-100 text-sky-600 animate-pulse' : job.status === 'done' ? 'bg-emerald-100 text-emerald-600' : job.status === 'cancelled' ? 'bg-slate-100 text-slate-500' : 'bg-rose-100 text-rose-600'">{{ jobStatusLabel(job) }}</span>
      </div>
      <div class="mt-3 h-1.5 overflow-hidden rounded-full bg-slate-100"><div class="h-full rounded-full bg-fuchsia-500 transition-all" :style="{ width: progress + '%' }"></div></div>
      <p v-if="isJobActive(job)" class="mt-2 text-[11px] text-sky-600">
        <template v-if="job.status === 'queued'">排队中{{ job.queuePosition > 0 ? `，前面还有 ${job.queuePosition} 个任务` : '' }}…</template>
        <template v-else-if="runningItem">第 {{ runningItem.index }} 段生成中（共 {{ job.total }} 段）…</template>
        <template v-else>等待下一段开始…</template>
      </p>
      <p v-if="job.message && !isJobActive(job)" class="mt-2 text-[11px] text-slate-500">{{ job.message }}</p>

      <!-- 任务操作：取消 / 重试失败段 / 找回丢失的图 -->
      <div v-if="isJobActive(job) || job.failed > 0 || job.items.some(i => i.recoverable)" class="mt-3 flex flex-wrap gap-2">
        <button v-if="isJobActive(job)" @click="cancelJob(job)" :disabled="jobActionBusy === job.id" class="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2.5 py-1.5 text-[11px] text-slate-500 hover:border-rose-300 hover:text-rose-500 disabled:opacity-50"><X :size="11" />取消任务</button>
        <button v-if="!isJobActive(job) && job.failed > 0" @click="retryJobFailed(job)" :disabled="jobActionBusy === job.id" class="inline-flex items-center gap-1 rounded-lg border border-sky-200 bg-sky-50 px-2.5 py-1.5 text-[11px] text-sky-600 hover:bg-sky-100 disabled:opacity-50"><RotateCcw :size="11" />重试失败段 ({{ job.failed }})</button>
        <button v-if="!isJobActive(job) && job.failed > 0" @click="retryJobFailed(job, true)" :disabled="jobActionBusy === job.id" class="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2.5 py-1.5 text-[11px] text-slate-500 hover:border-sky-300 hover:text-sky-600 disabled:opacity-50" title="保留原种子，复现原来那张">原种子重试</button>
        <button v-if="!isJobActive(job) && job.items.some(i => i.recoverable)" @click="recoverJob(job)" :disabled="jobActionBusy === job.id" class="inline-flex items-center gap-1 rounded-lg border border-emerald-200 bg-emerald-50 px-2.5 py-1.5 text-[11px] text-emerald-600 hover:bg-emerald-100 disabled:opacity-50"><LifeBuoy :size="11" />找回丢失的图</button>
      </div>
      <div v-if="liveItems.length" class="mt-4">
        <div class="mb-2 flex flex-wrap items-center justify-between gap-2"><p class="text-[11px] font-medium text-slate-500">实时生成结果 · {{ liveDoneCount }} / {{ liveItems.length }}</p><span v-if="isJobActive(job)" class="text-[10px] text-slate-400">完成一张即展示，全部完成后归档到下方媒体库</span></div>
        <div class="grid grid-cols-2 gap-2 sm:grid-cols-3 lg:grid-cols-5">
          <div v-for="item in liveItems" :key="item.index" class="relative aspect-square overflow-hidden rounded-xl border border-slate-200 bg-slate-50">
            <template v-if="item.status === 'done' && item.name">
              <video v-if="(item.kind || job.mode) === 'video'" :src="liveItemUrl(item)" class="h-full w-full object-cover" muted loop playsinline controls></video>
              <img v-else :src="liveItemUrl(item)" :alt="'第 ' + item.index + ' 张'" class="h-full w-full object-cover" />
              <span class="absolute left-1.5 top-1.5 rounded bg-black/60 px-1.5 py-0.5 text-[10px] text-white">{{ item.index }}</span>
              <a :href="liveItemUrl(item)" target="_blank" rel="noreferrer" class="absolute bottom-1.5 right-1.5 rounded bg-black/60 p-1 text-white transition-colors hover:bg-black/80" title="新窗口查看"><ExternalLink :size="11" /></a>
            </template>
            <div v-else-if="item.status === 'failed'" class="flex h-full flex-col items-center justify-center gap-1 px-2 text-center"><AlertCircle :size="16" class="text-rose-400" /><span class="text-[10px] leading-tight text-rose-500">{{ item.error || '生成失败' }}</span></div>
            <div v-else class="flex h-full w-full items-center justify-center bg-gradient-to-br from-slate-100 via-slate-200 to-slate-100 animate-pulse"><Loader2 :size="16" class="animate-spin text-slate-400" /></div>
          </div>
        </div>
      </div>
    </section>

    <!-- 历史记录与分页 (保持原样) -->
    <section v-if="allHistoryItems.length" class="space-y-3">
      <div class="flex items-center justify-between flex-wrap gap-2">
        <div class="flex items-center gap-3">
          <p class="text-sm font-semibold">媒体库记录</p>
          <select v-model="currentCategory" class="rounded-lg border border-slate-200 bg-white px-2 py-1 text-xs text-slate-600 outline-none focus:border-sky-400"><option v-for="cat in categories" :key="cat" :value="cat">{{ cat }}</option></select>
          <button v-if="paginatedItems.length > 0" @click="toggleSelectAllCurrentPage" class="text-[11px] text-sky-500 hover:underline">{{ paginatedItems.every(i => isSelected(i)) ? '取消本页全选' : '全选本页' }}</button>
        </div>
        <div class="flex items-center gap-3">
          <button v-if="selectedItems.length > 0" @click="openCategoryModal" class="inline-flex items-center gap-1 rounded-lg bg-sky-500 px-3 py-1.5 text-[11px] font-medium text-white hover:bg-sky-600 disabled:opacity-50"><FolderInput :size="12" /> 修改分类 ({{ selectedItems.length }})</button>
          <button v-if="selectedItems.length > 0" @click="handleBatchDelete" :disabled="isDeleting" class="inline-flex items-center gap-1 rounded-lg bg-rose-500 px-3 py-1.5 text-[11px] font-medium text-white hover:bg-rose-600 disabled:opacity-50"><Loader2 v-if="isDeleting" :size="12" class="animate-spin" /><Trash2 v-else :size="12" />批量删除 ({{ selectedItems.length }})</button>
        </div>
      </div>
      <div v-if="paginatedItems.length === 0" class="text-center py-10 text-slate-400 text-xs">当前分类下暂无图片</div>
      <div v-else class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
        <div v-for="item in paginatedItems" :key="item.index" class="relative overflow-hidden rounded-2xl border-2 transition-colors shadow-sm" :class="isSelected(item) ? 'border-rose-400' : 'border-slate-200/80'">
          <div class="absolute top-2 left-2 z-10"><input type="checkbox" :checked="isSelected(item)" @change="toggleSelect(item)" class="h-4 w-4 rounded border-gray-300 text-rose-500 cursor-pointer" /></div>
          <div class="bg-black">
            <img v-if="item.kind === 'image'" :src="itemUrl(item)" class="max-h-[320px] w-full object-contain" loading="lazy" />
            <video v-else :src="itemUrl(item)" controls playsinline class="max-h-[320px] w-full"></video>
          </div>
          <div class="space-y-2 p-3">
            <div class="group relative rounded-lg bg-slate-50 p-2"><p class="line-clamp-2 text-xs leading-5 text-slate-600">{{ item.text }}</p><button @click="copyPrompt(item.text)" class="absolute right-2 top-2 hidden rounded bg-white px-2 py-1 text-[10px] text-sky-500 shadow-sm hover:text-sky-600 group-hover:block" title="复制正向词">复制</button></div>
            <div v-if="item.negative" class="group relative rounded-lg bg-rose-50/50 p-2 border border-rose-100"><p class="line-clamp-2 text-xs leading-5 text-rose-500/80"><span class="font-semibold mr-1 text-rose-500">负向:</span>{{ item.negative }}</p><button @click="copyPrompt(item.negative)" class="absolute right-2 top-2 hidden rounded bg-white px-2 py-1 text-[10px] text-rose-500 shadow-sm hover:text-rose-600 group-hover:block" title="复制负向词">复制</button></div>
            <div class="flex items-center justify-between gap-2">
              <span class="truncate text-[10px] text-slate-400">{{ item.name }}</span>
              <div class="flex shrink-0 items-center gap-1.5">
                <button v-if="item.params" @click="replayItem(item)" class="inline-flex items-center gap-1 rounded-lg border border-fuchsia-200 bg-fuchsia-50 px-2 py-1 text-[11px] text-fuchsia-600 hover:bg-fuchsia-100 transition-colors" title="按这张图的参数再生成一张（换随机种子）"><RotateCcw :size="11" />再来一张</button>
                <button @click="setImageAsCharacter(item)" class="inline-flex items-center gap-1 rounded-lg border border-sky-200 bg-sky-50 px-2 py-1 text-[11px] text-sky-600 hover:bg-sky-100 transition-colors" title="将此图设为专属角色"><User :size="11" />设为角色</button>
                <button type="button" class="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2 py-1 text-[11px] text-slate-500" @click="openItem(item)"><ExternalLink :size="11" />打开</button>
                <button type="button" class="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2 py-1 text-[11px] text-slate-500" @click="downloadItem(item)"><Download :size="11" />下载</button>
              </div>
            </div>
          </div>
        </div>
      </div>
      <div v-if="totalPages > 1" class="flex flex-wrap items-center justify-between pt-4 border-t border-slate-100 mt-4 gap-4">
        <div class="flex items-center gap-4 text-xs text-slate-500"><span>第 {{ currentPage }} / {{ totalPages }} 页</span><button v-if="currentPage > 1" @click="goToFirstPage" class="text-sky-500 hover:underline hover:text-sky-600 transition-colors">返回首页</button></div>
        <div class="flex items-center gap-2">
          <button :disabled="currentPage === 1" @click="currentPage--" class="rounded-lg border border-slate-200 px-3 py-1.5 text-xs text-slate-600 disabled:opacity-50 hover:bg-slate-50 transition-colors">上一页</button>
          <div class="flex items-center gap-1 text-xs text-slate-500"><span>跳至</span><input v-model="jumpPage" @keyup.enter="goToPage" type="number" min="1" :max="totalPages" class="w-12 rounded-md border border-slate-200 px-2 py-1.5 text-center outline-none focus:border-sky-400 hide-arrow" /><span>页</span><button @click="goToPage" class="rounded-md bg-slate-100 px-2 py-1.5 text-slate-600 hover:bg-slate-200 transition-colors">GO</button></div>
          <button :disabled="currentPage === totalPages" @click="currentPage++" class="rounded-lg border border-slate-200 px-3 py-1.5 text-xs text-slate-600 disabled:opacity-50 hover:bg-slate-50 transition-colors">下一页</button>
        </div>
      </div>
    </section>

    <!-- 各种弹窗：图片解析、角色新增、负面词、分类修改、通用模块新增 -->
    <div v-if="showPromptModal" class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 backdrop-blur-sm"><div class="w-[560px] max-w-[92vw] rounded-2xl bg-white p-5 shadow-xl"><div class="flex justify-between items-center mb-4"><h3 class="text-sm font-semibold">图片解析（图生文）</h3><button @click="showPromptModal = false" class="text-slate-400 hover:text-slate-600"><X :size="18" /></button></div><div class="space-y-3"><label class="flex min-h-32 cursor-pointer flex-col items-center justify-center rounded-xl border-2 border-dashed border-slate-300 bg-slate-50 p-3 transition-colors hover:border-sky-400 hover:bg-sky-50"><img v-if="promptImagePreview" :src="promptImagePreview" class="max-h-40 rounded-lg object-contain" /><template v-else><Loader2 v-if="isExtractingPrompt" :size="24" class="mb-2 animate-spin text-sky-500" /><ImagePlus v-else :size="24" class="mb-2 text-slate-400" /><span class="text-[11px] text-slate-500">点击选择图片，或直接 Ctrl+V 粘贴图片</span></template><input type="file" accept="image/*" class="hidden" @change="handlePromptImage" /></label><div v-if="isExtractingPrompt" class="flex items-center gap-1 text-xs text-sky-500"><Loader2 :size="12" class="animate-spin" />正在解析图片…</div><div v-if="promptSource" class="flex items-center gap-2"><span class="rounded px-2 py-0.5 text-[11px]" :class="promptSource === 'llm' ? 'bg-emerald-50 text-emerald-600' : 'bg-amber-50 text-amber-600'">{{ promptSource === 'llm' ? '视觉大模型解析' : '本地兜底解析' }}</span></div><p v-if="promptMessage" class="text-[11px] text-amber-600">{{ promptMessage }}</p><textarea v-model="promptText" rows="5" placeholder="解析出的提示词会显示在这里，可直接修改" class="w-full rounded-lg border border-slate-200 px-3 py-2 text-sm outline-none focus:border-sky-400"></textarea><div class="flex justify-end gap-2"><button @click="copyPrompt(promptText)" :disabled="!promptText.trim()" class="rounded-lg border border-slate-200 px-3 py-1.5 text-xs text-slate-600 hover:bg-slate-50 disabled:opacity-50">复制提示词</button><button @click="applyPromptAsCharacter" :disabled="!promptText.trim()" class="rounded-lg bg-sky-500 px-3 py-1.5 text-xs font-medium text-white hover:bg-sky-600 disabled:opacity-50">设为角色</button></div></div></div></div>

    <div v-if="showAddCharModal" class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 backdrop-blur-sm"><div class="w-96 rounded-2xl bg-white p-5 shadow-xl"><div class="flex justify-between items-center mb-4"><h3 class="text-sm font-semibold">{{ editingCharId ? '修改自定义角色' : '新增自定义角色' }}</h3><button @click="showAddCharModal = false" class="text-slate-400 hover:text-slate-600"><X :size="18" /></button></div><div class="space-y-3"><div><label class="text-xs text-slate-500 mb-1 block">角色名称</label><input v-model="newCharName" type="text" placeholder="如：赛博剑客" class="w-full rounded-lg border border-slate-200 px-3 py-2 text-sm outline-none focus:border-fuchsia-400" /></div><div><label class="text-xs text-slate-500 mb-1 block">角色外貌描述（供 AI 参考）</label><textarea v-model="newCharDesc" rows="3" placeholder="如：1.8m male, cybernetic arm, red glowing eyes..." class="w-full rounded-lg border border-slate-200 px-3 py-2 text-sm outline-none focus:border-fuchsia-400"></textarea></div><div><label class="text-xs text-slate-500 mb-1 block">角色性别</label><div class="flex gap-2"><button v-for="option in [{ value: 'male', label: '男' }, { value: 'female', label: '女' }, { value: '', label: '未指定' }]" :key="option.label" type="button" @click="newCharGender = option.value" class="flex-1 rounded-lg border px-2 py-1.5 text-xs transition-colors" :class="newCharGender === option.value ? 'border-fuchsia-400 bg-fuchsia-50 text-fuchsia-600 font-medium' : 'border-slate-200 bg-white text-slate-500 hover:border-slate-300'">{{ option.label }}</button></div><p class="mt-1 text-[10px] text-slate-400">双人融合时会自动补 1boy / 1girl 约束，减少性别混淆</p></div><div><label class="text-xs text-slate-500 mb-1 block">专属负向词（可选）</label><textarea v-model="newCharNegativeDesc" rows="2" placeholder="如：ugly, bad hands, extra fingers, blurry..." class="w-full rounded-lg border border-slate-200 px-3 py-2 text-sm outline-none focus:border-rose-400"></textarea></div><div><label class="text-xs text-slate-500 mb-1 block">上传头像（可选）</label><input type="file" accept="image/*" @change="handleAvatarUpload" class="block w-full text-xs text-slate-500 file:mr-2 file:rounded-md file:border-0 file:bg-slate-50 file:px-2 file:py-1 file:text-xs file:font-semibold hover:file:bg-slate-100" /></div></div><div v-if="charNotice" class="mt-3 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-[11px] leading-5 text-rose-600">{{ charNotice }}</div><div class="mt-5 flex justify-end gap-2 text-xs"><button @click="showAddCharModal = false" class="px-3 py-1.5 text-slate-500 hover:bg-slate-100 rounded-lg">取消</button><button @click="saveNewCharacter" :disabled="charSaving" class="inline-flex items-center gap-1 px-3 py-1.5 bg-sky-500 text-white rounded-lg hover:bg-sky-600 disabled:opacity-60"><Loader2 v-if="charSaving" :size="12" class="animate-spin" />{{ charSaving ? '保存中...' : '保存角色' }}</button></div></div></div>

    <!-- 👇 新增：通用词条弹窗（动作、场景等） -->
    <!-- 👇 通用词条弹窗（支持批量新增与编辑） -->
    <div v-if="showAddModuleModal" class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 backdrop-blur-sm">
      <div class="w-[500px] rounded-2xl bg-white p-5 shadow-xl">
        <div class="flex justify-between items-center mb-2">
          <h3 class="text-sm font-semibold">
            {{ editingModuleId ? '编辑' : '批量新增' }}{{ tabLabels[activePromptTab] }}
          </h3>
          <button @click="showAddModuleModal = false" class="text-slate-400 hover:text-slate-600"><X :size="18" /></button>
        </div>

        <p v-if="!editingModuleId" class="text-[11px] text-slate-400 mb-3 leading-5">
          💡 支持批量粘贴。<br>
          使用 <code>--------</code> 可以分割多条内容；<br>
          格式建议为：<code>显示名称 | 英文Prompt描述</code>。
        </p>

        <div class="space-y-3">
          <textarea
              v-model="newModuleText"
              rows="8"
              :placeholder="editingModuleId ? '如：奔跑 | running gracefully' : '奔跑 | running dynamically\n--------\n跳跃 | jumping high'"
              class="w-full rounded-lg border border-slate-200 px-3 py-2 text-sm outline-none focus:border-fuchsia-400 font-mono text-slate-700"
          ></textarea>
          <p v-if="moduleNotice" class="rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-[11px] leading-5 text-rose-600">{{ moduleNotice }}</p>
        </div>

        <div class="mt-5 flex justify-end gap-2 text-xs">
          <button @click="showAddModuleModal = false" class="px-3 py-1.5 text-slate-500 hover:bg-slate-100 rounded-lg">取消</button>
          <button @click="saveNewModule" :disabled="moduleSaving" class="px-3 py-1.5 bg-sky-500 text-white rounded-lg hover:bg-sky-600 disabled:opacity-60">
            <Loader2 v-if="moduleSaving" :size="12" class="inline animate-spin mr-1" />{{ moduleSaving ? '保存中...' : (editingModuleId ? '保存修改' : '确认添加') }}
          </button>
        </div>
      </div>
    </div>

    <div v-if="showNegativeModal" class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 backdrop-blur-sm"><div class="w-[500px] rounded-2xl bg-white p-5 shadow-xl"><div class="flex justify-between items-center mb-4"><h3 class="text-sm font-semibold">常用负面词库</h3><button @click="showNegativeModal = false" class="text-slate-400 hover:text-slate-600"><X :size="18" /></button></div><div class="flex flex-wrap gap-2 max-h-60 overflow-y-auto min-h-[100px] p-2 bg-slate-50 rounded-lg"><div v-if="savedNegatives.length === 0" class="text-xs text-slate-400 w-full text-center mt-8">暂无保存的负面词</div><div v-for="neg in savedNegatives" :key="neg" class="group relative flex items-center gap-1 rounded-md border border-rose-200 bg-white px-2.5 py-1.5 text-xs text-rose-600 shadow-sm transition-all hover:border-rose-400 cursor-pointer" @click="applySavedNegative(neg); showNegativeModal = false" title="点击填入输入框"><span class="max-w-[200px] truncate">{{ neg }}</span><button @click.stop="removeNegativeFromHistory(neg)" class="rounded-full p-0.5 text-slate-300 hover:bg-rose-100 hover:text-rose-500 transition-colors" title="删除该词"><X :size="10" /></button></div></div><div class="mt-5 flex justify-between items-center text-xs"><button @click="clearAllNegatives" class="text-rose-500 hover:underline">清空所有词库</button><button @click="showNegativeModal = false" class="px-3 py-1.5 bg-slate-100 text-slate-600 rounded-lg hover:bg-slate-200">关闭</button></div></div></div>

    <div v-if="showCategoryModal" class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 backdrop-blur-sm"><div class="w-96 rounded-2xl bg-white p-5 shadow-xl"><div class="flex justify-between items-center mb-4"><h3 class="text-sm font-semibold">将选中的 {{ selectedItems.length }} 张图片移动到：</h3><button @click="showCategoryModal = false" class="text-slate-400 hover:text-slate-600"><X :size="18" /></button></div><div class="space-y-3"><div><label class="text-xs text-slate-500 mb-1 block">分类名称（支持新建或选已有的）</label><input v-model="batchCategoryName" list="existing-categories" type="text" placeholder="输入分类名，如：赛博朋克" class="w-full rounded-lg border border-slate-200 px-3 py-2 text-sm outline-none focus:border-sky-400" /><datalist id="existing-categories"><option v-for="cat in categories.filter(c => c !== '全部' && c !== '未分类')" :key="cat" :value="cat" /></datalist></div></div><div class="mt-5 flex justify-end gap-2 text-xs"><button @click="showCategoryModal = false" class="px-3 py-1.5 text-slate-500 hover:bg-slate-100 rounded-lg">取消</button><button @click="handleBatchChangeCategory" :disabled="isMovingCategory" class="px-3 py-1.5 bg-sky-500 text-white rounded-lg hover:bg-sky-600 disabled:opacity-50"><Loader2 v-if="isMovingCategory" :size="12" class="inline animate-spin mr-1" />确定移动</button></div></div></div>
  </div>
</template>

<style scoped>
.hide-arrow::-webkit-outer-spin-button,
.hide-arrow::-webkit-inner-spin-button {
  -webkit-appearance: none;
  margin: 0;
}
.hide-arrow {
  -moz-appearance: textfield;
}
</style>