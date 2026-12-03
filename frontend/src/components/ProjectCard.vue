<script setup>
import { computed } from 'vue'
import {
  Activity,
  BookOpen,
  Boxes,
  Clapperboard,
  Database,
  ExternalLink,
  Github,
  Route,
  ShieldCheck,
  ShoppingBag,
  Wallet,
} from 'lucide-vue-next'
import { RouterLink } from 'vue-router'

const props = defineProps({
  project: { type: Object, required: true },
})

const iconMap = { Activity, BookOpen, Boxes, Clapperboard, Database, Route, ShieldCheck, ShoppingBag, Wallet }

const accents = {
  sky: {
    tile: 'bg-sky-500/10 text-sky-500 ring-sky-500/20 group-hover:bg-sky-500 group-hover:text-white group-hover:ring-sky-500',
    glow: 'from-sky-500/25',
  },
  violet: {
    tile: 'bg-violet-500/10 text-violet-500 ring-violet-500/20 group-hover:bg-violet-500 group-hover:text-white group-hover:ring-violet-500',
    glow: 'from-violet-500/25',
  },
  emerald: {
    tile: 'bg-emerald-500/10 text-emerald-500 ring-emerald-500/20 group-hover:bg-emerald-500 group-hover:text-white group-hover:ring-emerald-500',
    glow: 'from-emerald-500/25',
  },
  amber: {
    tile: 'bg-amber-500/10 text-amber-500 ring-amber-500/20 group-hover:bg-amber-500 group-hover:text-white group-hover:ring-amber-500',
    glow: 'from-amber-500/25',
  },
  rose: {
    tile: 'bg-rose-500/10 text-rose-500 ring-rose-500/20 group-hover:bg-rose-500 group-hover:text-white group-hover:ring-rose-500',
    glow: 'from-rose-500/25',
  },
  indigo: {
    tile: 'bg-indigo-500/10 text-indigo-500 ring-indigo-500/20 group-hover:bg-indigo-500 group-hover:text-white group-hover:ring-indigo-500',
    glow: 'from-indigo-500/25',
  },
  fuchsia: {
    tile: 'bg-fuchsia-500/10 text-fuchsia-500 ring-fuchsia-500/20 group-hover:bg-fuchsia-500 group-hover:text-white group-hover:ring-fuchsia-500',
    glow: 'from-fuchsia-500/25',
  },
}

const icon = computed(() => iconMap[props.project.icon] || Boxes)
const accent = computed(() => accents[props.project.accent] || accents.sky)
</script>

<template>
  <article
    class="group relative flex h-full animate-fade-up flex-col overflow-hidden rounded-2xl border border-slate-200/80 bg-white/80 p-6 shadow-sm backdrop-blur transition-all duration-300 hover:-translate-y-1.5 hover:border-slate-300/80 hover:shadow-xl hover:shadow-slate-900/5 dark:border-white/10 dark:bg-slate-900/60 dark:hover:border-white/20 dark:hover:shadow-black/40"
  >
    <!-- Hover 时的高光渐变 -->
    <div
      class="pointer-events-none absolute inset-x-0 -top-24 h-44 bg-gradient-to-b to-transparent opacity-0 blur-2xl transition-opacity duration-500 group-hover:opacity-100"
      :class="accent.glow"
    ></div>

    <div class="relative flex items-start justify-between">
      <div
        class="grid h-12 w-12 place-items-center rounded-xl ring-1 transition-colors duration-300"
        :class="accent.tile"
      >
        <component :is="icon" :size="22" :stroke-width="2" />
      </div>

      <span
        v-if="project.badge"
        class="inline-flex items-center gap-1 rounded-full border border-slate-200/80 px-2 py-0.5 text-[10px] font-semibold tracking-wider text-slate-400 dark:border-white/10 dark:text-slate-400"
      >
        <span class="h-1 w-1 rounded-full bg-emerald-500"></span>
        {{ project.badge }}
      </span>
    </div>

    <h3 class="relative mt-5 text-lg font-semibold tracking-tight">{{ project.name }}</h3>
    <p class="relative mt-2 line-clamp-2 text-sm leading-6 text-slate-500 dark:text-slate-400">
      {{ project.description }}
    </p>

    <div class="relative mt-5 flex flex-wrap gap-1.5">
      <span
        v-for="tag in project.tags"
        :key="tag"
        class="rounded-md bg-slate-100 px-2 py-0.5 text-[11px] font-medium text-slate-600 dark:bg-white/5 dark:text-slate-300"
      >
        {{ tag }}
      </span>
    </div>

    <div class="relative mt-auto flex items-center gap-2 pt-6">
      <RouterLink
        v-if="project.route"
        :to="project.route"
        class="inline-flex flex-1 items-center justify-center gap-1.5 rounded-lg bg-slate-900 px-3 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-700 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
      >
        {{ project.actionLabel || '进入服务' }}
        <ExternalLink :size="14" />
      </RouterLink>
      <a
        v-else-if="project.demoUrl"
        :href="project.demoUrl"
        target="_blank"
        rel="noreferrer"
        class="inline-flex flex-1 items-center justify-center gap-1.5 rounded-lg bg-slate-900 px-3 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-700 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
      >
        在线预览
        <ExternalLink :size="14" />
      </a>
      <span
        v-else
        class="inline-flex flex-1 cursor-not-allowed items-center justify-center rounded-lg bg-slate-100 px-3 py-2 text-xs font-medium text-slate-400 dark:bg-white/5"
      >
        暂无预览
      </span>

      <a
        v-if="project.repoUrl"
        :href="project.repoUrl"
        target="_blank"
        rel="noreferrer"
        class="inline-flex items-center justify-center gap-1.5 rounded-lg border border-slate-200 px-3 py-2 text-xs font-medium text-slate-600 transition-colors hover:border-slate-300 hover:bg-slate-50 dark:border-white/10 dark:text-slate-300 dark:hover:bg-white/5"
      >
        <Github :size="14" />
        源码
      </a>
    </div>
  </article>
</template>
