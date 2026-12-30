import { randomUUID } from 'node:crypto'
import { expect, test, type Page, type WebSocketRoute } from '@playwright/test'

const password = process.env.RESERVEX_DEMO_PASSWORD
test.skip(!password, 'Requires the standard local catalog and demo accounts.')
test.use({ screenshot: 'off', trace: 'off', video: 'off' })

const seat = (page: Page, label: string) => page.getByRole('button', { name: new RegExp(' ' + label + ',') })
const live = (page: Page) => page.getByText('Live updates', { exact: true })
const holds = '/api/v1/reservations'
const channel = /\/ws\/seats\?/

function gate() {
  let release!: () => void
  const wait = new Promise<void>(resolve => { release = resolve })
  return { wait, release }
}

async function night(page: Page) {
  const guide = await (await page.request.get('/api/v1/events?city=Delhi')).json()
  expect(guide.items[0].title).toBe('Midnight Frequencies')
  const showId: string = guide.items[0].nextShow.id
  const path = '/shows/' + showId + '/seats'
  const plan = await (await page.request.get('/api/v1' + path)).json()
  const a6: string = plan.seats.find((s: { label: string }) => s.label === 'A6').id
  const held = structuredClone(plan)
  held.seats.find((s: { id: string }) => s.id === a6).state = 'HELD'
  return { showId, path, a6, plan, held }
}

test('a phone sees a real hold and release from a second session without refreshing', async ({ page, request }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const { showId, path, a6 } = await night(page)
  const frames: string[] = []
  page.on('websocket', socket => {
    if (new URL(socket.url()).pathname === '/ws/seats') {
      socket.on('framereceived', frame => frames.push(frame.payload.toString()))
    }
  })
  await page.goto(path)
  await expect(live(page)).toBeVisible()
  await seat(page, 'A5').click()
  await seat(page, 'A6').click()

  // The buyer has a separate cookie jar. Keep the watching tab visible throughout.
  const origin = new URL(page.url()).origin
  const headers = async () => ({
    Origin: origin, 'X-CSRF-TOKEN': (await (await request.get('/api/v1/auth/csrf')).json()).token,
  })
  const login = await request.post('/api/v1/auth/login', {
    headers: await headers(), data: { email: 'customer.one@demo.reservex.test', password },
  })
  expect(login.status()).toBe(200)
  const result = await request.post(holds, {
    headers: { ...await headers(), 'Idempotency-Key': randomUUID() }, data: { showId, showSeatIds: [a6] },
  })
  expect(result.status()).toBe(201)
  const { orderId } = await result.json()
  try {
    await expect(seat(page, 'A6')).toHaveAccessibleName(/Held/, { timeout: 3000 })
    await expect(seat(page, 'A5')).toHaveAttribute('aria-pressed', 'true')
    await expect(page.getByRole('alert')).toContainText('A6')
  } finally {
    const released = await request.delete(holds + '/' + orderId, { headers: await headers() })
    expect(released.status()).toBe(204)
  }
  await expect(seat(page, 'A6')).toHaveAccessibleName(/Available/, { timeout: 3000 })
  expect(frames).toHaveLength(2)
  for (const frame of frames) {
    expect(JSON.parse(frame)).toEqual({ showId, type: 'SEATS_CHANGED', seatIds: [a6], eventId: expect.any(String) })
  }
})

test('loss locks submission until fresh data, polls while reconnecting and resyncs on open', async ({ page }) => {
  const { path, plan, held } = await night(page)
  const sockets: WebSocketRoute[] = []
  const reconnect = gate()
  const firstRead = gate()
  await page.routeWebSocket(channel, async ws => {
    sockets.push(ws)
    if (sockets.length > 1) await reconnect.wait
  })
  await page.clock.install()
  await page.goto('/login?next=' + encodeURIComponent(path))
  await page.getByLabel('Email address').fill('customer.two@demo.reservex.test')
  await page.getByLabel('Password', { exact: true }).fill(password!)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(live(page)).toBeVisible()
  await seat(page, 'A5').click()
  const hold = page.getByRole('button', { name: 'Hold 1 seat', exact: true })
  await expect(hold).toBeEnabled()
  await page.clock.pauseAt(new Date(await page.evaluate(() => Date.now() + 500)))
  let reads = 0
  let writes = 0
  page.on('request', req => { if (req.method() === 'POST' && req.url().endsWith(holds)) writes++ })
  await page.route('**/api/v1' + path, async route => {
    const number = ++reads
    if (number === 1) await firstRead.wait
    await route.fulfill({ json: number === 2 ? held : plan })
  })
  try {
    await sockets[0].close()
    await expect(page.getByText(/Reconnecting/)).toBeVisible()
    await expect(page.getByText(/Seat information may be out of date/)).toBeVisible()
    await expect(hold).toBeDisabled()
    await expect.poll(() => reads).toBe(1)
    firstRead.release()
    await expect(page.getByText(/Checking every 5 seconds/)).toBeVisible()
    await expect(hold).toBeEnabled()
    // Keep the upgrade pending. Only the jittered poll can discover the change.
    await page.clock.runFor(4400)
    await expect.poll(() => sockets.length).toBe(2)
    expect(reads).toBe(1)
    await page.clock.runFor(1300)
    await expect(seat(page, 'A6')).toHaveAccessibleName(/Held/)
    expect(reads).toBe(2)
    reconnect.release()
    await expect(live(page)).toBeVisible()
    await expect(seat(page, 'A6')).toHaveAccessibleName(/Available/)
    await expect(seat(page, 'A5')).toHaveAttribute('aria-pressed', 'true')
    await page.clock.runFor(6000)
    expect(reads).toBe(3)

    // Headless contexts can all stay visible. Simulate the browser hiding this tab
    // during a second outage, then restore its native visibility before resuming.
    await sockets[1].close()
    await expect(page.getByText(/Checking every 5 seconds/)).toBeVisible()
    await expect(hold).toBeEnabled()
    expect(reads).toBe(4)
    await page.evaluate(() => {
      Object.defineProperty(document, 'visibilityState', { configurable: true, value: 'hidden' })
      Object.defineProperty(document, 'hidden', { configurable: true, value: true })
      document.dispatchEvent(new Event('visibilitychange'))
    })
    await page.clock.runFor(12000)
    expect(reads).toBe(4)
    expect(sockets).toHaveLength(2)
    await page.bringToFront()
    await page.evaluate(() => {
      Reflect.deleteProperty(document, 'visibilityState')
      Reflect.deleteProperty(document, 'hidden')
      document.dispatchEvent(new Event('visibilitychange'))
    })
    await expect(live(page)).toBeVisible()
    expect(reads).toBeGreaterThan(4)
    await expect(hold).toBeEnabled()
    expect(writes).toBe(0)
  } finally {
    firstRead.release()
    reconnect.release()
  }
})

test('out-of-order bursts trigger one read and an older reply cannot undo a later snapshot', async ({ page }) => {
  const { path, showId, a6, held, plan } = await night(page)
  let ws!: WebSocketRoute
  await page.routeWebSocket(channel, route => { ws = route })
  await page.clock.install()
  await page.goto(path)
  await expect(live(page)).toBeVisible()
  await page.clock.pauseAt(new Date(await page.evaluate(() => Date.now() + 500)))
  const older = { showId, type: 'SEATS_CHANGED', seatIds: [a6], eventId: randomUUID() }
  const newer = { ...older, eventId: randomUUID() }
  const delayed = gate()
  let reads = 0
  await page.route('**/api/v1' + path, async route => {
    const number = ++reads
    if (number === 1) await delayed.wait
    await route.fulfill({ json: number === 1 ? plan : held })
  })
  try {
    ws.send('broken frame')
    ws.send(JSON.stringify({ ...older, showId: randomUUID() }))
    await page.clock.runFor(500)
    expect(reads).toBe(0)
    for (const message of [newer, newer, older]) ws.send(JSON.stringify(message))
    await page.clock.runFor(500)
    await expect.poll(() => reads).toBe(1)
    await expect(seat(page, 'A6')).toHaveAccessibleName(/Available/)
    ws.send(JSON.stringify({ ...newer, eventId: randomUUID() }))
    await page.clock.runFor(500)
    await expect(seat(page, 'A6')).toHaveAccessibleName(/Held/)
    const late = page.waitForResponse('**/api/v1' + path)
    delayed.release()
    await (await late).finished()
    await page.clock.runFor(500)
    await expect(seat(page, 'A6')).toHaveAccessibleName(/Held/)
    expect(reads).toBe(2)
  } finally {
    delayed.release()
  }
})

test('a sustained burst during slow reads keeps at most two reads and catches up once', async ({ page }) => {
  const { path, showId, a6, held, plan } = await night(page)
  let ws!: WebSocketRoute
  await page.routeWebSocket(channel, socket => { ws = socket })
  await page.clock.install()
  await page.goto(path)
  await expect(live(page)).toBeVisible()
  await page.clock.pauseAt(new Date(await page.evaluate(() => Date.now() + 500)))
  const slow = gate()
  let reads = 0
  await page.route('**/api/v1' + path, async route => {
    const number = ++reads
    if (number <= 2) await slow.wait
    await route.fulfill({ json: number <= 2 ? plan : held })
  })
  try {
    for (let i = 1; i <= 8; i++) {
      ws.send(JSON.stringify({ showId, type: 'SEATS_CHANGED', seatIds: [a6], eventId: randomUUID() }))
      await page.clock.runFor(250)
      if (i <= 2) await expect.poll(() => reads).toBe(i)
    }
    expect(reads).toBe(2)
    const reply = page.waitForResponse('**/api/v1' + path)
    slow.release()
    await (await reply).finished()
    await expect.poll(async () => {
      await page.clock.runFor(300)
      return reads
    }).toBe(3)
    await expect(seat(page, 'A6')).toHaveAccessibleName(/Held/)
    expect(reads).toBe(3)
  } finally {
    slow.release()
  }
})

test('a missed push is repaired by a public safety read without an account cookie', async ({ page }) => {
  const { path, held } = await night(page)
  await page.routeWebSocket(channel, () => {})
  await page.clock.install()
  await page.goto(path)
  await expect(live(page)).toBeVisible()
  await page.clock.pauseAt(new Date(await page.evaluate(() => Date.now() + 500)))
  await page.context().addCookies([{ name: 'test-session', value: 'local', url: page.url() }])
  let reads = 0
  await page.route('**/api/v1' + path, async route => {
    expect((await route.request().allHeaders()).cookie).toBeUndefined()
    reads++
    await route.fulfill({ json: held })
  })
  await page.clock.runFor(28_000)
  expect(reads).toBe(0)
  await page.clock.runFor(2500)
  await expect(seat(page, 'A6')).toHaveAccessibleName(/Held/)
  await expect(live(page)).toBeVisible()
  expect(reads).toBe(1)
})
