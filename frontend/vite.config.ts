import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// 開發時前端跑在 5173，API 轉送到後端 8080；正式環境前端建置成果由後端直接提供。
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://127.0.0.1:8080',
    },
  },
  build: {
    chunkSizeWarningLimit: 1600,
  },
})
