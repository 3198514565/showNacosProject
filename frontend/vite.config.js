import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      // 小说服务（novel-service，8089）
      '/api/novels': {
        target: 'http://127.0.0.1:8089',
        changeOrigin: true,
      },
      // 娱乐媒体（漫画 / 图片 / 视频，同样由 novel-service 提供）
      '/api/media': {
        target: 'http://127.0.0.1:8089',
        changeOrigin: true,
      },
      // 小说转漫画（分镜项目与条漫阅读，同样由 novel-service 提供）
      '/api/comics': {
        target: 'http://127.0.0.1:8089',
        changeOrigin: true,
      },
      // AI 内容生成与 ComfyUI 对接（novel-service，8089）
      '/api/generate': {
        target: 'http://127.0.0.1:8089',
        changeOrigin: true,
      },
      // 用户设置（主题 / 词库 / 搜索模板，novel-service，8089）
      '/api/settings': {
        target: 'http://127.0.0.1:8089',
        changeOrigin: true,
      },
      // 个人门户的微服务监控接口（monitor-service，8088）
      '/api/monitor': {
        target: 'http://127.0.0.1:8088',
        changeOrigin: true,
      },
      // 兜底：其他未匹配的 /api 请求发给 monitor-service
      '/api': {
        target: 'http://127.0.0.1:8088',
        changeOrigin: true,
      },
    },
  },
})