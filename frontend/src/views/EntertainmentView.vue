<script setup>
import { computed, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import {
  ArrowLeft,
  BookOpen,
  Download,
  Film,
  Images,
  Sparkles,
  Wand2,
} from 'lucide-vue-next'
import MediaCreatePanel from '../components/MediaCreatePanel.vue'
import MediaGalleryPanel from '../components/MediaGalleryPanel.vue'
import MediaVideoPanel from '../components/MediaVideoPanel.vue'
import NovelLibraryView from './NovelLibraryView.vue'

const route = useRoute()
const router = useRouter()

const tabs = [
  { key: 'novel', label: '小说阅读', icon: BookOpen },
  { key: 'gallery', label: '图片 / 漫画', icon: Images },
  { key: 'video', label: '视频', icon: Film },
  { key: 'create', label: 'AI 创作', icon: Wand2 },
]

const activeTab = ref(normalizeTab(route.query.tab))

const activeLabel = computed(() => tabs.find((tab) => tab.key === activeTab.value)?.label || '小说阅读')

/** 兼容历史链接：?tab=comic / image 统一归到图片 / 漫画 */
function normalizeTab(value) {
  if (value === 'comic' || value === 'image') {
    return 'gallery'
  }
  return ['novel', 'gallery', 'video', 'create'].includes(value) ? value : 'novel'
}

function switchTab(key) {
  activeTab.value = key
}

watch(activeTab, (value) => {
  router.replace({ query: value === 'novel' ? {} : { tab: value } })
})

watch(
  () => route.query.tab,
  (value) => {
    const next = normalizeTab(value)
    if (next !== activeTab.value) {
      activeTab.value = next
    }
  },
)
</script>

<template>
  <main class="mx-auto max-w-6xl px-6 pb-20 pt-10">
    <!-- 顶部标题 -->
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
            class="inline-flex items-center gap-1.5 rounded-full border border-fuchsia-200/70 bg-fuchsia-50 px-2.5 py-1 text-[11px] font-medium text-fuchsia-600 dark:border-fuchsia-400/20 dark:bg-fuchsia-400/10 dark:text-fuchsia-300"
          >
            <Sparkles :size="12" />
            novel-service · 8089
          </span>
          <h1 class="mt-3 text-3xl font-semibold tracking-tight sm:text-4xl">娱乐中心</h1>
          <p class="mt-2 max-w-2xl text-sm leading-6 text-slate-500 dark:text-slate-400">
            小说、漫画、图片与视频统一入口：粘贴网址即可在线预览，支持图集打包下载与视频下载。
          </p>
        </div>
        <div class="flex items-center gap-2 text-xs text-slate-400">
          <Download :size="14" class="text-fuchsia-500" />
          当前分类：{{ activeLabel }}
        </div>
      </div>
    </div>

    <!-- 分类切换 -->
    <div class="mt-7 inline-flex flex-wrap rounded-xl bg-slate-100 p-1 text-xs font-medium dark:bg-white/5">
      <button
        v-for="tab in tabs"
        :key="tab.key"
        type="button"
        class="inline-flex items-center gap-1.5 rounded-lg px-3.5 py-2 transition-colors"
        :class="
          activeTab === tab.key
            ? 'bg-white text-slate-900 shadow-sm dark:bg-slate-800 dark:text-white'
            : 'text-slate-500 hover:text-slate-800 dark:text-slate-400 dark:hover:text-white'
        "
        @click="switchTab(tab.key)"
      >
        <component :is="tab.icon" :size="14" />
        {{ tab.label }}
      </button>
    </div>

    <!-- 小说 -->
    <section v-if="activeTab === 'novel'" class="mt-5">
      <NovelLibraryView embedded />
    </section>

    <!-- 图片 / 漫画 -->
    <section v-else-if="activeTab === 'gallery'" class="mt-5">
      <MediaGalleryPanel />
    </section>

    <!-- 视频 -->
    <section v-else-if="activeTab === 'video'" class="mt-5">
      <MediaVideoPanel />
    </section>

    <!-- AI 创作：文字生成图片 / 视频 -->
    <section v-else class="mt-5">
      <MediaCreatePanel />
    </section>
  </main>
</template>
