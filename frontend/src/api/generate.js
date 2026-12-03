const API_BASE = (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '')
const GENERATE_BASE = `${API_BASE}/api/generate`

/** 内容生成接口始终请求真实后端（调用本机 ComfyUI），不走 Mock */
async function request(path, options = {}) {
  const response = await fetch(`${GENERATE_BASE}${path}`, {
    headers: { Accept: 'application/json', ...(options.body ? { 'Content-Type': 'application/json' } : {}) },
    ...options,
  })
  if (!response.ok) {
    throw new Error(`接口返回 HTTP ${response.status}`)
  }
  const payload = await response.json()
  if (payload.code !== 0) {
    throw new Error(payload.message || '接口返回异常')
  }
  return payload.data
}

/** 本机 ComfyUI 是否可用，以及可用的图片 / 视频模型 */
export function fetchGenerateStatus() {
  return request('/status')
}

/** 预览自动分段：返回切好的段落，段数即预计生成的数量 */
export function previewSegments(text, segments = 0) {
  return request('/split', { method: 'POST', body: JSON.stringify({ text, segments }) })
}

/** 提交生成任务：按段落逐段生成图片或视频 */
export function submitGeneration({ text, mode = 'image', segments = 0, width = 0, height = 0, frames = 0, seed, projectName, refImage, denoise, negativeText, workflow, characterPrompts, faceSwap }) {
  const body = { text, mode, segments, width, height, frames, seed }
  if (projectName !== undefined) body.projectName = projectName
  if (refImage !== undefined) body.refImage = refImage
  if (denoise !== undefined) body.denoise = denoise
  if (negativeText !== undefined) body.negativeText = negativeText
  if (workflow !== undefined) body.workflow = workflow
  if (Array.isArray(characterPrompts)) body.characterPrompts = characterPrompts
  if (faceSwap) body.faceSwap = true
  return request('/submit', {
    method: 'POST',
    body: JSON.stringify(body),
  })
}

/** 查询任务进度 */
export function fetchGenerationJob(id) {
  return request(`/job/${encodeURIComponent(id)}`)
}

/** 最近任务列表：刷新页面后恢复任务面板（排队 / 运行 / 已结束都在） */
export function fetchGenerationJobs() {
  return request('/jobs')
}

/** 取消任务：排队中的直接取消，运行中的会中断 ComfyUI 当前执行 */
export function cancelGenerationJob(id) {
  return request(`/job/${encodeURIComponent(id)}/cancel`, { method: 'POST' })
}

/** 重试失败段：indexes 为空表示全部失败段；newSeed 默认 true，传 false 可复现 */
export function retryGenerationJob(id, { indexes, newSeed } = {}) {
  const body = {}
  if (Array.isArray(indexes) && indexes.length > 0) body.indexes = indexes
  if (newSeed !== undefined) body.newSeed = newSeed
  return request(`/job/${encodeURIComponent(id)}/retry`, { method: 'POST', body: JSON.stringify(body) })
}

/** 找回丢失的图：查 ComfyUI 历史记录，把已产出但没下载成功的文件补回媒体库 */
export function reconcileGenerationJob(id) {
  return request(`/job/${encodeURIComponent(id)}/reconcile`, { method: 'POST' })
}

/** 清理已结束的任务记录（排队 / 运行中的保留） */
export function clearFinishedGenerationJobs() {
  return request('/jobs/clear', { method: 'POST' })
}

/** 再来一张：按媒体库里保存的生成参数重新提交，默认换随机种子 */
export function replayGeneration({ kind, name, newSeed } = {}) {
  const body = { kind, name }
  if (newSeed !== undefined) body.newSeed = newSeed
  return request('/replay', { method: 'POST', body: JSON.stringify(body) })
}

/**
 * 角色库：预设角色 + 服务端保存的自定义角色。
 * 角色统一存在服务端，避免只写浏览器本地导致「刷新页面角色就没了」。
 */
export function fetchCharacters() {
  return request('/characters')
}

/** 新增 / 修改自定义角色，返回服务端落盘后的角色 */
export function saveCharacter(payload) {
  return request('/characters', { method: 'POST', body: JSON.stringify(payload) })
}

/** 删除角色（预设角色由后端记录隐藏，自定义角色直接从磁盘删除） */
export function removeCharacter(id) {
  return request(`/characters/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

/**
 * 工作流列表：页面导入的（source=local）+ ComfyUI 里保存的（source=comfy）。
 * 生成时把某个 id 传给 submitGeneration 的 workflow 即可；不传走后端自动推荐。
 */
export function fetchWorkflows() {
  return request('/workflows')
}

/** 导入 ComfyUI 导出的工作流 JSON，保存到服务端 */
export function importWorkflow({ name, workflow }) {
  return request('/workflows', { method: 'POST', body: JSON.stringify({ name, workflow }) })
}

/** 删除页面导入的工作流（ComfyUI 自己的文件不可删） */
export function removeWorkflow(id) {
  return request(`/workflows/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

/**
 * 工作流的输入需求：需要参考图 / 提示词 / 尺寸 / 种子 / 重绘幅度…
 * 以及本机缺少哪些模型（missingModels 非空时应禁止提交）。
 */
export function fetchWorkflowRequirements(id) {
  return request(`/workflows/requirements?id=${encodeURIComponent(id)}`)
}
