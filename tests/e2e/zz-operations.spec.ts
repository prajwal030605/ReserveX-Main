import { randomUUID } from 'node:crypto'
import { expect, test, type Page } from '@playwright/test'

const password = process.env.RESERVEX_DEMO_PASSWORD
test.skip(!password, 'Requires the local catalog, demo accounts and delivery worker.')
test.use({ screenshot: 'off', trace: 'off', video: 'off' })

const button = (p: Page, name: string) => p.getByRole('button', { name, exact: true })
const link = (p: Page, name: string) => p.getByRole('link', { name, exact: true })
const heading = (p: Page, name: string) => p.getByRole('heading', { name, exact: true })

async function signIn(page: Page, user: string, path: string) {
  // The public seat map does not redirect guests, and a background staff tab defers access checks.
  await page.bringToFront()
  await page.goto('/login?next=' + encodeURIComponent(path))
  await page.getByLabel('Email address').fill(user + '@demo.reservex.test')
  await page.getByLabel('Password', { exact: true }).fill(password!)
  await button(page, 'Sign in').click()
  await expect(page).toHaveURL(path)
}

async function fits(page: Page) {
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
}

test('admin restricts a new test account, restores access and checks the audit trail', async ({ page, browser }) => {
  const name = 'Demo ' + randomUUID().slice(0, 8)
  const visitor = await browser.newPage()
  try {
    await visitor.goto('/register')
    const secret = randomUUID()
    await visitor.getByLabel('Display name').fill(name)
    await visitor.getByLabel('Email address').fill(randomUUID() + '@example.test')
    await visitor.getByLabel('Password', { exact: true }).fill(secret)
    await button(visitor, 'Create account').click()
    await expect(button(visitor, 'Sign in')).toBeVisible()
    await visitor.getByLabel('Password', { exact: true }).fill(secret)
    await button(visitor, 'Sign in').click()
    await expect(heading(visitor, 'My account')).toBeVisible()

    await signIn(page, 'admin', '/admin')
    await expect(heading(page, 'Operations')).toBeVisible()
    await expect(page.getByText('Pending reviews')).toBeVisible()
    await link(page, 'Users').click()
    await page.getByLabel('Display name').fill(name)
    await button(page, 'Search').click()
    const account = page.getByRole('listitem').filter({ hasText: name })
    await account.getByRole('button', { name: 'Suspend' }).press('Enter')
    const dialog = page.getByRole('dialog')
    await expect(dialog.getByRole('button', { name: 'Confirm suspension' })).toBeDisabled()
    await dialog.getByLabel('Reason').fill('Temporary access check')
    await button(page, 'Confirm suspension').click()
    await expect(account.getByRole('button', { name: 'Reactivate' })).toBeVisible()
    expect((await visitor.request.get('/api/v1/me')).status()).toBe(403)
    await button(page, 'Reactivate').click()
    await dialog.getByLabel('Reason').fill('Access check complete')
    await button(page, 'Confirm reactivation').click()
    await expect(account.getByRole('button', { name: 'Suspend' })).toBeVisible()
    await link(page, 'Audit history').click()
    await page.getByLabel('Actor').fill('Mira Demo')
    await button(page, 'Search').click()
    await expect(page.getByText('Access check complete', { exact: true }).first()).toBeVisible()
    await link(page, 'Health').click()
    await expect(page.getByText('UP', { exact: true })).toBeVisible()
    for (const width of [320, 390, 768, 1440]) {
      await page.setViewportSize({ width, height: 850 })
      await fits(page)
    }
  } finally {
    await visitor.close()
  }
})

test('private notifications, attendance export and booking timeline follow a real purchase', async ({ page, browser }) => {
  const listing = await (await page.request.get('/api/v1/events?q=Midnight%20Frequencies')).json()
  const event = await (await page.request.get('/api/v1/events/' + listing.items[0].id)).json()
  const showId = event.shows[1].id
  await signIn(page, 'customer.two', '/shows/' + showId + '/seats')
  for (const label of ['A1', 'A2']) await page.getByRole('button', { name: new RegExp(' ' + label + ',') }).click()
  await button(page, 'Hold 2 seats').click()
  await link(page, 'Continue to payment').click()
  await button(page, 'Simulate payment · ₹9,998').click()
  await link(page, 'Booking details').click()
  await expect(heading(page, 'Booking details')).toBeVisible()
  const detail = new URL(page.url()).pathname
  const booking = await (await page.request.get('/api/v1' + detail)).json()
  const staff = await browser.newPage({ viewport: { width: 390, height: 844 } })
  try {
    const attendees = '/organizer/shows/' + showId + '/attendees'
    await signIn(staff, 'organizer.one', attendees)
    await expect(staff.getByText('A1', { exact: true })).toBeVisible()
    const list = await (await staff.request.get('/api/v1' + attendees)).json()
    const ticket = list.items.find((item: { seatLabel: string }) => item.seatLabel === 'A1')
    await staff.getByLabel('Ticket reference').fill(ticket.ticketRef)
    await staff.getByLabel('Entry status').selectOption('VALID')
    await button(staff, 'Search').click()
    await expect(staff.getByText('A2', { exact: true })).toHaveCount(0)
    await expect(staff.getByText('A1', { exact: true })).toBeVisible()
    await fits(staff)
    const download = staff.waitForEvent('download')
    await button(staff, 'Export CSV').click()
    const stream = await (await download).createReadStream()
    let csv = ''
    for await (const chunk of stream) csv += chunk.toString()
    expect(csv).toContain(ticket.ticketRef)
    expect(csv).not.toMatch(/@|credential|customer|token/i)
    expect(csv).not.toContain(list.items.find((item: { seatLabel: string }) => item.seatLabel === 'A2').ticketRef)
    await staff.context().clearCookies()

    await signIn(staff, 'admin', '/admin/payments')
    await staff.getByLabel('Reference').fill(booking.bookingRef)
    await button(staff, 'Search').click()
    await expect(link(staff, 'View timeline')).toHaveCount(1)
    await link(staff, 'View timeline').click()
    await expect(heading(staff, 'Booking timeline')).toBeVisible()
    await expect(staff.getByRole('list', { name: 'Activity' }).getByRole('listitem').first()).toBeVisible()
    await fits(staff)
    await page.bringToFront()
    await page.goto('/account')
    await expect(heading(page, 'Notifications')).toBeVisible()
    const notice = page.getByRole('listitem').filter({ has: page.locator('a[href="' + detail + '"]') }).first()
    await expect(async () => {
      await button(page, 'Refresh notifications').click()
      await expect(notice.getByRole('button', { name: 'Mark as read' })).toBeVisible({ timeout: 1000 })
    }).toPass({ timeout: 10000 })
    await notice.getByRole('button', { name: 'Mark as read' }).click()
    await expect(notice.getByText('Read', { exact: true })).toBeVisible()
    await page.reload()
    await expect(notice.getByText('Read', { exact: true })).toBeVisible()
    await notice.getByRole('link').click()
    await button(page, 'Cancel booking').click()
    await button(page, 'Confirm cancellation').click()
    await expect(heading(page, 'Refund completed')).toBeVisible({ timeout: 12000 })
    await page.goto('/admin/audit')
    await expect(heading(page, 'Access denied')).toBeVisible()
  } finally {
    await staff.close()
  }
})

test('a lost admin command requires a manual retry with its original key', async ({ page }) => {
  await signIn(page, 'admin', '/admin/shows')
  const keys: string[] = []
  // Intercept both writes. Never cancel a shared seeded show in this browser test.
  await page.route('**/api/v1/admin/shows/*/cancel', route => {
    const request = route.request()
    expect(request.postDataJSON()).toEqual({ confirm: true, reason: 'Fixture closure' })
    keys.push(request.headers()['idempotency-key'])
    return route.abort()
  })
  const start = button(page, 'Cancel show').first()
  await start.press('Enter')
  await page.keyboard.press('Escape')
  await expect(start).toBeFocused()
  expect(keys).toHaveLength(0)
  await page.setViewportSize({ width: 390, height: 844 })
  await start.click()
  const dialog = page.getByRole('dialog')
  await dialog.getByLabel('Reason').fill('Fixture closure')
  await button(page, 'Confirm cancellation').click()
  await expect(dialog.getByRole('alert')).toBeVisible()
  await expect(dialog.getByLabel('Reason')).toHaveValue('Fixture closure')
  await button(page, 'Confirm cancellation').click()
  await expect.poll(() => keys.length).toBe(2)
  expect(keys[0]).toBeTruthy()
  expect(keys[0]).toBe(keys[1])
  expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
  await fits(page)
})

test('payment recovery submits only consent and a reason, preserving an uncertain retry across reload', async ({ page }) => {
  const paymentId = randomUUID()
  const refundId = randomUUID()
  const pendingId = randomUUID()
  const common = { title: 'Demo performance', amountPaise: 999800, bookingRef: null, createdAt: '2027-01-03T02:00:00Z' }
  const failed = { ...common, orderId: randomUUID(), id: paymentId, status: 'SUCCEEDED',
    refundId, refundStatus: 'FAILED', canRetry: true, canReconcile: false }
  const unknown = { ...common, orderId: randomUUID(), id: pendingId, status: 'PENDING',
    refundId: null, refundStatus: null, canRetry: false, canReconcile: true }
  const keys: string[] = []
  await page.route('**/api/v1/admin/payments', route => route.fulfill({ json: { items: [failed, unknown], nextCursor: null } }))
  await page.route('**/api/v1/admin/refunds/' + refundId + '/retry', route => {
    const request = route.request()
    expect(request.postDataJSON()).toEqual({ confirm: true, reason: 'Verified simulator refusal' })
    expect(request.headers()['x-csrf-token']).toBeTruthy()
    keys.push(request.headers()['idempotency-key'])
    if (keys.length === 1) return route.abort()
    failed.canRetry = false
    failed.refundStatus = 'QUEUED'
    return route.fulfill({ status: 202, json: { id: refundId, status: 'ACCEPTED' } })
  })
  await page.route('**/api/v1/admin/payments/' + pendingId + '/reconcile', route => {
    expect(route.request().postDataJSON()).toEqual({ confirm: true, reason: 'Check recorded result' })
    keys.push(route.request().headers()['idempotency-key'])
    unknown.canReconcile = false
    return route.fulfill({ status: 202, json: { id: pendingId, status: 'ACCEPTED' } })
  })
  await signIn(page, 'admin', '/admin/payments')
  for (let i = 0; i < 2; i++) {
    await button(page, 'Retry refund').click()
    await page.getByRole('dialog').getByLabel('Reason').fill('Verified simulator refusal')
    await button(page, 'Confirm retry').click()
    if (i === 0) {
      await expect(page.getByRole('alert')).toBeVisible()
      await page.reload()
    }
  }
  await expect(page.getByRole('status').filter({ hasText: 'Refund retry accepted' })).toBeVisible()
  await expect(page.getByText(/Refund Queued/)).toBeVisible()
  await expect(button(page, 'Retry refund')).toHaveCount(0)
  await button(page, 'Reconcile').click()
  await page.getByRole('dialog').getByLabel('Reason').fill('Check recorded result')
  await button(page, 'Confirm reconciliation').click()
  await expect(page.getByRole('status').filter({ hasText: 'Reconciliation accepted' })).toBeVisible()
  await expect(button(page, 'Reconcile')).toHaveCount(0)
  expect(keys).toHaveLength(3)
  expect(keys.every(Boolean)).toBe(true)
  expect(keys[0]).toBe(keys[1])
  expect(keys[2]).not.toBe(keys[1])
})
