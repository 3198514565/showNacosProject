import { createRouter, createWebHistory } from 'vue-router'

const routes = [
  {
    path: '/',
    name: 'home',
    component: () => import('../views/HomeView.vue'),
  },
  {
    path: '/entertainment',
    name: 'entertainment',
    component: () => import('../views/EntertainmentView.vue'),
  },
  {
    path: '/comic-lab',
    name: 'comic-lab',
    component: () => import('../views/ComicLabView.vue'),
  },
  {
    path: '/novel-comics',
    name: 'novel-comics',
    component: () => import('../views/NovelComicView.vue'),
  },
  {
    path: '/novels',
    name: 'novels',
    component: () => import('../views/NovelLibraryView.vue'),
  },
  {
    path: '/novels/online',
    name: 'novel-online',
    component: () => import('../views/NovelOnlineReaderView.vue'),
  },
  {
    path: '/novels/:id',
    name: 'novel-reader',
    component: () => import('../views/NovelReaderView.vue'),
    props: true,
  },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior(to, from, savedPosition) {
    if (to.hash) {
      return { el: to.hash, top: 84, behavior: 'smooth' }
    }
    if (savedPosition) {
      return savedPosition
    }
    return { top: 0 }
  },
})

export default router
