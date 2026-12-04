import { resolve } from 'path'
import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vitest/config'

export default defineConfig({
  plugins: [vue({ template: { transformAssetUrls: { includeAbsolute: false } } })], resolve: { alias: { '@': resolve(__dirname, 'src') } },
  test: { environment: 'happy-dom', css: false, include: [
    'src/views/workflow/studio-panels/ToolConfigPanel.test.ts',
    'src/views/workflow/studio-panels/InteractionConfigPanel.test.ts',
    'src/views/capability/source/sourceOwnerRoutes.test.ts',
  ] },
})
