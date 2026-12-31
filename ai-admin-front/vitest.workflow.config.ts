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
      'src/views/workflow/**/*.test.ts',
      'src/views/agent/**/*.test.ts',
      'src/views/prompt/**/*.test.ts',
      'src/components/prompt/**/*.test.ts',
      'src/components/agent/**/*.test.ts',
      'src/utils/promptReference.test.ts',
      'src/utils/studio*.test.ts',
      'src/utils/studio/**/*.test.ts',
      'src/utils/workflowTemplates.test.ts',
      'src/utils/workflowExchange.test.ts',
      'src/utils/workflowJavaCodegen.test.ts',
      'src/utils/workflowPolyglotCodegen.test.ts',
      'src/utils/workflowCodegenParity.test.ts',
      'src/utils/workflowSdkExport.test.ts',
      'src/utils/workflowP1StudioCodegen.test.ts',
      'src/utils/workflowBatchRunner.test.ts',
      'src/utils/workflowGraphDiff*.test.ts',
      'src/utils/workflowForeignImport/**/*.test.ts',
    ],
    css: false,
  },
})
