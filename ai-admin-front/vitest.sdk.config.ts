import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'

export default defineConfig({
  define: {
    __REACHAI_EMBED_SDK__: false,
  },
  plugins: [vue({ template: { transformAssetUrls: { includeAbsolute: false } } })],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src'),
    },
  },
  test: {
    environment: 'happy-dom',
    include: ['src/sdk/**/*.test.ts', 'src/conversation/components/**/*.test.ts', 'src/views/EmployeePortal.test.ts', 'src/views/portal/**/*.test.ts', 'src/components/memory/**/*.test.ts', 'src/components/agent/agentEmbed.test.ts'],
    css: false,
  },
})
