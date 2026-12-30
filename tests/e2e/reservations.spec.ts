import { expect, test, type Page } from '@playwright/test'

const password = process.env.RESERVEX_DEMO_PASSWORD
test.skip(!password, 'Requires a fresh disposable local demo.')

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true })
const seat = (page: Page, label: string) => page.getByRole('button', { name: new RegExp(' ' + label + ',') })
const holds = '/api/v1/reservations'

async function chooseNight(page: Page) {
  await page.goto('/')
  await page.getByRole('link', { name: 'View show' }).press('Enter')
  await page.getByRole('link', { name: 'Choose seats' }).press('Enter')
  await expect(seat(page, 'A5')).toBeVisible()
}

async function customer(page: Page, who = 'one') {
  await chooseNight(page)
  await page.getByRole('link', { name: 'Sign in to hold seats' }).click()
  await page.getByLabel('Email address').fill('customer.' + who + '@demo.reservex.test')
  await page.getByLabel('Password', { exact: true }).fill(password!)
  await button(page, 'Sign in').click()
  await expect(page).toHaveURL(/\/shows\/[^/]+\/seats$/)
  await expect(seat(page, 'A5')).toBeVisible()
}

test('two buyers select the same pair locally, one wins and the other can recover', async ({ page, browser }) => {
  const phone = await browser.newPage({ viewport: { width: 390, height: 844 }, hasTouch: true })
  try {
    // Withhold pushes on the phone to exercise an actual stale submission and 409.
    await phone.routeWebSocket(/\/ws\/seats\?/, () => {})
    await Promise.all([customer(page), customer(phone, 'two')])
    await expect(button(phone, 'List')).toHaveAttribute('aria-pressed', 'true')
    for (const buyer of [page, phone]) {
      await seat(buyer, 'A5').click()
      await seat(buyer, 'A6').click()
      await expect(buyer.getByText('These seats are separated by an aisle.')).toBeVisible()
      await expect(buyer.getByText('₹9,998')).toBeVisible()
      await expect(buyer.getByRole('timer')).toHaveCount(0)
      const show = new URL(buyer.url()).pathname.split('/')[2]
      const active = await (await buyer.request.get('/api/v1/me/holds')).json()
      expect(active.items.some((h: { showId: string }) => h.showId === show)).toBe(false)
    }
    const result = page.waitForResponse('**' + holds)
    await button(page, 'Hold 2 seats').press('Enter')
    expect((await result).status()).toBe(201)
    await expect(page.getByRole('timer')).toBeVisible()
    const conflict = phone.waitForResponse('**' + holds)
    await button(phone, 'Hold 2 seats').tap()
    expect((await conflict).status()).toBe(409)
    await expect(phone.getByRole('alert')).toContainText('A5, A6')
    await expect(phone.getByRole('alert')).toContainText('No seats were held')
    await expect(seat(phone, 'A5')).toHaveAccessibleName(/held/i)
    await expect(button(phone, 'Hold seats')).toBeDisabled()
    await button(page, 'Release seats').click()
    await expect(page.getByRole('heading', { name: 'Seats released' })).toBeVisible()
    await button(phone, 'Refresh').tap()
    await expect(seat(phone, 'A5')).toHaveAccessibleName(/available/i)
  } finally {
    await phone.close()
  }
})

async function release(page: Page) {
  await expect(button(page, 'Release seats')).toBeEnabled()
  await button(page, 'Release seats').press('Enter')
  await expect(page.getByRole('heading', { name: 'Seats released' })).toBeVisible()
}

test('a conflict drops just A6, preserves A5 and lets the phone hold a revised group', async ({ page, browser }) => {
  const phone = await browser.newPage({ viewport: { width: 390, height: 844 }, hasTouch: true })
  try {
    await phone.routeWebSocket(/\/ws\/seats\?/, () => {})
    await Promise.all([customer(page), customer(phone, 'two')])
    await seat(phone, 'A5').tap()
    await seat(phone, 'A6').tap()
    await seat(page, 'A6').click()
    await button(page, 'Hold 1 seat').click()
    await expect(page.getByRole('timer')).toBeVisible()
    await button(phone, 'Hold 2 seats').tap()
    await expect(phone.getByRole('alert')).toContainText('A6 was just taken')
    await expect(seat(phone, 'A5')).toHaveAttribute('aria-pressed', 'true')
    await expect(seat(phone, 'A6')).toBeDisabled()
    await seat(phone, 'A4').tap()
    await button(phone, 'Hold 2 seats').tap()
    await expect(phone.getByRole('timer')).toBeVisible()
    await expect(phone.getByText('Platinum · A4')).toBeVisible()
    await expect(phone.getByText('Platinum · A5')).toBeVisible()
    await expect(phone.getByText('₹9,998')).toBeVisible()
    await button(phone, 'Release seats').tap()
    await expect(phone.getByText('Seats released', { exact: true })).toBeVisible()
    await release(page)
  } finally {
    await phone.close()
  }
})

test('keyboard navigation, reload, checkout recovery and owner-only receipts', async ({ page, browser }) => {
  await customer(page)
  const show = page.url()
  await button(page, 'Zoom in').focus()
  await page.keyboard.press('Tab')
  await expect(seat(page, 'A1')).toBeFocused()
  for (const key of ['ArrowDown', 'ArrowDown', 'ArrowRight', 'ArrowRight', 'Space', 'ArrowRight', 'Space']) {
    await page.keyboard.press(key)
  }
  await expect(seat(page, 'C4')).toBeFocused()
  await expect(seat(page, 'C3')).toHaveAccessibleName('Gold C3, ₹2,499, Selected')
  await expect(page.getByText('These seats are separated by an aisle.')).toHaveCount(0)
  for (let i = 0; i < 3; i++) await page.keyboard.press('Tab')
  await expect(button(page, 'Hold 2 seats')).toBeFocused()
  const post = page.waitForResponse('**' + holds)
  await page.keyboard.press('Enter')
  const result = await (await post).json()
  const checkout = '/checkout/' + result.orderId
  await expect(page).toHaveURL(checkout)
  await expect(page.locator('time')).toHaveAttribute('datetime', result.expiresAt)
  await expect(page.getByText(/Full cancellation until.*IST/)).toBeVisible()
  await page.reload()
  await expect(page.locator('time')).toHaveAttribute('datetime', result.expiresAt)
  await page.goto(show)
  await expect(page).toHaveURL(checkout)
  await expect(page.locator('time')).toHaveAttribute('datetime', result.expiresAt)
  const other = await browser.newPage()
  try {
    await customer(other, 'two')
    await other.goto(checkout)
    await expect(other.getByRole('heading', { name: 'Hold unavailable' })).toBeVisible()
    await expect(other.getByText('Gold · C3')).toHaveCount(0)
  } finally {
    await other.close()
  }
  await release(page)
  await page.reload()
  await expect(page.getByRole('timer')).toHaveCount(0)
  await page.getByRole('link', { name: 'Choose seats again' }).press('Enter')
  await expect(seat(page, 'C4')).toHaveAccessibleName(/Available/)
})

test('list sections, six-seat cap, focus, map zoom and 200% page zoom', async ({ page }) => {
  await page.setViewportSize({ width: 768, height: 900 })
  await customer(page)
  await button(page, 'Zoom in').click()
  await expect(seat(page, 'A5')).toHaveCSS('width', '52px')
  await button(page, 'List').click()
  for (const label of ['A1', 'A2', 'A3', 'A4', 'A5', 'A6', 'A7']) await seat(page, label).click()
  await expect(page.getByRole('alert')).toContainText('Remove one')
  await expect(seat(page, 'A7')).toHaveAttribute('aria-pressed', 'false')
  await button(page, 'Remove A1').click()
  await page.getByRole('combobox', { name: 'Section' }).selectOption('Silver')
  await page.getByRole('combobox', { name: 'Row' }).selectOption('F')
  await expect(seat(page, 'F10')).toBeDisabled()
  await expect(seat(page, 'F1')).toHaveAccessibleName(/Wheelchair/)
  await seat(page, 'F1').press('Space')
  await button(page, 'Map').click()
  await expect(seat(page, 'A2')).toHaveAttribute('aria-pressed', 'true')
  await expect(seat(page, 'F1')).toHaveAttribute('aria-pressed', 'true')
  await expect(page.getByText('₹25,994')).toBeVisible()
  for (const width of [1440, 768, 390, 320]) {
    await page.setViewportSize({ width, height: 844 })
    await expect(seat(page, 'F1')).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    await seat(page, 'F10').focus()
    await expect(seat(page, 'F10')).toBeInViewport({ ratio: 0.98 })
  }
  await page.setViewportSize({ width: 768, height: 960 })
  await page.evaluate(() => { document.body.style.zoom = '2' })
  await button(page, 'List').click()
  await seat(page, 'F1').focus()
  await expect(seat(page, 'F1')).toBeInViewport({ ratio: 0.98 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await expect(button(page, 'Hold 6 seats')).toBeEnabled()
})

test('offline prevents submission, a fresh read precedes retry and a lost reply keeps its key', async ({ page }) => {
  await customer(page)
  await seat(page, 'B2').click()
  await page.context().setOffline(true)
  await expect(page.getByRole('alert')).toContainText('offline')
  await expect(button(page, 'Hold 1 seat')).toBeDisabled()
  const refreshed = page.waitForResponse('**/api/v1/shows/*/seats')
  await page.context().setOffline(false)
  expect((await refreshed).status()).toBe(200)
  const keys: string[] = []
  await page.route('**' + holds, async route => {
    keys.push(route.request().headers()['idempotency-key'])
    if (keys.length === 1) await route.abort()
    else await route.continue()
  })
  await button(page, 'Hold 1 seat').click()
  await expect(page.getByRole('alert')).toContainText('retry')
  await button(page, 'Hold 1 seat').click()
  await expect(page.getByRole('timer')).toBeVisible()
  expect(keys).toHaveLength(2)
  expect(keys[0]).toBeTruthy()
  expect(keys[1]).toBe(keys[0])
  await page.context().setOffline(true)
  await expect(page.getByRole('alert')).toContainText('offline')
  await expect(button(page, 'Release seats')).toBeDisabled()
  await expect(page.getByText('Platinum · B2')).toBeVisible()
  await page.context().setOffline(false)
  await release(page)
})

test('a lost 201 is recovered from the account without submitting twice', async ({ page }) => {
  await customer(page)
  let commands = 0
  await page.route('**' + holds, async route => {
    commands++
    const result = await route.fetch()
    expect(result.status()).toBe(201)
    await route.abort()
  })
  await seat(page, 'B4').click()
  await button(page, 'Hold 1 seat').click()
  await expect(page.getByRole('timer')).toBeVisible()
  expect(commands).toBe(1)
  await page.getByRole('link', { name: 'My account' }).click()
  await page.getByRole('link', { name: /Resume hold.*B4/ }).click()
  await expect(page.getByRole('timer')).toBeVisible()
  await release(page)
})

test('sign-in rechecks a guest selection and identifies the seat that changed', async ({ page }) => {
  await chooseNight(page)
  await seat(page, 'A5').click()
  await seat(page, 'A6').click()
  await page.getByRole('link', { name: 'Sign in to hold seats' }).click()
  await page.getByLabel('Email address').fill('customer.one@demo.reservex.test')
  await page.getByLabel('Password', { exact: true }).fill(password!)
  await page.route('**/api/v1/shows/*/seats', async route => {
    const response = await route.fetch()
    const plan = await response.json()
    plan.seats.find((s: { label: string }) => s.label === 'A6').state = 'BOOKED'
    await route.fulfill({ response, json: plan })
  })
  await button(page, 'Sign in').click()
  await expect(page.getByRole('alert')).toContainText('A6')
  await expect(seat(page, 'A5')).toHaveAttribute('aria-pressed', 'true')
  await expect(seat(page, 'A6')).toHaveAccessibleName(/Booked/)
  await expect(button(page, 'Hold 1 seat')).toBeEnabled()
})

test('a server deadline drives one announcement at each threshold despite a different device clock', async ({ page }) => {
  await page.clock.install({ time: new Date('2032-01-01T12:00:00Z') })
  await chooseNight(page)
  const showId = new URL(page.url()).pathname.split('/')[2]
  const plan = await (await page.request.get('/api/v1/shows/' + showId + '/seats')).json()
  const orderId = '30000000-0000-4000-8000-000000000001'
  await page.route('**' + holds + '/' + orderId, route => route.fulfill({ json: {
    orderId, showId, status: 'HELD', seatLabels: ['A1'], showSeatIds: [plan.seats[0].id],
    totalPaise: 499900, currency: 'INR', serverNow: plan.serverNow,
    expiresAt: new Date(Date.parse(plan.serverNow) + 65000).toISOString(),
  } }))
  await page.clock.pauseAt(new Date('2032-01-01T12:01:00Z'))
  await page.goto('/checkout/' + orderId)
  await expect(page.getByRole('timer')).toContainText('01:05')
  const changes = await page.getByRole('status').evaluateHandle(node => {
    const values: string[] = []
    new MutationObserver(() => values.push(node.textContent ?? '')).observe(node, {
      subtree: true, childList: true, characterData: true,
    })
    return values
  })
  await page.clock.runFor(5100)
  await expect(page.getByRole('status')).toContainText('60 seconds')
  await page.clock.runFor(45000)
  await expect(page.getByRole('status')).toContainText('15 seconds')
  await page.clock.runFor(15000)
  await expect(page.getByRole('heading', { name: 'Hold expired' })).toBeVisible()
  await expect(button(page, 'Release seats')).toHaveCount(0)
  await expect(page.getByRole('link', { name: 'Choose seats again' })).toHaveAttribute('href', '/shows/' + showId + '/seats')
  expect(await changes.jsonValue()).toEqual(['60 seconds left on your hold.', '15 seconds left on your hold.', 'Hold expired.'])
})

test('unavailable inventory, empty sales and restricted access do not offer a hold', async ({ page }) => {
  await chooseNight(page)
  const show = page.url()
  await page.route('**/api/v1/shows/*/seats', async route => {
    const response = await route.fetch()
    const plan = await response.json()
    for (const seat of plan.seats) seat.state = 'HELD'
    await route.fulfill({ response, json: plan })
  })
  await page.reload()
  await expect(page.getByRole('status')).toContainText('No seats available')
  await expect(seat(page, 'A5')).toBeDisabled()
  await page.unroute('**/api/v1/shows/*/seats')
  await page.getByRole('link', { name: 'Sign in to hold seats' }).click()
  await page.getByLabel('Email address').fill('admin@demo.reservex.test')
  await page.getByLabel('Password', { exact: true }).fill(password!)
  await button(page, 'Sign in').click()
  await expect(page).toHaveURL(show)
  await expect(page.getByRole('alert')).toContainText('Only customers')
  await expect(button(page, 'Hold seats')).toHaveCount(0)
  await page.goto('/shows/10000000-0000-4000-8000-000000000001/seats')
  await expect(page.getByRole('heading', { name: 'Show unavailable' })).toBeVisible()
})

test('failed or malformed inventory never enables a stale submission', async ({ page }) => {
  await customer(page)
  await seat(page, 'A5').click()
  await page.route('**/api/v1/shows/*/seats', route => route.fulfill({ json: { seats: [] } }))
  await button(page, 'Refresh').click()
  await expect(page.getByRole('alert')).toContainText('out of date')
  await expect(button(page, 'Hold 1 seat')).toBeDisabled()
  await page.unroute('**/api/v1/shows/*/seats')
  await button(page, 'Try again').click()
  await expect(button(page, 'Hold 1 seat')).toBeEnabled()
  await expect(seat(page, 'A5')).toHaveAttribute('aria-pressed', 'true')
})

test('a session lost between choosing and submitting returns to the show without a blind write', async ({ page }) => {
  await customer(page)
  await seat(page, 'A5').click()
  await page.context().clearCookies()
  const writes: string[] = []
  page.on('request', req => { if (req.url().endsWith(holds)) writes.push(req.method()) })
  await button(page, 'Hold 1 seat').click()
  await expect(page.getByRole('link', { name: 'Sign in to hold seats' })).toBeVisible()
  await expect(seat(page, 'A5')).toHaveAttribute('aria-pressed', 'true')
  expect(writes).toEqual([])
})

test('a busy reservation pauses the command and keeps the local group', async ({ page }) => {
  await customer(page)
  await seat(page, 'A5').click()
  await page.route('**' + holds, route => route.fulfill({
    status: 503, headers: { 'Retry-After': '2' }, json: { code: 'RESERVATION_BUSY' },
  }))
  await button(page, 'Hold 1 seat').click()
  await expect(button(page, 'Please wait…')).toBeDisabled()
  await expect(button(page, 'Hold 1 seat')).toBeEnabled()
  await expect(seat(page, 'A5')).toHaveAttribute('aria-pressed', 'true')
})

test('a resumed tab and a new session both read the original receipt deadline', async ({ page }) => {
  await customer(page)
  await seat(page, 'A8').click()
  const command = page.waitForResponse('**' + holds)
  await button(page, 'Hold 1 seat').click()
  const receipt = await (await command).json()
  const path = '/checkout/' + receipt.orderId
  await expect(page.locator('time')).toHaveAttribute('datetime', receipt.expiresAt)
  const read = page.waitForResponse('**' + holds + '/' + receipt.orderId)
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
  expect((await (await read).json()).expiresAt).toBe(receipt.expiresAt)
  await page.context().clearCookies()
  await page.reload()
  await expect(page.getByLabel('Email address')).toBeVisible()
  expect(new URL(page.url()).searchParams.get('next')).toBe(path)
  await page.getByLabel('Email address').fill('customer.one@demo.reservex.test')
  await page.getByLabel('Password', { exact: true }).fill(password!)
  await button(page, 'Sign in').click()
  await expect(page).toHaveURL(path)
  await expect(page.locator('time')).toHaveAttribute('datetime', receipt.expiresAt)
  await release(page)
})
