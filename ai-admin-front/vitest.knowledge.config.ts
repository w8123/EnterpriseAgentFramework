import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'

export default defineConfig({
  plugins: [vue({ template: { transformAssetUrls: { includeAbsolute: false } } })],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src'),
    },
  },
  test: {
    environment: 'happy-dom',
    include: [
      'src/views/biz-index/*.test.ts',
      'src/utils/documentImport.test.ts',
      'src/components/DocumentImportJobCard.test.ts',
      'src/views/knowledge/knowledgeDetailModel.test.ts',
      'src/views/knowledge/KnowledgeQuality.test.ts',
      'src/views/knowledge/KnowledgeSettingsTab.test.ts',
      'src/views/knowledge/KnowledgeFilesTab.test.ts',
      'src/views/knowledge/knowledgeDependencyNotices.test.ts',
      'src/views/FileDetail.test.ts',
    ],
    css: false,
  },
})
