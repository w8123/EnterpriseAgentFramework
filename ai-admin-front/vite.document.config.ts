import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { wordKernel } from './scripts/word-kernel.mjs'
import { resolve } from 'path'
export default defineConfig({
  publicDir: false,
  plugins: [vue(), wordKernel()],
  define: { 'process.env.NODE_ENV': JSON.stringify('production'), __REACHAI_EMBED_SDK__: true },
  resolve: { alias: { '@': resolve(__dirname, 'src') } },
  build: {
    rollupOptions: { output: { inlineDynamicImports: true } },
    outDir: 'dist-sdk/documents',
    emptyOutDir: true,
    lib: {
      entry: resolve(__dirname, 'src/sdk/document.ts'),
      name: 'ReachAIDocuments',
      formats: ['es', 'umd'],
      cssFileName: 'style',
      fileName: (format) => (format === 'umd' ? 'reachai-documents.umd.js' : 'index.mjs'),
    },
  },
})
