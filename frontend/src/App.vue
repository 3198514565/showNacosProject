<script setup>
import { Github, Terminal } from 'lucide-vue-next'
import { RouterLink, RouterView } from 'vue-router'
import ThemeToggle from './components/ThemeToggle.vue'

const GITHUB_PROFILE = 'https://github.com/yourname'
const currentYear = new Date().getFullYear()
</script>

<template>
  <div id="top" class="relative min-h-screen overflow-x-hidden">
    <!-- 背景装饰 -->
    <div class="pointer-events-none fixed inset-0 -z-20 bg-grid"></div>
    <div
      class="pointer-events-none fixed -top-48 left-1/2 -z-10 h-[34rem] w-[34rem] -translate-x-1/2 rounded-full bg-sky-400/20 blur-3xl dark:bg-sky-500/10"
    ></div>
    <div
      class="pointer-events-none fixed -right-40 top-1/3 -z-10 h-[26rem] w-[26rem] rounded-full bg-emerald-400/10 blur-3xl dark:bg-emerald-500/10"
    ></div>

    <header
      class="sticky top-0 z-40 border-b border-slate-200/60 bg-white/70 backdrop-blur-xl dark:border-white/5 dark:bg-slate-950/60"
    >
      <div class="mx-auto flex h-16 max-w-6xl items-center justify-between px-6">
        <RouterLink to="/" class="flex items-center gap-2.5">
          <span
            class="grid h-9 w-9 place-items-center rounded-xl bg-slate-900 text-white shadow-lg shadow-slate-900/20 dark:bg-white dark:text-slate-900"
          >
            <Terminal :size="18" :stroke-width="2.2" />
          </span>
          <span class="text-sm font-semibold tracking-tight">Dev.Showcase</span>
        </RouterLink>

        <nav class="hidden items-center gap-1 sm:flex">
          <RouterLink
            :to="{ path: '/', hash: '#projects' }"
            class="rounded-lg px-3 py-1.5 text-sm text-slate-600 transition-colors hover:bg-slate-100 hover:text-slate-900 dark:text-slate-300 dark:hover:bg-white/5 dark:hover:text-white"
          >
            项目
          </RouterLink>
          <RouterLink
            to="/entertainment"
            class="rounded-lg px-3 py-1.5 text-sm text-slate-600 transition-colors hover:bg-slate-100 hover:text-slate-900 dark:text-slate-300 dark:hover:bg-white/5 dark:hover:text-white"
            active-class="bg-slate-100 text-slate-900 dark:bg-white/10 dark:text-white"
          >
            娱乐
          </RouterLink>
          <RouterLink
            to="/novel-comics"
            class="rounded-lg px-3 py-1.5 text-sm text-slate-600 transition-colors hover:bg-slate-100 hover:text-slate-900 dark:text-slate-300 dark:hover:bg-white/5 dark:hover:text-white"
            active-class="bg-slate-100 text-slate-900 dark:bg-white/10 dark:text-white"
          >
            小说漫画
          </RouterLink>
          <RouterLink
            to="/comic-lab"
            class="rounded-lg px-3 py-1.5 text-sm text-slate-600 transition-colors hover:bg-slate-100 hover:text-slate-900 dark:text-slate-300 dark:hover:bg-white/5 dark:hover:text-white"
            active-class="bg-slate-100 text-slate-900 dark:bg-white/10 dark:text-white"
          >
            靶场审计
          </RouterLink>
          <RouterLink
            :to="{ path: '/', hash: '#services' }"
            class="rounded-lg px-3 py-1.5 text-sm text-slate-600 transition-colors hover:bg-slate-100 hover:text-slate-900 dark:text-slate-300 dark:hover:bg-white/5 dark:hover:text-white"
          >
            服务监控
          </RouterLink>
        </nav>

        <div class="flex items-center gap-2">
          <a
            :href="GITHUB_PROFILE"
            target="_blank"
            rel="noreferrer"
            aria-label="GitHub 主页"
            class="grid h-9 w-9 place-items-center rounded-lg border border-slate-200 bg-white text-slate-600 transition-colors hover:border-slate-300 hover:text-slate-900 dark:border-white/10 dark:bg-white/5 dark:text-slate-300 dark:hover:bg-white/10 dark:hover:text-white"
          >
            <Github :size="17" />
          </a>
          <ThemeToggle />
        </div>
      </div>
    </header>

    <RouterView />

    <footer class="border-t border-slate-200/60 dark:border-white/5">
      <div
        class="mx-auto flex max-w-6xl flex-col items-center justify-between gap-3 px-6 py-8 text-xs text-slate-400 sm:flex-row"
      >
        <p>© {{ currentYear }} Dev.Showcase · 用代码记录每一次实践</p>
        <p class="font-mono">Vue 3 · Tailwind CSS · Spring Boot 3 · Nacos</p>
      </div>
    </footer>
  </div>
</template>
