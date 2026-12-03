<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  AlertTriangle,
  CheckCircle2,
  Clock3,
  RefreshCw,
  Server,
  ShieldAlert,
  ShieldCheck,
} from 'lucide-vue-next'
import { fetchMonitorOverview, usingMock } from '../api/monitor'

const REFRESH_INTERVAL = 30_000

const overview = ref(null)
const loading = ref(true)
const refreshing = ref(false)
const error = ref('')
const autoRefresh = ref(true)
let timer = null

async function load({ silent = false } = {}) {
  if (!silent) {
    loading.value = true
  }
  refreshing.value = true
  error.value = ''

  try {
    overview.value = await fetchMonitorOverview()
  } catch (e) {
    error.value = e.message || '监控数据加载失败'
    overview.value = null
  } finally {
    loading.value = false
    refreshing.value = false
  }
}

function stopTimer() {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

function startTimer() {
  stopTimer()
  timer = setInterval(() => load({ silent: true }), REFRESH_INTERVAL)
}

watch(autoRefresh, (enabled) => {
  if (enabled) {
    startTimer()
  } else {
    stopTimer()
  }
})

onMounted(() => {
  load()
  startTimer()
})

onBeforeUnmount(stopTimer)

const updatedLabel = computed(() => {
  if (!overview.value?.updatedAt) {
    return '—'
  }
  return new Intl.DateTimeFormat('zh-CN', {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  }).format(new Date(overview.value.updatedAt))
})

const STATUS_META = {
  UP: {
    label: 'UP',
    dot: 'bg-emerald-500',
    ring: 'ring-emerald-500/10',
    badge: 'bg-emerald-500/10 text-emerald-600 ring-emerald-500/25 dark:text-emerald-400',
    healthy: 'text-emerald-600 dark:text-emerald-400',
  },
  DOWN: {
    label: 'DOWN',
    dot: 'bg-rose-500',
    ring: 'ring-rose-500/10',
    badge: 'bg-rose-500/10 text-rose-600 ring-rose-500/25 dark:text-rose-400',
    healthy: 'text-rose-600 dark:text-rose-400',
  },
  UNKNOWN: {
    label: 'UNKNOWN',
    dot: 'bg-slate-400',
    ring: 'ring-slate-500/10',
    badge: 'bg-slate-500/10 text-slate-500 ring-slate-500/20 dark:text-slate-400',
    healthy: 'text-slate-500 dark:text-slate-400',
  },
}

const metaOf = (status) => STATUS_META[status] || STATUS_META.UNKNOWN

function endpointsOf(service) {
  const instances = service.instances || []
  if (instances.length === 0) {
    return '暂无实例'
  }
  const visible = instances.slice(0, 3).map((item) => `${item.ip}:${item.port}`).join('  ·  ')
  return instances.length > 3 ? `${visible}  ·  +${instances.length - 3}` : visible
}
</script>

<template>
  <section id="services" class="mx-auto max-w-6xl scroll-mt-24 px-6 pb-24">
    <div
      class="rounded-3xl border border-slate-200/80 bg-white/70 p-6 shadow-sm backdrop-blur sm:p-8 dark:border-white/10 dark:bg-slate-900/50"
    >
      <div class="flex flex-wrap items-start justify-between gap-4">
        <div>
          <div class="flex items-center gap-2 text-[11px] font-semibold uppercase tracking-[0.2em] text-slate-400">
            <span class="relative flex h-2 w-2">
              <span class="absolute inline-flex h-full w-full animate-ping rounded-full bg-emerald-400 opacity-75"></span>
              <span class="relative inline-flex h-2 w-2 rounded-full bg-emerald-500"></span>
            </span>
            Live from Nacos
          </div>
          <h2 class="mt-3 text-2xl font-semibold tracking-tight">微服务运行状态</h2>
          <p class="mt-1.5 text-sm text-slate-500 dark:text-slate-400">
            通过后端读取 Nacos OpenAPI，实时展示服务实例与健康状态{{
              overview?.namespace ? ` · 命名空间 ${overview.namespace}` : ''
            }}
          </p>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <span
            v-if="usingMock"
            class="rounded-full bg-amber-500/10 px-2.5 py-1 text-[11px] font-medium text-amber-600 ring-1 ring-inset ring-amber-500/20 dark:text-amber-400"
          >
            演示数据
          </span>

          <button
            type="button"
            role="switch"
            :aria-checked="autoRefresh"
            class="inline-flex items-center gap-2 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:border-slate-300 dark:border-white/10 dark:bg-white/5 dark:text-slate-300 dark:hover:bg-white/10"
            @click="autoRefresh = !autoRefresh"
          >
            <span
              class="relative inline-flex h-3.5 w-6 items-center rounded-full transition-colors"
              :class="autoRefresh ? 'bg-emerald-500' : 'bg-slate-300 dark:bg-slate-600'"
            >
              <span
                class="inline-block h-2.5 w-2.5 rounded-full bg-white shadow transition-transform"
                :class="autoRefresh ? 'translate-x-3' : 'translate-x-0.5'"
              ></span>
            </span>
            自动刷新
          </button>

          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:border-slate-300 disabled:cursor-not-allowed disabled:opacity-60 dark:border-white/10 dark:bg-white/5 dark:text-slate-300 dark:hover:bg-white/10"
            :disabled="refreshing"
            @click="load()"
          >
            <RefreshCw :size="14" :class="{ 'animate-spin': refreshing }" />
            刷新
          </button>
        </div>
      </div>

      <div class="mt-6 grid gap-3 sm:grid-cols-3">
        <div class="rounded-xl border border-slate-200/80 bg-white/60 p-4 dark:border-white/10 dark:bg-white/5">
          <div class="flex items-center justify-between">
            <p class="text-xs text-slate-400">服务总数</p>
            <Server :size="15" class="text-slate-300 dark:text-slate-600" />
          </div>
          <p class="mt-2 text-2xl font-semibold tabular-nums">{{ overview?.totalServices ?? '—' }}</p>
        </div>

        <div class="rounded-xl border border-slate-200/80 bg-white/60 p-4 dark:border-white/10 dark:bg-white/5">
          <div class="flex items-center justify-between">
            <p class="text-xs text-slate-400">健康服务</p>
            <ShieldCheck :size="15" class="text-emerald-500/70" />
          </div>
          <p class="mt-2 text-2xl font-semibold tabular-nums text-emerald-600 dark:text-emerald-400">
            {{ overview?.upServices ?? '—' }}
          </p>
        </div>

        <div class="rounded-xl border border-slate-200/80 bg-white/60 p-4 dark:border-white/10 dark:bg-white/5">
          <div class="flex items-center justify-between">
            <p class="text-xs text-slate-400">异常服务</p>
            <ShieldAlert :size="15" class="text-rose-500/70" />
          </div>
          <p class="mt-2 text-2xl font-semibold tabular-nums text-rose-600 dark:text-rose-400">
            {{ overview?.downServices ?? '—' }}
          </p>
        </div>
      </div>

      <!-- 加载骨架 -->
      <div v-if="loading" class="mt-6 space-y-2">
        <div
          v-for="index in 3"
          :key="index"
          class="flex animate-pulse items-center gap-4 rounded-xl border border-slate-200/60 p-4 dark:border-white/5"
        >
          <div class="h-2.5 w-2.5 rounded-full bg-slate-200 dark:bg-slate-700"></div>
          <div class="h-3 w-40 rounded bg-slate-200 dark:bg-slate-700"></div>
          <div class="ml-auto h-3 w-16 rounded bg-slate-200 dark:bg-slate-700"></div>
        </div>
      </div>

      <!-- 请求失败 -->
      <div
        v-else-if="error"
        class="mt-6 flex flex-wrap items-start gap-3 rounded-xl border border-rose-500/20 bg-rose-500/5 p-4"
      >
        <AlertTriangle :size="18" class="mt-0.5 shrink-0 text-rose-500" />
        <div class="min-w-0 flex-1">
          <p class="text-sm font-medium text-rose-600 dark:text-rose-400">无法获取监控数据</p>
          <p class="mt-1 text-xs leading-5 text-slate-500 dark:text-slate-400">
            {{ error }} · 请确认 monitor-service 已启动（默认 8088），或将 VITE_USE_MOCK 设为 true。
          </p>
        </div>
        <button
          type="button"
          class="rounded-lg border border-rose-500/30 px-3 py-1.5 text-xs font-medium text-rose-600 transition-colors hover:bg-rose-500/10 dark:text-rose-400"
          @click="load()"
        >
          重试
        </button>
      </div>

      <!-- Nacos 不可用（后端已降级返回） -->
      <div
        v-else-if="overview && !overview.available"
        class="mt-6 flex items-start gap-3 rounded-xl border border-amber-500/20 bg-amber-500/5 p-4"
      >
        <AlertTriangle :size="18" class="mt-0.5 shrink-0 text-amber-500" />
        <div>
          <p class="text-sm font-medium text-amber-600 dark:text-amber-400">Nacos 暂不可用</p>
          <p class="mt-1 text-xs leading-5 text-slate-500 dark:text-slate-400">
            {{ overview.message || '请检查 Nacos 地址、命名空间与鉴权配置。' }}
          </p>
        </div>
      </div>

      <!-- 服务列表 -->
      <ul
        v-else-if="overview?.services?.length"
        class="mt-6 divide-y divide-slate-100 dark:divide-white/5"
      >
        <li
          v-for="service in overview.services"
          :key="service.name"
          class="flex flex-wrap items-center gap-x-4 gap-y-3 py-4 first:pt-2 last:pb-2"
        >
          <span
            class="h-2.5 w-2.5 shrink-0 rounded-full ring-4"
            :class="[metaOf(service.status).dot, metaOf(service.status).ring]"
          ></span>

          <div class="min-w-0 flex-1">
            <div class="flex flex-wrap items-center gap-2">
              <p class="truncate font-mono text-sm font-medium tracking-tight">{{ service.name }}</p>
              <span
                class="rounded bg-slate-100 px-1.5 py-0.5 font-mono text-[10px] text-slate-500 dark:bg-white/5 dark:text-slate-400"
              >
                {{ service.groupName }}
              </span>
            </div>
            <p class="mt-1 truncate font-mono text-[11px] text-slate-400 dark:text-slate-500">
              {{ endpointsOf(service) }}
            </p>
          </div>

          <div class="flex items-center gap-6">
            <div class="text-right">
              <p class="text-[10px] uppercase tracking-wide text-slate-400">实例</p>
              <p class="mt-0.5 text-sm font-medium tabular-nums">{{ service.instanceCount }}</p>
            </div>
            <div class="text-right">
              <p class="text-[10px] uppercase tracking-wide text-slate-400">健康</p>
              <p class="mt-0.5 text-sm font-medium tabular-nums" :class="metaOf(service.status).healthy">
                {{ service.healthyCount }}
              </p>
            </div>
            <span
              class="w-16 rounded-md px-2 py-1 text-center text-[10px] font-semibold tracking-wide ring-1 ring-inset"
              :class="metaOf(service.status).badge"
            >
              {{ metaOf(service.status).label }}
            </span>
          </div>
        </li>
      </ul>

      <!-- 空状态 -->
      <div
        v-else
        class="mt-6 flex flex-col items-center justify-center rounded-xl border border-dashed border-slate-200 py-12 text-center dark:border-white/10"
      >
        <Server :size="22" class="text-slate-300 dark:text-slate-600" />
        <p class="mt-3 text-sm text-slate-500 dark:text-slate-400">当前命名空间还没有注册服务</p>
        <p class="mt-1 text-xs text-slate-400">启动任意一个 Spring Boot 服务后刷新即可看到状态。</p>
      </div>

      <div
        class="mt-6 flex flex-wrap items-center justify-between gap-2 border-t border-slate-100 pt-4 text-[11px] text-slate-400 dark:border-white/5"
      >
        <span class="inline-flex items-center gap-1.5">
          <Clock3 :size="12" />
          最近更新 {{ updatedLabel }}
        </span>
        <span class="inline-flex items-center gap-1.5">
          <CheckCircle2 :size="12" class="text-emerald-500" />
          数据源 Nacos OpenAPI · 每 30 秒自动刷新
        </span>
      </div>
    </div>
  </section>
</template>
