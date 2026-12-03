<script setup>
import { computed } from 'vue'
import { Activity, ArrowRight, Github, Sparkles } from 'lucide-vue-next'
import { RouterLink } from 'vue-router'
import ProjectCard from '../components/ProjectCard.vue'
import ServiceMonitor from '../components/ServiceMonitor.vue'
import { projects } from '../data/projects'

const GITHUB_PROFILE = 'https://github.com/yourname'

const techStackCount = computed(() => new Set(projects.flatMap((project) => project.tags)).size)
const stats = computed(() => [
  { label: '开源项目', value: projects.length },
  { label: '技术栈', value: techStackCount.value },
  { label: '服务监控', value: '实时' },
])
</script>

<template>
  <main>
    <!-- Hero -->
    <section class="relative mx-auto max-w-6xl px-6 pb-16 pt-16 sm:pt-24">
      <div class="animate-fade-up">
        <span
          class="inline-flex items-center gap-2 rounded-full border border-slate-200/80 bg-white/70 px-3 py-1 text-[11px] font-medium text-slate-500 backdrop-blur dark:border-white/10 dark:bg-white/5 dark:text-slate-400"
        >
          <Sparkles :size="13" class="text-sky-500" />
          个人开发者 · 作品与基础设施
        </span>

        <h1 class="mt-6 max-w-3xl text-4xl font-semibold leading-[1.15] tracking-tight sm:text-6xl">
          把每一个想法，
          <span
            class="bg-gradient-to-r from-sky-500 via-cyan-500 to-emerald-500 bg-clip-text text-transparent"
          >
            部署成可访问的地址。
          </span>
        </h1>

        <p class="mt-6 max-w-2xl text-base leading-7 text-slate-500 dark:text-slate-400">
          这里汇集了我开发的项目与服务。除了导航，页面还会实时读取 Nacos 注册中心的数据，
          展示每个微服务的实例数量与健康状态。
        </p>

        <div class="mt-8 flex flex-wrap items-center gap-3">
          <a
            href="#projects"
            class="inline-flex items-center gap-2 rounded-xl bg-slate-900 px-5 py-2.5 text-sm font-medium text-white shadow-lg shadow-slate-900/10 transition-transform hover:-translate-y-0.5 hover:bg-slate-700 dark:bg-white dark:text-slate-900 dark:shadow-black/20 dark:hover:bg-slate-200"
          >
            浏览项目
            <ArrowRight :size="16" />
          </a>
          <a
            href="#services"
            class="inline-flex items-center gap-2 rounded-xl border border-slate-200 bg-white/70 px-5 py-2.5 text-sm font-medium text-slate-700 backdrop-blur transition-colors hover:border-slate-300 hover:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-200 dark:hover:bg-white/10"
          >
            <Activity :size="16" class="text-emerald-500" />
            查看服务状态
          </a>
        </div>

        <dl
          class="mt-12 grid max-w-lg grid-cols-3 gap-4 border-t border-slate-200/70 pt-6 dark:border-white/10"
        >
          <div v-for="stat in stats" :key="stat.label">
            <dt class="text-xs text-slate-400">{{ stat.label }}</dt>
            <dd class="mt-1 text-2xl font-semibold tracking-tight tabular-nums">{{ stat.value }}</dd>
          </div>
        </dl>
      </div>
    </section>

    <!-- 项目导航 -->
    <section id="projects" class="mx-auto max-w-6xl scroll-mt-24 px-6 py-14">
      <div class="flex flex-wrap items-end justify-between gap-4">
        <div>
          <p class="text-[11px] font-semibold uppercase tracking-[0.2em] text-sky-500">Projects</p>
          <h2 class="mt-2 text-2xl font-semibold tracking-tight sm:text-3xl">项目导航</h2>
          <p class="mt-2 text-sm text-slate-500 dark:text-slate-400">
            点击卡片按钮直达线上 Demo 或站内服务，卡片支持悬浮交互。
          </p>
        </div>

        <a
          :href="GITHUB_PROFILE"
          target="_blank"
          rel="noreferrer"
          class="inline-flex items-center gap-2 rounded-lg border border-slate-200 bg-white/70 px-3 py-2 text-xs font-medium text-slate-600 transition-colors hover:border-slate-300 hover:bg-white dark:border-white/10 dark:bg-white/5 dark:text-slate-300 dark:hover:bg-white/10"
        >
          <Github :size="15" />
          GitHub 主页
        </a>
      </div>

      <div class="mt-8 grid gap-5 sm:grid-cols-2 lg:grid-cols-3">
        <ProjectCard
          v-for="(project, index) in projects"
          :key="project.id"
          :project="project"
          :style="{ animationDelay: `${index * 60}ms` }"
        />
      </div>

      <div class="mt-8 text-center">
        <RouterLink
          to="/novels"
          class="inline-flex items-center gap-1.5 text-xs font-medium text-sky-600 transition-colors hover:text-sky-500 dark:text-sky-400"
        >
          直接进入小说阅读
          <ArrowRight :size="14" />
        </RouterLink>
      </div>
    </section>

    <!-- 微服务监控 -->
    <ServiceMonitor />
  </main>
</template>
