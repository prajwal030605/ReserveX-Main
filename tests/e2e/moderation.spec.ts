import { randomUUID } from 'node:crypto'
import { expect, test, type Page, type Browser } from '@playwright/test'

const password = process.env.RESERVEX_DEMO_PASSWORD

test('a signed-out organizer deep link returns to sign-in', async ({ page }) => {
  await page.goto('/organizer/events/new')
  await expect(page.getByRole('button', { name: 'Sign in', exact: true })).toBeVisible()
  expect(new URL(page.url()).searchParams.get('next')).toBe('/organizer/events/new')
})

async function signIn(page: Page, user: string, path: string) {
  await page.goto(path)
  await page.getByLabel('Email address').fill(user + '@demo.reservex.test')
  await page.getByLabel('Password', { exact: true }).fill(password!)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(path)
}

const click = (page: Page, name: string) => page.getByRole('button', { name, exact: true }).click()

async function saveVenue(page: Page, hall: string) {
  await page.getByRole('link', { name: 'Venues' }).click()
  await click(page, 'New venue')
  await page.getByLabel('Venue name').fill(hall)
  await page.getByLabel('Street address').fill('31 Test Avenue')
  await click(page, 'Add row')
  const row = page.getByRole('textbox', { name: 'Row', exact: true }).last()
  await row.fill('A')
  await expect(page.getByRole('alert')).toContainText('Duplicate seat A1')
  await expect(page.getByRole('button', { name: 'Save venue' })).toBeDisabled()
  await row.fill('B')
  await click(page, 'Wheelchair B1')
  await click(page, 'Save venue')
  await expect(page.getByText(hall, { exact: true })).toBeVisible()
}

async function saveDraft(page: Page, name: string) {
  await page.getByRole('link', { name: 'Events', exact: true }).click()
  await page.getByRole('link', { name: 'New event', exact: true }).click()
  await page.getByLabel('Event title').fill(name)
  await page.getByLabel('Category').selectOption('THEATRE')
  await page.getByLabel('Description').fill('An original stage performance.')
  await click(page, 'Save draft')
  await expect(page.getByRole('heading', { name })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Submit for review' })).toBeDisabled()
}

async function addShow(page: Page, hall: string) {
  await page.getByRole('link', { name: 'Add show' }).click()
  await page.getByRole('combobox', { name: 'Venue' }).selectOption({ label: hall + ' · Delhi' })
  await page.getByLabel('Show starts').fill('2035-04-20T19:30')
  await page.getByLabel('Show ends').fill('2035-04-20T21:30')
  await page.getByLabel('Sales open').fill('2035-04-01T09:30')
  await page.getByLabel('Sales close').fill('2035-04-20T19:26')
  await page.getByLabel('Main (₹)').fill('4999')
  await page.locator('summary').click()
  await click(page, 'Block B10')
  await click(page, 'Save show')
  await expect(page.getByRole('alert')).toContainText('five minutes')
  await page.getByLabel('Sales close').fill('2035-04-20T19:25')
  await click(page, 'Save show')
  await expect(page.getByText('19 of 20 seats unblocked')).toBeVisible()
  const response = await page.request.get('/api/v1' + new URL(page.url()).pathname)
  const show = (await response.json()).shows[0]
  expect(show.startsAt).toBe('2035-04-20T14:00:00Z')
  expect(show.seats[0].pricePaise).toBe(499900)
  expect(show.seats.find((s: { label: string }) => s.label === 'B10').blocked).toBe(true)
  await page.getByRole('link', { name: 'Edit show' }).press('Enter')
  await expect(page.getByLabel('Show starts')).toHaveValue('2035-04-20T19:30')
  await expect(page.getByLabel('Main (₹)')).toHaveValue('4999.00')
  await page.getByLabel('Main (₹)').fill('2499.50')
  await page.locator('summary').press('Enter')
  const block = page.getByRole('button', { name: 'Block B10' })
  await expect(block).toHaveAttribute('aria-pressed', 'true')
  await block.press('Space')
  await page.getByRole('button', { name: 'Save show' }).press('Enter')
  await expect(page.getByText('20 of 20 seats unblocked')).toBeVisible()
  await expect(page.getByText('₹2,499.50')).toBeVisible()
  const edited = await page.request.get('/api/v1' + new URL(page.url()).pathname)
  const result = (await edited.json()).shows[0]
  expect(result.id).toBe(show.id)
  expect(result.seats[0].pricePaise).toBe(249950)
  expect(result.seats[0].id).toBe(show.seats[0].id)
}

async function moderator(browser: Browser) {
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } })
  const admin = await context.newPage()
  await signIn(admin, 'admin', '/admin/events')
  return admin
}

test.describe('local staff demo', () => {
  test.skip(!password, 'Enable the local profile and set RESERVEX_DEMO_PASSWORD to run staff flows.')
  test.use({ timezoneId: 'America/New_York', actionTimeout: 7000 })

  test('guest discovers a revised event only after approval and stale decisions cannot reverse it', async ({ page, browser }) => {
    test.setTimeout(60_000)
    const suffix = randomUUID().slice(0, 8)
    const hall = 'Lotus Hall ' + suffix
    const name = 'The Night Train ' + suffix
    await signIn(page, 'organizer.one', '/account')
    await page.getByRole('link', { name: 'Organizer' }).click()
    await saveVenue(page, hall)
    await saveDraft(page, name)
    await addShow(page, hall)
    const id = new URL(page.url()).pathname.split('/').pop()
    const admin = await moderator(browser)
    const guest = await browser.newPage()
    const publicPath = '/api/v1/events/' + id
    async function stillPrivate() {
      expect((await guest.request.get(publicPath)).status()).toBe(404)
      const results = await guest.request.get('/api/v1/events', { params: { q: name } })
      expect((await results.json()).items).toEqual([])
    }
    try {
      await stillPrivate()
      await expect(admin.getByText(name, { exact: true })).toHaveCount(0)
      expect((await admin.request.get('/api/v1/admin/events/' + id)).status()).toBe(404)
      await click(page, 'Submit for review')
      await stillPrivate()
      await expect(page.getByRole('heading', { name: 'Review in progress' })).toBeVisible()
      await admin.getByRole('link', { name: 'Refresh' }).click()
      await admin.getByRole('link', { name: new RegExp(name) }).click()
      await expect(admin.getByRole('button', { name: 'Request changes' })).toBeDisabled()
      await admin.getByLabel('Reason for decision').fill('Include the running time.')
      await click(admin, 'Request changes')
      await click(admin, 'Confirm rejection')
      await expect(admin.getByRole('heading', { name: 'Sent back for changes' })).toBeVisible()
      await stillPrivate()
      await page.reload()
      await expect(page.getByText('Include the running time.')).toBeVisible()
      await click(page, 'Revise draft')
      await page.getByLabel('Description').fill('An original two-hour stage performance.')
      await click(page, 'Save draft')
      await click(page, 'Resubmit for review')
      await stillPrivate()
      await expect(page.getByRole('heading', { name: 'Review in progress' })).toBeVisible()
      await admin.reload()
      await expect(admin.getByText('An original two-hour stage performance.')).toBeVisible()
      const stale = await admin.context().newPage()
      await stale.goto(admin.url())
      await stale.getByLabel('Reason for decision').fill('Old feedback')
      await admin.getByLabel('Reason for decision').fill('Schedule and description verified.')
      await admin.getByRole('button', { name: 'Approve', exact: true }).press('Enter')
      await admin.getByRole('button', { name: 'Confirm publication' }).press('Enter')
      await expect(admin.getByRole('heading', { name: 'Event published' })).toBeVisible()
      await click(stale, 'Request changes')
      await click(stale, 'Confirm rejection')
      await expect(stale.getByRole('alert')).toContainText('Reload latest version')
      await click(stale, 'Reload latest version')
      await expect(stale.getByRole('heading', { name: 'Event published' })).toBeVisible()
      await page.reload()
      await expect(page.getByRole('heading', { name: 'Shows published' })).toBeVisible()
      await expect(page.getByRole('link', { name: 'Add show' })).toHaveCount(0)
      await expect(page.getByRole('button', { name: 'Edit details' })).toHaveCount(0)
      await guest.goto('/events')
      const search = guest.getByRole('searchbox', { name: 'Search events or venues' })
      await search.fill(hall)
      await search.press('Enter')
      await guest.getByRole('link', { name: new RegExp(name) }).click()
      await expect(guest.getByRole('heading', { name })).toBeVisible()
      await expect(guest.getByRole('radio')).toHaveAccessibleName(/7:30 PM IST.*₹2,499.50.*Sales open/)
      const snapshot = await guest.request.get(publicPath)
      expect(snapshot.status()).toBe(200)
      expect(await snapshot.text()).not.toContain('Schedule and description verified.')
      expect((await guest.request.get('/api/v1/me')).status()).toBe(401)
    } finally {
      await guest.close()
      await admin.context().close()
    }
  })

  test('organizers only see their own records and cannot open admin review', async ({ page }) => {
    await signIn(page, 'organizer.one', '/organizer')
    const id = (await (await page.request.get('/api/v1/organizer/events')).json()).items[0].id
    await page.goto('/admin/events')
    await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible()
    await page.context().clearCookies()
    await signIn(page, 'organizer.two', '/organizer/events/' + id)
    await expect(page.getByRole('alert')).toContainText('Choose an event from your list')
    await expect(page.getByRole('button', { name: 'Edit details' })).toHaveCount(0)
    await page.context().clearCookies()
    await signIn(page, 'customer.one', '/organizer')
    await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible()
  })

  test('a queue read can be retried with the keyboard and returns an empty state', async ({ page }) => {
    await page.setViewportSize({ width: 320, height: 740 })
    await page.route('**/api/v1/admin/events', route =>
      route.fulfill({ json: { items: [], nextCursor: null } }))
    await page.route('**/api/v1/admin/events', route => route.abort(), { times: 1 })
    await signIn(page, 'admin', '/admin/events')
    await page.getByRole('button', { name: 'Try again' }).press('Enter')
    await expect(page.getByRole('heading', { name: 'All caught up' })).toBeVisible()
  })

  test('an interrupted draft save preserves input and never replays automatically', async ({ page }) => {
    await signIn(page, 'organizer.two', '/organizer/events/new')
    let writes = 0
    await page.route('**/api/v1/organizer/events', route => {
      if (route.request().method() === 'POST') writes++
      return route.abort()
    })
    await page.getByLabel('Event title').fill('Riverlight afternoons')
    await page.getByLabel('Category').selectOption('COMEDY')
    await page.getByLabel('Description').fill('Two afternoon performances')
    await click(page, 'Save draft')
    await expect(page.getByRole('alert')).toBeVisible()
    await expect(page.getByLabel('Description')).toHaveValue('Two afternoon performances')
    expect(writes).toBe(1)
  })
})
