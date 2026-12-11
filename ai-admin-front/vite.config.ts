import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'
import { embedChatDevMiddleware } from './scripts/embed-chat-dev-middleware.mjs'
import { forwardDevOrigin } from './scripts/forward-dev-origin.mjs'
import { browserBundleVersion } from './scripts/embed-chat-browser-bundle.mjs'

const sdkDir = resolve(__dirname, 'dist-sdk/embed-chat')
let sdkVersion = ''
try { sdkVersion = browserBundleVersion(sdkDir) } catch { /* dev server can start before SDK is built */ }

export default defineConfig(({ command }) => {
  if (command === 'build' && !sdkVersion) {
    throw new Error('Embed SDK is not built; run npm run build:sdk before building the admin frontend')
  }
  return {
  define: {
    __REACHAI_EMBED_SDK__: false,
    // Development SDK output can be rebuilt while Vite keeps running.
    __REACHAI_EMBED_BROWSER_VERSION__: JSON.stringify(command === 'build' ? sdkVersion : ''),
  },
  plugins: [
    vue(),
    {
      name: 'reachai-embed-chat-bundle-manifest',
      apply: 'build',
      generateBundle() {
        this.emitFile({
          type: 'asset',
          fileName: 'sdk/embed-chat/manifest.json',
          source: JSON.stringify({ version: sdkVersion }) + '\n',
        })
      },
    },
    {
      name: 'reachai-embed-chat-dev-assets',
      apply: 'serve',
      configureServer(server) {
        server.middlewares.use(embedChatDevMiddleware(resolve(__dirname, 'dist-sdk/embed-chat')))
      },
    },
  ],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src'),
    },
  },
  server: {
    // 常见排除段：如 2931–3030、5100–5199（本机 netsh 可见），落在段内会 EACCES
    port: 5200,
    // SDK 构建会替换此目录；开发服务器只读取产物，不应监视构建中的临时文件。
    watch: { ignored: ['**/dist-sdk/**'] },
    proxy: {
      '^/mcp(/.*)?$': {
        target: process.env.VITE_CONTROL_API_TARGET || 'http://localhost:18603',
        changeOrigin: true,
        timeout: 600_000,
        proxyTimeout: 600_000,
        configure(proxy) {
          proxy.on('proxyReq', forwardDevOrigin)
        },
      },
      /** Knowledge console routes go through Control, which checks the platform session. */
      '/ai': {
        target: process.env.VITE_CONTROL_API_TARGET || 'http://localhost:18603',
        changeOrigin: true,
      },
      /** reachai-control-service：统一收口 /api，避免前端直连 Runtime/Capability 内部服务 */
      '/api': {
        target: process.env.VITE_CONTROL_API_TARGET || 'http://localhost:18603',
        changeOrigin: true,
        timeout: 600_000,
        proxyTimeout: 600_000,
        bypass(req) {
          // SPA pages such as /api-market and /api-graph share the /api prefix.
          // Browser document navigations must still resolve to Vue Router; XHR/fetch
          // requests use JSON-oriented Accept headers and continue to Control.
          const accept = String(req.headers.accept || '')
          if (accept.includes('text/html')) {
            return '/index.html'
          }
        },
        configure(proxy) {
          proxy.on('proxyReq', forwardDevOrigin)
          // SSE：禁止中间层缓冲，保证 message.delta 按帧到达浏览器
          proxy.on('proxyRes', (proxyRes, _req, res) => {
            const contentType = String(proxyRes.headers['content-type'] || '')
            if (!contentType.includes('text/event-stream')) return
            res.setHeader('Cache-Control', 'no-cache, no-transform')
            res.setHeader('X-Accel-Buffering', 'no')
            // 压缩会缓冲整包，SSE 必须 identity
            if (proxyRes.headers['content-encoding']) {
              delete proxyRes.headers['content-encoding']
            }
          })
        },
      },
      /** Model console routes go through Control, which checks the platform session. */
      '^/model/(templates|instances|chat|catalog)(/.*)?(\\?.*)?$': {
        target: process.env.VITE_CONTROL_API_TARGET || 'http://localhost:18603',
        changeOrigin: true,
        bypass(req) {
          // SPA routes share /model/instances*; keep HTML navigations on the Vite app.
          const accept = String(req.headers.accept || '')
          if (accept.includes('text/html')) {
            return '/index.html'
          }
        },
      },
    },
  },
  }
})
