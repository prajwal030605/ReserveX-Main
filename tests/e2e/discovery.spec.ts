import { randomUUID } from 'node:crypto'
import { expect, test, type Page } from '@playwright/test'

const listing = '/api/v1/events'
const detailId = randomUUID()
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true })
const searchBox = (page: Page) => page.getByRole('searchbox', { name: 'Search events or venues' })

test('guest keeps filters after refresh, corrects reversed prices and clears an empty search', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/')
  const query = 'No such hall ' + randomUUID()
  await searchBox(page).fill(query)
  await searchBox(page).press('Enter')
  await expect(page.getByRole('heading', { name: 'No events found' })).toBeVisible()
  await button(page, 'Filters').click()
  const sheet = page.getByRole('dialog')
  await sheet.getByLabel('City').fill('Delhi')
  await sheet.getByLabel('Category').selectOption('COMEDY')
  await sheet.getByLabel('Show date').fill('2031-02-15')
  await sheet.getByLabel('Minimum price').fill('499.50')
  await sheet.getByLabel('Maximum price').fill('399')
  await button(page, 'Apply filters').click()
  await expect(sheet.getByRole('alert')).toContainText('Maximum')
  await sheet.getByLabel('Maximum price').fill('900')
  await button(page, 'Apply filters').click()
  await expect(sheet).toHaveCount(0)
  const params = new URL(page.url()).searchParams
  expect(Object.fromEntries(params)).toEqual({
    q: query, city: 'Delhi', category: 'COMEDY', date: '2031-02-15', minPaise: '49950', maxPaise: '90000',
  })
  await page.reload()
  await expect(searchBox(page)).toHaveValue(query)
  await button(page, 'Filters').press('Enter')
  await expect(sheet.getByLabel('Category')).toHaveValue('COMEDY')
  await expect(sheet.getByLabel('Show date')).toHaveValue('2031-02-15')
  await expect(sheet.getByLabel('Minimum price')).toHaveValue('499.50')
  await page.keyboard.press('Escape')
  await expect(button(page, 'Filters')).toBeFocused()
  await page.getByRole('link', { name: 'Clear filters' }).click()
  await expect(page).toHaveURL('/events')
  await expect(searchBox(page)).toHaveValue('')
})

test('bad filters, failed reads and unavailable links offer a way back', async ({ page }) => {
  await page.goto('/events?date=invalid')
  await expect(page.getByRole('alert')).toContainText('filters')
  await page.route('**/api/v1/events', route => route.abort(), { times: 1 })
  await page.getByRole('link', { name: 'Clear filters' }).click()
  await expect(page.getByRole('alert')).toContainText('unavailable')
  await button(page, 'Try again').press('Enter')
  await expect(page.getByRole('heading', { name: 'All events' })).toBeVisible()
  await expect(page.getByRole('alert')).toHaveCount(0)
  await page.goto('/events/' + detailId)
  await expect(page.getByRole('heading', { name: 'Event unavailable' })).toBeVisible()
  await page.getByRole('link', { name: 'Back to events' }).click()
  await expect(page).toHaveURL('/events')
})

test('a late result cannot replace the current search', async ({ page }) => {
  await page.route('**/api/v1/events?q=slow', () => {})
  await page.goto('/events?q=slow')
  await expect(page.getByRole('status')).toContainText('Waking up')
  await searchBox(page).fill(randomUUID())
  await searchBox(page).press('Enter')
  await expect(page.getByRole('heading', { name: 'No events found' })).toBeVisible()
})

test('search remains usable at double zoom on a tablet', async ({ page }) => {
  await page.setViewportSize({ width: 768, height: 960 })
  await page.goto('/events')
  await page.evaluate(() => { document.body.style.zoom = '2' })
  const input = searchBox(page)
  await expect(input).toBeVisible()
  expect((await input.boundingBox())!.width).toBeGreaterThan(250)
  await input.fill(randomUUID())
  await input.press('Enter')
  await expect(page.getByRole('heading', { name: 'No events found' })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('incomplete listing responses fail safely and recover without losing the query', async ({ page }) => {
  await page.route('**/api/v1/events?q=*', route => route.fulfill({ json: { items: [{ title: 'Partial' }] } }), { times: 1 })
  const query = randomUUID()
  await page.goto('/events?q=' + query)
  await expect(page.getByRole('alert')).toContainText('unavailable')
  await expect(page.getByText('Partial')).toHaveCount(0)
  await expect(searchBox(page)).toHaveValue(query)
  await button(page, 'Try again').click()
  await expect(page.getByRole('heading', { name: 'No events found' })).toBeVisible()
})

test('sold-out, closed and blocked shows cannot be selected or restored from a stale URL', async ({ page }) => {
  const shows = ['SOLD_OUT', 'CLOSED', 'UNAVAILABLE', 'ON_SALE'].map((state, index) => ({
    id: randomUUID(), venueName: 'Show room ' + index, city: 'Delhi', address: '2 Park Lane', timezone: 'Asia/Kolkata',
    startsAt: '2031-03-1' + index + 'T14:00:00Z', endsAt: '2031-03-1' + index + 'T15:30:00Z',
    cancelUntil: '2031-03-08T14:00:00Z', serverNow: '2031-03-01T14:00:00Z',
    salesOpenAt: '2031-02-01T14:00:00Z', salesCloseAt: '2031-03-10T13:55:00Z',
    state, remaining: index === 3 ? 2 : 0, accessibleRemaining: 0, minPaise: 99900, maxPaise: 99900,
  }))
  await page.route('**' + listing + '/' + detailId, route => route.fulfill({ json: {
    id: detailId, title: 'Rain', slug: 'rain', category: 'THEATRE', description: 'Evening play',
    holdSeconds: 300, maxSeats: 6, shows,
  } }))
  await page.setViewportSize({ width: 320, height: 740 })
  await page.goto('/events/' + detailId + '?show=' + shows[0].id)
  await expect(page.getByRole('alert')).toContainText('Choose another show')
  for (const state of ['Sold out', 'Sales closed', 'Unavailable']) {
    await expect(page.getByRole('radio', { name: new RegExp(state) })).toBeDisabled()
  }
  const open = page.getByRole('radio', { name: /Show room 3/ })
  await expect(open).not.toBeChecked()
  await open.press('Space')
  await expect(open).toBeChecked()
  await expect(page.getByRole('alert')).toHaveCount(0)
  await expect(page.getByText('No wheelchair spaces available')).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('changing shows cannot postpone a refresh at the server sales deadline', async ({ page }) => {
  await page.clock.install({ time: new Date('2028-06-10T10:00:00Z') })
  const ids = [randomUUID(), randomUUID()]
  let reads = 0
  await page.route('**' + listing + '/' + detailId, route => {
    reads++
    const shows = ids.map((id, index) => ({
      id, venueName: 'Local room ' + index, city: 'Delhi', address: '2 Park Lane', timezone: 'Asia/Kolkata',
      startsAt: '2031-03-10T14:00:00Z', endsAt: '2031-03-10T16:00:00Z', cancelUntil: '2031-03-09T14:00:00Z',
      serverNow: reads === 1 ? '2031-03-10T13:54:50Z' : '2031-03-10T13:55:01Z',
      salesOpenAt: '2031-02-01T14:00:00Z', salesCloseAt: '2031-03-10T13:55:00Z',
      state: reads === 1 ? 'ON_SALE' : 'CLOSED', remaining: 2, accessibleRemaining: 1, minPaise: 50000, maxPaise: 50000,
    }))
    return route.fulfill({ json: { id: detailId, title: 'A reading', slug: 'reading', category: 'THEATRE',
      description: 'Evening play', holdSeconds: 300, maxSeats: 6, shows } })
  })
  await page.goto('/events/' + detailId)
  await expect(page.getByRole('radio').first()).toBeChecked()
  await page.clock.fastForward(8000)
  const second = page.getByRole('radio').last()
  await second.click()
  await expect(second).toBeChecked()
  await expect(page).toHaveURL('/events/' + detailId + '?show=' + ids[1])
  await page.clock.fastForward(3000)
  await expect(page.getByRole('radio').last()).toBeDisabled({ timeout: 2500 })
  expect(reads).toBe(2)
})

test.describe('fresh local discovery demo', () => {
  test.skip(!process.env.RESERVEX_DEMO_PASSWORD, 'Requires a local catalog with the seeded events.')
  test.use({ timezoneId: 'America/New_York' })

  test('the matched Delhi night survives a venue date search and a direct link', async ({ page }) => {
    const first = (await (await page.request.get(listing + '?q=midnight%20frequencies')).json()).items[0]
    const event = await (await page.request.get(listing + '/' + first.id)).json()
    const show = event.shows[1]
    const date = new Intl.DateTimeFormat('en-CA', { timeZone: show.timezone,
      year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date(show.startsAt))
    await page.goto('/events?city=Delhi&date=' + date + '&q=Riverlight&minPaise=100000&maxPaise=250000')
    await page.getByRole('link', { name: /Midnight Frequencies.*From ₹2,499/ }).click()
    expect(new URL(page.url()).searchParams.get('show')).toBe(show.id)
    await page.reload()
    await expect(page.getByRole('radio').last()).toBeChecked()
    await page.getByRole('link', { name: 'Back to events' }).click()
    expect(new URL(page.url()).searchParams.get('date')).toBe(date)
  })

  test('a guest compares both Delhi nights by keyboard and keeps their show on reload', async ({ page }) => {
    await page.goto('/')
    await expect(page.getByRole('heading', { name: 'Midnight Frequencies' })).toBeVisible()
    await expect(page.getByText('From ₹999', { exact: true }).first()).toBeVisible()
    await expect(page.getByText('Open Mic Rehearsal')).toHaveCount(0)
    await page.getByRole('link', { name: 'View show' }).press('Enter')
    const options = page.getByRole('radio')
    await expect(options).toHaveCount(2)
    await expect(options.first()).toBeChecked()
    await expect(options.first()).toHaveAccessibleName(/7:30 pm IST/i)
    const previous = new URL(page.url()).searchParams.get('show')
    await options.first().press('ArrowDown')
    await expect(options.last()).toBeChecked()
    expect(new URL(page.url()).searchParams.get('show')).not.toBe(previous)
    await page.reload()
    await expect(options.last()).toBeChecked()
    await expect(page.getByText('2 wheelchair spaces available')).toBeVisible()
    await expect(page.getByText('7 Riverlight Lane')).toBeVisible()
    await expect(page.getByText(/5 minutes/)).toBeVisible()
    for (const choice of await options.all()) {
      await expect(choice).toHaveAccessibleName(/Riverlight Hall, Delhi · 2 hr.*₹999 – ₹4,999.*59 seats available/)
    }
    expect((await page.request.get('/api/v1/me')).status()).toBe(401)
  })

  test('city, category, pagination and show links follow real catalog data on a phone', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto('/events?city=Delhi&limit=1')
    await page.getByRole('link', { name: 'Next events' }).click()
    await expect(page.getByRole('link', { name: /The Last Metro/ })).toBeVisible()
    await button(page, 'Filters').click()
    await page.getByRole('dialog').getByLabel('Category').selectOption('CONCERT')
    await button(page, 'Apply filters').click()
    expect(new URL(page.url()).searchParams.has('cursor')).toBe(false)
    await searchBox(page).fill('Amber Terrace')
    await searchBox(page).press('Enter')
    await page.getByRole('link', { name: /Rooftop Sessions/ }).click()
    await expect(page.getByRole('radio', { name: /Sales open/ })).toBeDisabled()
    await expect(page.getByText('18 Skyline Lane')).toBeVisible()
    await expect(page.getByText('No wheelchair spaces available')).toBeVisible()
    expect(new URL(page.url()).searchParams.get('show')).toBeTruthy()
    await page.getByRole('link', { name: 'Back to events' }).click()
    await expect(searchBox(page)).toHaveValue('Amber Terrace')
    await page.getByRole('button', { name: /Change city/ }).click()
    await page.getByRole('dialog').getByLabel('City').fill('Mumbai')
    await button(page, 'Set city').click()
    await expect(page.getByRole('heading', { name: 'No events found' })).toBeVisible()
  })
})
