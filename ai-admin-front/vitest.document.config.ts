import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'
export default defineConfig({
  plugins: [vue()],
  define: { __REACHAI_EMBED_SDK__: false },
  resolve: { alias: { '@': resolve(__dirname, 'src') } },
  test: {
    environment: 'happy-dom',
    include: ['src/documents/**/*.test.ts', 'src/interaction/**/*.test.ts', 'src/sdk/document.test.ts'],
    css: false,
  },
})
