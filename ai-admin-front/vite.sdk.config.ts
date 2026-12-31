import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'

export default defineConfig({
  publicDir: false,
  define: {
    __REACHAI_EMBED_SDK__: true,
    // UMD 浏览器宿主没有 Node process；必须编译期替换，否则 ReachAI 全局导出为空
    'process.env.NODE_ENV': JSON.stringify('production'),
  },
  plugins: [
    vue({
      features: {
        // Windows and Linux must produce the same scoped CSS IDs in the offline SDK.
        componentIdGenerator: (path, source, production, hash) =>
          hash(path + (production ? source.replace(/\r\n/g, '\n') : '')),
      },
      customElement: /ReachAiChatElement\.ce\.vue$/,
    }),
  ],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src'),
    },
  },
  build: {
    outDir: 'dist-sdk/embed-chat',
    emptyOutDir: true,
    lib: {
      entry: resolve(__dirname, 'src/sdk/index.ts'),
      name: 'ReachAI',
      formats: ['es', 'cjs', 'umd'],
      cssFileName: 'style',
      fileName: (format) => {
        if (format === 'umd') return 'reachai-chat-embed.umd.js'
        if (format === 'cjs') return 'index.cjs'
        return 'index.mjs'
      },
    },
    rollupOptions: {
      external: ['element-plus'],
      output: {
        inlineDynamicImports: true,
        assetFileNames: (assetInfo) => {
          const name = assetInfo.names?.[0] || assetInfo.name || 'asset'
          if (/\.(webp|png|jpe?g|gif|svg)$/i.test(name)) {
            return '[name][extname]'
          }
          if (name.endsWith('.css') || assetInfo.name === 'style.css') {
            return 'style.css'
          }
          return 'assets/[name]-[hash][extname]'
        },
      },
    },
  },
})
