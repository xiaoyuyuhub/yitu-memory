import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 静态入口在容器启动时写入 HTML base。相对构建路径保证改前缀时 JS、CSS 和动态 chunk 继续可用。
export default defineConfig({ base: './', plugins: [vue()] })
