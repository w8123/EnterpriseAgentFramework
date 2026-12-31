import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'

export default defineConfig({
  plugins: [vue({ template: { transformAssetUrls: { includeAbsolute: false } } })],
  resolve: { alias: { '@': resolve(__dirname, 'src') } },
  test: {
    environment: 'happy-dom',
    include: ['src/utils/traceLabels.test.ts', 'src/views/runops/**/*.test.ts', 'src/views/automation/**/*.test.ts'],
    css: false,
  },
})
