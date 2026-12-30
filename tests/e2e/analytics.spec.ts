import { expect, test, type Page } from '@playwright/test'

const password = process.env.RESERVEX_DEMO_PASSWORD
test.skip(!password, 'Requires the standard local demo.')
test.use({ screenshot: 'off', trace: 'off', video: 'off' })

async function signIn(page: Page, user: string, path: string) {
  await page.goto(path)
  await page.getByLabel('Email address').fill(user + '@demo.reservex.test')
  await page.getByLabel('Password', { exact: true }).fill(password!)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(path)
}

async function fits(page: Page) {
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
}

test('the owner opens a show report and filters only settled money by venue dates', async ({ page, browser }) => {
  await signIn(page, 'organizer.one', '/organizer')
  await page.getByRole('link', { name: /Midnight Frequencies/ }).click()
  const link = page.getByRole('link', { name: 'Analytics', exact: true }).first()
  const path = (await link.getAttribute('href'))!
  const response = page.waitForResponse(r => new URL(r.url()).pathname === '/api/v1' + path)
  await link.press('Enter')
  expect((await response).headers()['cache-control']).toContain('no-store')
  await expect(page.getByRole('heading', { name: 'Midnight Frequencies' })).toBeVisible()
  const capacity = page.getByRole('row', { name: 'Capacity 59', exact: true })
  await expect(capacity).toBeVisible()
  await expect(page.getByText(/Last refreshed/)).toBeVisible()

  const from = page.getByLabel('From', { exact: true })
  const to = page.getByLabel('To', { exact: true })
  await from.fill('2020-04-20')
  await to.fill('2020-04-19')
  await page.getByRole('button', { name: 'Apply dates' }).click()
  await expect(page.getByRole('alert')).toContainText('end date')
  await to.fill('2020-04-20')
  const dated = page.waitForResponse(r => r.url().endsWith(path + '?from=2020-04-20&to=2020-04-20'))
  await page.getByRole('button', { name: 'Apply dates' }).press('Enter')
  expect((await dated).status()).toBe(200)
  await expect(page.getByText('No payments or refunds in this period.')).toBeVisible()
  await expect(capacity).toBeVisible()
  await page.getByRole('button', { name: 'All time' }).click()
  await expect(from).toHaveValue('')
  await expect(to).toHaveValue('')
  await expect(capacity).toBeVisible()
  await page.reload()
  await expect(capacity).toBeVisible()

  const other = await browser.newPage()
  try {
    await signIn(other, 'organizer.two', path)
    await expect(other.getByRole('alert')).toContainText('Show unavailable')
    await expect(other.getByRole('table')).toHaveCount(0)
  } finally {
    await other.close()
  }
})

test('a report distinguishes zero capacity, a failed refresh and negative cash flow on a phone', async ({ page }) => {
  const showId = 'f721805a-2daa-4fef-b9a5-230bea278863'
  const path = '/organizer/shows/' + showId + '/analytics'
  const data = {
    showId, title: 'Sample show', venueName: 'Riverlight Hall', timezone: 'Asia/Kolkata',
    startsAt: '2027-01-10T14:00:00Z', showStatus: 'PUBLISHED', asOf: '2027-01-01T08:20:30Z',
    capacity: 0, bookedSeats: 0, heldSeats: 0, usedTickets: 0, bookedPaise: 0,
    grossPaise: 0, refundedPaise: 0, netPaise: 0, pendingRefundPaise: 0, pendingRefundCount: 0, currency: 'INR',
  }
  let fail = false
  await page.route('**/api/v1' + path + '*', route => {
    if (fail) return route.abort()
    const range = new URL(route.request().url()).searchParams
    return route.fulfill({ json: { ...data, from: range.get('from'), to: range.get('to') } })
  })
  await page.setViewportSize({ width: 390, height: 844 })
  await signIn(page, 'organizer.one', path)
  await expect(page.getByText('N/A', { exact: true }).first()).toBeVisible()
  await fits(page)
  fail = true
  await page.getByRole('button', { name: 'Refresh', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('Data unavailable')
  await expect(page.getByRole('table')).toHaveCount(0)
  fail = false
  Object.assign(data, { capacity: 10, bookedSeats: 2, heldSeats: 1, usedTickets: 1, bookedPaise: 999800,
    grossPaise: 999800, pendingRefundPaise: 499900, pendingRefundCount: 1, netPaise: 999800 })
  await page.getByRole('button', { name: 'Try again' }).click()
  await expect(page.getByText('20%', { exact: true }).first()).toBeVisible()
  await expect(page.getByRole('row', { name: /Checked in.*1/ })).toBeVisible()
  await expect(page.getByText('₹4,999', { exact: true })).toBeVisible()
  await page.context().setOffline(true)
  await expect(page.getByRole('alert')).toContainText('offline')
  await page.context().setOffline(false)
  await expect(page.getByText('20%', { exact: true }).first()).toBeVisible()
  Object.assign(data, { grossPaise: 0, refundedPaise: 999800, netPaise: -999800 })
  await page.getByLabel('From', { exact: true }).fill('2027-01-01')
  await page.getByLabel('To', { exact: true }).fill('2027-01-01')
  await page.getByRole('button', { name: 'Apply dates' }).click()
  await expect(page.getByText('−₹9,998', { exact: true })).toBeVisible()
  for (const width of [320, 768, 1440]) {
    await page.setViewportSize({ width, height: 900 })
    await fits(page)
  }
})
