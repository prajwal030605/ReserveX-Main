// Run separately with Node and Chromium. Playwright intercepts every request, including API reads.
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import { mkdtempSync, readFileSync, readdirSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { chromium, expect } from '@playwright/test'

const scratch = mkdtempSync(join(tmpdir(), 'reservex-web-'))
const staging = join(scratch, 'Static demo')
const service = 'https://reservex-fixture.onrender.com'
const build = origin => spawnSync(process.execPath, ['scripts/vercel.mjs', origin, staging], { encoding: 'utf8' })
let browser
try {
  for (const input of ['http://api.onrender.com', service + '/api', service + '.example.test',
    service + '?q=query', 'https://user@api.onrender.com', 'https://*.onrender.com']) {
    assert.equal(build(input).status, 1)
    assert.deepEqual(readdirSync(scratch), [])
  }
  const release = build(service)
  assert.equal(release.status, 0, release.stdout + release.stderr)
  assert.equal(build(service).status, 1, 'Do not overwrite an existing deployment directory')
  assert.deepEqual(readdirSync(staging).sort(), ['dist', 'vercel.json'])
  const config = JSON.parse(readFileSync(join(staging, 'vercel.json')))
  assert.equal(config.outputDirectory, 'dist')
  assert.deepEqual(config.rewrites[0], { source: '/api/:path*', destination: service + '/api/:path*' })
  assert.deepEqual(config.headers, [{ source: '/api/:path*', headers: [{ key: 'x-vercel-enable-rewrite-caching', value: '0' }] }])
  assert(config.rewrites.slice(1).every(route => route.destination === '/index.html'
    && /^\/(?:events|shows|checkout|bookings|account|login|register|status|organizer|admin)(?:$|\/)/.test(route.source)))
  console.log('PASS fixed API origin, no rewrite caching, separate static output, no catch-all fallback')

  const showId = randomUUID()
  const now = Date.now()
  const date = offset => new Date(now + offset * 86400000).toISOString()
  const plan = {
    showId, eventId: randomUUID(), title: 'Local fixture', venueName: 'Test venue', city: 'Delhi',
    timezone: 'Asia/Kolkata', serverNow: date(0), salesOpenAt: date(-1), salesCloseAt: date(1),
    startsAt: date(2), cancelUntil: date(1),
    seats: [{ id: randomUUID(), label: 'A6', sectionName: 'Front', rowLabel: 'A', seatNo: 6, x: 1, y: 1,
      segment: 1, accessible: false, pricePaise: 10000, state: 'AVAILABLE' }],
  }
  const baseURL = 'https://reservex.test'
  browser = await chromium.launch()
  const page = await browser.newPage({ baseURL, viewport: { width: 390, height: 844 } })
  const writes = [], sockets = []
  let catalog = 0, health = 0, reads = 0, profiles = 0
  await page.routeWebSocket(/.*/, socket => { sockets.push(socket.url()) })
  await page.route('**/*', route => {
    const request = route.request()
    const { origin, pathname } = new URL(request.url())
    if (request.method() !== 'GET') writes.push(pathname)
    if (origin !== baseURL || request.method() !== 'GET') return route.abort()
    const waking = () => route.fulfill({ contentType: 'text/html', body: '<h1>Proxy information</h1>' })
    if (pathname === '/api/v1/events') return ++catalog === 1 ? waking()
      : route.fulfill({ json: { items: [], nextCursor: null } })
    if (pathname === '/api/v1/health') return ++health === 1 ? waking()
      : route.fulfill({ json: { status: 'UP', database: 'UP' } })
    if (pathname === '/api/v1/me') {
      profiles++
      return route.fulfill({ status: 401, json: { code: 'SIGN_IN_REQUIRED' } })
    }
    if (pathname === '/api/v1/shows/' + showId + '/seats') {
      if (++reads > 1) plan.seats[0].state = 'HELD'
      return route.fulfill({ json: plan })
    }
    if (request.isNavigationRequest()) return route.fulfill({ path: join(staging, 'dist/index.html') })
    if (/^\/(?:assets\/|ticket\.svg)/.test(pathname)) return route.fulfill({ path: join(staging, 'dist', pathname) })
    return route.abort()
  })
  for (const [path, title] of [['/', 'No events found'], ['/status', 'All systems ready']]) {
    await page.goto(path)
    await expect(page.getByText(/about a minute/)).toBeVisible()
    await expect(page.getByText(/Proxy information|port 8080/)).toHaveCount(0)
    await page.getByRole('button', { name: 'Try again' }).click()
    await expect(page.getByRole('heading', { name: title })).toBeVisible()
  }
  assert.deepEqual([catalog, health], [2, 2])
  console.log('PASS waking catalog and status recover with a single explicit retry')

  await page.goto('/register')
  await expect(page.getByText(/@example\.test address/)).toBeVisible()
  assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.getByLabel('Display name').fill('Fictional customer')
  await page.getByLabel('Email address').fill('user@example.test.invalid')
  await page.getByLabel('Password', { exact: true }).fill(randomUUID())
  await page.getByRole('button', { name: 'Create account' }).click()
  await expect(page.getByRole('alert')).toContainText('ending in @example.test')
  console.log('PASS registration blocks a different email domain before any write')

  await page.clock.install()
  await page.goto('/shows/' + showId + '/seats')
  await expect(page.getByText('Checking every 5 seconds.', { exact: true })).toBeVisible()
  const seat = page.getByRole('button', { name: / A6,/ })
  await expect(seat).toHaveAccessibleName(/available/i)
  await page.clock.fastForward(6000)
  await expect(seat).toHaveAccessibleName(/held/i)
  assert.deepEqual([profiles, reads], [1, 2])
  await page.context().setOffline(true)
  await page.clock.fastForward(12000)
  assert.equal(reads, 2)
  await page.context().setOffline(false)
  await expect.poll(() => profiles).toBe(2)
  await expect.poll(() => reads).toBe(3)
  assert.deepEqual(sockets, [])
  assert.deepEqual(writes, [])
  console.log('PASS polling only, offline pause, full reconnect, no socket or mutation')
} finally {
  await browser?.close()
  rmSync(scratch, { recursive: true, force: true })
}
