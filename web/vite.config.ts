import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// Keep browser tests on a disposable catalog when the regular preview is already running.
const apiPort = process.env.RESERVEX_ISOLATED_API === '1' ? 8081 : 8080

export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    proxy: {
      '/api/': 'http://127.0.0.1:' + apiPort,
      '/ws/seats': { target: 'ws://127.0.0.1:' + apiPort, ws: true },
    },
  },
  preview: { host: '127.0.0.1', port: 4173, strictPort: true },
})
