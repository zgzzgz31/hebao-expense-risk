import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://localhost:8080'
    }
  },
  build: {
    chunkSizeWarningLimit: 900,
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (id.includes('node_modules/echarts') || id.includes('node_modules/zrender')) {
            return 'echarts-vendor'
          }
          if (
            id.includes('node_modules/lodash') ||
            id.includes('node_modules/dayjs') ||
            id.includes('node_modules/@floating-ui') ||
            id.includes('node_modules/async-validator') ||
            id.includes('node_modules/@ctrl') ||
            id.includes('node_modules/@element-plus') ||
            id.includes('node_modules/@vueuse')
          ) {
            return 'ep-deps'
          }
          if (id.includes('node_modules/element-plus')) {
            return 'element-plus'
          }
          if (
            id.includes('node_modules/vue') ||
            id.includes('node_modules/pinia') ||
            id.includes('node_modules/axios')
          ) {
            return 'vue-vendor'
          }
        }
      }
    }
  }
})
