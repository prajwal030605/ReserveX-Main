import { expect, test, type Page } from '@playwright/test'

const password = process.env.RESERVEX_DEMO_PASSWORD
test.skip(!password, 'Requires the standard local demo and its payment worker.')
test.use({ screenshot: 'off', trace: 'off', video: 'off' })

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true })
const link = (page: Page, name: string) => page.getByRole('link', { name, exact: true })
const heading = (page: Page, name: string) => page.getByRole('heading', { name, exact: true })

async function signIn(page: Page, next: string) {
  await page.goto('/login?next=' + encodeURIComponent(next))
  await page.getByLabel('Email address').fill('customer.two@demo.reservex.test')
  await page.getByLabel('Password', { exact: true }).fill(password!)
  await button(page, 'Sign in').click()
  await expect(page).toHaveURL(next)
}

test('cancel the whole booking after a lost request and a lost reply, then verify refund and resale', async ({ page }) => {
  const listing = await (await page.request.get('/api/v1/events?q=Midnight%20Frequencies')).json()
  const event = await (await page.request.get('/api/v1/events/' + listing.items[0].id)).json()
  const show = '/shows/' + event.shows[1].id + '/seats'
  await signIn(page, show)
  for (const label of ['A8', 'A9']) await page.getByRole('button', { name: new RegExp(' ' + label + ',') }).click()
  await button(page, 'Hold 2 seats').click()
  await link(page, 'Continue to payment').click()
  await button(page, 'Simulate payment · ₹9,998').click()
  await link(page, 'Booking details').click()
  await expect(heading(page, 'Booking details')).toBeVisible()
  const detail = new URL(page.url()).pathname
  const keys: string[] = []
  await page.route('**/api/v1' + detail + '/cancel', async route => {
    const req = route.request()
    expect(req.postDataJSON()).toEqual({ confirm: true })
    keys.push(req.headers()['idempotency-key'])
    if (keys.length > 1) {
      const response = await route.fetch()
      expect(response.status()).toBe(200)
      expect((await response.json()).amountPaise).toBe(999800)
    }
    await route.abort()
  })

  const cancel = button(page, 'Cancel booking')
  const dialog = page.getByRole('dialog', { name: 'Cancel this booking?' })
  await cancel.press('Enter')
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText('A8, A9')
  await expect(dialog).toContainText('₹9,998')
  await expect(button(page, 'Keep booking')).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(cancel).toBeFocused()
  expect(keys).toHaveLength(0)

  await page.setViewportSize({ width: 390, height: 844 })
  await cancel.click()
  expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
  expect(await dialog.evaluate(el => el.getBoundingClientRect().width)).toBe(390)
  await button(page, 'Confirm cancellation').click()
  await expect(page.getByRole('alert')).toContainText('Couldn’t verify cancellation')
  await page.reload()
  const tickets = await page.context().newPage()
  try {
    await tickets.goto(detail + '/tickets')
    await expect(tickets.getByRole('img', { name: /Admission QR/ })).toHaveCount(2)
    await page.bringToFront()
    await cancel.click()
    await button(page, 'Confirm cancellation').click()
    await expect(heading(page, 'Booking cancelled')).toBeVisible()
    await expect(cancel).toHaveCount(0)
    await expect(link(page, 'View tickets')).toHaveCount(0)
    await expect(tickets.getByText('void', { exact: true })).toHaveCount(2)
    await expect(tickets.locator('.pass-code img, .pass-code a, .pass-code details')).toHaveCount(0)
  } finally {
    await tickets.close()
  }

  expect(keys).toHaveLength(2)
  expect(keys[0]).toBeTruthy()
  expect(keys[1]).toBe(keys[0])
  await expect(heading(page, 'Refund completed')).toBeVisible({ timeout: 12000 })
  await expect(page.locator('.refund-summary')).toContainText('₹9,998')
  await expect(page.locator('.wallet-facts')).toContainText(/void/i)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.reload()
  await expect(heading(page, 'Refund completed')).toBeVisible()
  await link(page, 'My bookings').click()
  await link(page, 'Cancelled').click()
  await expect(page.getByRole('link', { name: /Midnight Frequencies.*A8, A9/ }).first()).toBeVisible()
  const plan = await (await page.request.get('/api/v1' + show)).json()
  for (const label of ['A8', 'A9']) {
    expect(plan.seats.find((s: { label: string }) => s.label === label).state).toBe('AVAILABLE')
  }
})

test('the detail screen explains cancellation restrictions and tracks a failed simulated refund', async ({ page }) => {
  const id = '219babc3-6ed7-4f3d-8eb4-72d9b2a229b8'
  const path = '/bookings/' + id
  const booking = {
    orderId: id, showId: 'b7b37baf-d808-4911-8ead-bad2e0db44ff', bookingRef: 'Demo receipt',
    title: 'Demo performance', venueName: 'Riverlight Hall', city: 'Delhi', timezone: 'Asia/Kolkata',
    serverNow: '2027-03-20T13:45:00Z', startsAt: '2027-03-20T14:00:00Z', endsAt: '2027-03-20T16:00:00Z',
    cancelUntil: '2027-03-19T14:00:00Z', expiresAt: '2027-03-18T14:00:00Z',
    status: 'CONFIRMED', showStatus: 'PUBLISHED', ticketStatus: 'VALID', canCancel: false,
    totalPaise: 999800, seatLabels: ['A8', 'A9'], currency: 'INR', paymentStatus: 'SUCCEEDED',
    paymentId: '3a1114af-ea8b-42ef-ae00-7d264f774960', refundStatus: '', refundAttempts: 0, refundNeedsReview: false,
  }
  await page.route('**/api/v1' + path, route => route.fulfill({ json: {
    ...booking, refundId: booking.refundStatus ? '29516124-93a8-4b79-8990-499c26764ae9' : null,
    refundStatus: booking.refundStatus || null, refundCompletedAt: null,
  } }))
  await signIn(page, path)
  await expect(page.getByText(/Full cancellation ended/)).toBeVisible()
  await expect(button(page, 'Cancel booking')).toHaveCount(0)
  booking.ticketStatus = 'MIXED'
  await page.reload()
  await expect(page.getByText(/after check-in/)).toBeVisible()
  await expect(button(page, 'Cancel booking')).toHaveCount(0)
  Object.assign(booking, { status: 'CANCELLED', ticketStatus: 'VOID', refundStatus: 'QUEUED' })
  await page.reload()
  await expect(heading(page, 'Refund queued')).toBeVisible()
  booking.refundStatus = 'PROCESSING'
  booking.refundAttempts = 1
  await expect(heading(page, 'Refund processing')).toBeVisible({ timeout: 8000 })
  booking.refundNeedsReview = true
  await expect(heading(page, 'Refund needs review')).toBeVisible({ timeout: 8000 })
  booking.refundNeedsReview = false
  booking.refundStatus = 'FAILED'
  await button(page, 'Check refund status').click()
  await expect(heading(page, 'Refund failed')).toBeVisible()
  await expect(heading(page, 'Booking cancelled')).toBeVisible()
  await expect(link(page, 'View tickets')).toHaveCount(0)
  await expect(button(page, 'Cancel booking')).toHaveCount(0)
})
