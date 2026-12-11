<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { AlertCircle, Loader2, Plus, Settings, ShieldCheck, Trash2, X } from 'lucide-vue-next'
import { addComicLabTarget, deleteComicLabTarget, fetchComicLabTargets } from '../api/comicLab'

const emit = defineEmits(['close', 'use'])
const DEFAULT_API = 'https://teaaa.eowtu.cn/jbapi/manhua'
const DEFAULT_IMAGES = 'cdnr2.bahfn.cn'

const targets = ref([])
const loading = ref(true)
const saving = ref(false)
const deletingId = ref('')
const error = ref('')
const notice = ref('')
const previousBodyOverflow = document.body.style.overflow
const form = ref(emptyForm())

function emptyForm() {
  return {
    name: '',
    sampleUrl: '',
    apiBase: DEFAULT_API,
    imageHosts: DEFAULT_IMAGES,
    authorizationConfirmed: false,
  }
}

async function loadTargets() {
  loading.value = true
  error.value = ''
  try {
    targets.value = await fetchComicLabTargets()
  } catch (err) {
    error.value = err.message || '靶场配置读取失败'
  } finally {
    loading.value = false
  }
}

async function saveTarget() {
  error.value = ''
  notice.value = ''
  if (!form.value.sampleUrl.trim()) {
    error.value = '请填写新靶场的一个漫画作品示例地址'
    return
  }
  if (!form.value.authorizationConfirmed) {
    error.value = '请确认该地址属于你拥有或已获授权的靶场'
    return
  }
  saving.value = true
  try {
    const saved = await addComicLabTarget({
      name: form.value.name.trim(),
      sampleUrl: form.value.sampleUrl.trim(),
      apiBase: form.value.apiBase.trim(),
      imageHosts: form.value.imageHosts.trim(),
      authorizationConfirmed: form.value.authorizationConfirmed,
    })
    emit('use', saved)
  } catch (err) {
    error.value = err.message || '靶场保存失败'
  } finally {
    saving.value = false
  }
}

async function removeTarget(target) {
  if (target.builtIn || deletingId.value) return
  error.value = ''
  notice.value = ''
  deletingId.value = target.id
  try {
    await deleteComicLabTarget(target.id)
    targets.value = targets.value.filter((item) => item.id !== target.id)
    notice.value = `已删除 ${target.name}；已下载漫画仍然保留`
  } catch (err) {
    error.value = err.message || '删除靶场失败'
  } finally {
    deletingId.value = ''
  }
}

onMounted(() => {
  document.body.style.overflow = 'hidden'
  loadTargets()
})

onUnmounted(() => {
  document.body.style.overflow = previousBodyOverflow
})
</script>

<template>
  <Teleport to="body">
    <div
      class="fixed inset-0 z-50 flex items-center justify-center overflow-y-auto bg-slate-950/60 p-4 backdrop-blur-sm"
      @click.self="emit('close')"
    >
      <section class="my-auto max-h-[90vh] w-full max-w-3xl overflow-y-auto rounded-2xl bg-white shadow-2xl dark:bg-slate-900">
        <header class="sticky top-0 z-10 flex items-center gap-3 border-b border-slate-200 bg-white/95 px-5 py-4 backdrop-blur dark:border-white/10 dark:bg-slate-900/95">
          <Settings :size="20" class="text-rose-500" />
          <div class="min-w-0 flex-1">
            <h2 class="font-semibold">站点与靶场设置</h2>
            <p class="mt-0.5 text-xs text-slate-400">解析或在线观看遇到的新域名会自动保存；同一域名只需一次，该域名下任意页面均可复用</p>
          </div>
          <button type="button" class="grid h-8 w-8 place-items-center rounded-lg hover:bg-slate-100 dark:hover:bg-white/5" @click="emit('close')">
            <X :size="18" />
          </button>
        </header>

        <div class="p-5 sm:p-6">
          <div v-if="error" class="mb-4 flex items-start gap-2 rounded-xl bg-red-50 p-3 text-sm text-red-700 dark:bg-red-400/10 dark:text-red-300">
            <AlertCircle :size="17" class="mt-0.5 shrink-0" />
            {{ error }}
          </div>
          <div v-if="notice" class="mb-4 rounded-xl bg-emerald-50 p-3 text-sm text-emerald-700 dark:bg-emerald-400/10 dark:text-emerald-300">
            {{ notice }}
          </div>

          <h3 class="text-sm font-medium">已登记靶场</h3>
          <div v-if="loading" class="flex items-center justify-center gap-2 py-6 text-sm text-slate-400">
            <Loader2 :size="17" class="animate-spin" /> 正在读取配置
          </div>
          <div v-else class="mt-3 space-y-2">
            <div v-for="target in targets" :key="target.id" class="flex items-center gap-3 rounded-xl border border-slate-200 p-3 dark:border-white/10">
              <ShieldCheck :size="17" class="shrink-0 text-emerald-500" />
              <div class="min-w-0 flex-1">
                <p class="flex flex-wrap items-center gap-2 text-sm font-medium">
                  {{ target.name }}
                  <span v-if="target.builtIn" class="rounded-full bg-slate-100 px-2 py-0.5 text-[10px] text-slate-500 dark:bg-white/5">内置</span>
                  <span v-else-if="target.autoRegistered" class="rounded-full bg-sky-50 px-2 py-0.5 text-[10px] text-sky-600 dark:bg-sky-400/10 dark:text-sky-300">自动保存</span>
                </p>
                <p class="mt-1 truncate text-xs text-slate-400">{{ target.pageHost }} · 同域名任意作品页均可解析</p>
              </div>
              <button
                v-if="!target.builtIn"
                type="button"
                :disabled="deletingId === target.id"
                class="grid h-8 w-8 shrink-0 place-items-center rounded-lg text-slate-400 hover:bg-red-50 hover:text-red-500 dark:hover:bg-red-400/10"
                @click="removeTarget(target)"
              >
                <Loader2 v-if="deletingId === target.id" :size="15" class="animate-spin" />
                <Trash2 v-else :size="15" />
              </button>
            </div>
          </div>

          <form class="mt-6 border-t border-slate-200 pt-5 dark:border-white/10" @submit.prevent="saveTarget">
            <h3 class="text-sm font-medium">添加新靶场</h3>
            <div class="mt-4 grid gap-4 sm:grid-cols-2">
              <label class="text-xs font-medium text-slate-500 dark:text-slate-400">
                显示名称（可选）
                <input v-model="form.name" type="text" placeholder="默认使用域名" class="mt-1.5 w-full rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm outline-none focus:border-rose-400 dark:border-white/10 dark:bg-slate-950/60" />
              </label>
              <label class="text-xs font-medium text-slate-500 dark:text-slate-400 sm:col-span-2">
                漫画作品示例地址
                <input v-model="form.sampleUrl" type="url" required placeholder="https://靶场域名/h5/pages/comic/comic-detail.html?id=作品ID" class="mt-1.5 w-full rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm outline-none focus:border-rose-400 dark:border-white/10 dark:bg-slate-950/60" />
              </label>
            </div>

            <details class="mt-4 rounded-xl bg-slate-50 p-3 dark:bg-white/5">
              <summary class="cursor-pointer text-xs font-medium text-slate-500 dark:text-slate-300">高级设置：新靶场使用不同 API 或图片 CDN 时修改</summary>
              <div class="mt-3 grid gap-3">
                <label class="text-xs text-slate-500 dark:text-slate-400">
                  Manhua API 根地址
                  <input v-model="form.apiBase" type="url" class="mt-1.5 w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs dark:border-white/10 dark:bg-slate-950/60" />
                </label>
                <label class="text-xs text-slate-500 dark:text-slate-400">
                  图片 CDN 域名（多个用英文逗号分隔）
                  <input v-model="form.imageHosts" type="text" class="mt-1.5 w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs dark:border-white/10 dark:bg-slate-950/60" />
                </label>
              </div>
            </details>

            <label class="mt-4 flex cursor-pointer items-start gap-2 text-xs leading-5 text-slate-500 dark:text-slate-400">
              <input v-model="form.authorizationConfirmed" type="checkbox" class="mt-0.5 accent-rose-500" />
              我确认该地址是自己拥有或已明确获得测试授权的靶场，并仅用于安全验证。
            </label>

            <div class="mt-5 flex justify-end gap-2">
              <button type="button" class="rounded-xl border border-slate-200 px-4 py-2.5 text-sm dark:border-white/10" @click="emit('close')">取消</button>
              <button type="submit" :disabled="saving" class="inline-flex items-center gap-2 rounded-xl bg-rose-600 px-4 py-2.5 text-sm font-medium text-white disabled:opacity-50">
                <Loader2 v-if="saving" :size="15" class="animate-spin" />
                <Plus v-else :size="15" />
                保存并使用
              </button>
            </div>
          </form>
        </div>
      </section>
    </div>
  </Teleport>
</template>
