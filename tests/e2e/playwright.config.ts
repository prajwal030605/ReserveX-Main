import { fileURLToPath } from 'node:url'
import { defineConfig } from '@playwright/test'

const baseURL = 'http://127.0.0.1:4173'

export default defineConfig({
  testDir: '.',
  // Discovery counts and reservation writes exercise the same two seeded performances.
  workers: 1,
  outputDir: 'test-results',
  use: { baseURL, screenshot: 'only-on-failure' },
  webServer: {
    cwd: fileURLToPath(new URL('../../', import.meta.url)),
    command: 'npm run preview --workspace web',
    url: baseURL,
    reuseExistingServer: false,
  },
})
