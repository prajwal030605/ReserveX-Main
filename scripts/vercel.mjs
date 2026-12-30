// Build locally and upload only the new staging directory. Never upload the repository root.
import { execFileSync } from 'node:child_process'
import { mkdirSync, readdirSync, realpathSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = realpathSync(fileURLToPath(new URL('../', import.meta.url)))
const [origin, destination] = process.argv.slice(2)
// Accept a single literal Render hostname, with no path, port, query, credentials or wildcard.
if (process.argv.length !== 4 || !/^https:\/\/[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.onrender\.com$/.test(origin)) {
  throw new Error('Usage: node scripts/vercel.mjs https://<service>.onrender.com <new-directory-outside-repo>')
}
const staging = resolve(destination)
const parent = realpathSync(dirname(staging))
if (parent === root || parent.startsWith(root + sep)) throw new Error('Choose a location outside the repository.')
mkdirSync(staging) // Never reuse a folder with stale assets, secrets or another Vercel project link.
const dist = join(staging, 'dist')
execFileSync('npm', ['run', 'build', '--workspace', 'web', '--', '--mode', 'portfolio', '--outDir', dist], {
  cwd: root, stdio: 'inherit',
})

// Only publish known browser outputs. In particular, exclude source maps and hidden files.
for (const item of readdirSync(dist, { recursive: true, withFileTypes: true })) {
  const path = join(item.parentPath, item.name).slice(dist.length + 1).split(sep).join('/')
  if (item.isDirectory() && ['events', 'assets'].includes(path)) continue
  if (item.isFile() && /^(?:index\.html|ticket\.svg|events\/[a-z-]+\.jpg|assets\/[\w-][\w.-]*\.(?:js|css|svg|woff2))$/.test(path)) continue
  throw new Error('Unexpected file in static output. Review the staging folder before deploying.')
}

// Match browser routes only. Missing images under /events, API errors and /ws must never return HTML.
const pages = [
  '/events', '/events/:id([0-9a-fA-F-]+)', '/shows/:id/seats',
  '/checkout/:id', '/checkout/:id/pay', '/bookings/:path*',
  '/account', '/login', '/register', '/status', '/organizer/:path*', '/admin/:path*',
]
const config = {
  framework: null, installCommand: '', buildCommand: '', outputDirectory: 'dist',
  headers: [{ source: '/api/:path*', headers: [{ key: 'x-vercel-enable-rewrite-caching', value: '0' }] }],
  rewrites: [
    { source: '/api/:path*', destination: origin + '/api/:path*' },
    ...pages.map(source => ({ source, destination: '/index.html' })),
  ],
}
writeFileSync(join(staging, 'vercel.json'), JSON.stringify(config, null, 2) + '\n', { flag: 'wx' })
console.log('Static preview ready in', staging)
