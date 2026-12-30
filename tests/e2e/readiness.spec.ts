import { expect, test, type Page } from '@playwright/test'

const health = '/api/v1/health'

async function expectReady(page: Page) {
  await expect(page.getByRole('heading', { name: 'All systems ready' })).toBeVisible()
  for (const service of ['Spring Boot API', 'PostgreSQL']) {
    await expect(page.getByRole('listitem').filter({ hasText: service })).toContainText('Up')
  }
}

test('reads the real Spring Boot response through the local proxy on load and retry', async ({ page, baseURL }) => {
  for (const action of ['open', 'retry']) {
    const response = page.waitForResponse(baseURL + health)
    if (action === 'open') {
      await page.goto('/status')
    } else {
      await page.keyboard.press('Tab')
      await expect(page.getByRole('link', { name: 'ReserveX home' })).toBeFocused()
      await page.keyboard.press('Tab')
      await expect(page.getByRole('link', { name: 'My account' })).toBeFocused()
      await page.keyboard.press('Tab')
      const button = page.getByRole('button', { name: 'Check again' })
      await expect(button).toBeFocused()
      await button.press('Enter')
    }
    const result = await response
    expect(result.request().method()).toBe('GET')
    expect(result.status()).toBe(200)
    expect(result.headers()['cache-control']).toBe('no-store')
    expect(await result.json()).toEqual({ status: 'UP', database: 'UP' })
    await expectReady(page)
  }
})

test('a failed request clears the previous success and retry reaches the real API', async ({ page }) => {
  await page.goto('/status')
  await expectReady(page)
  await page.route(health, route => route.abort(), { times: 1 })
  await page.getByRole('button', { name: 'Check again' }).click()
  await expect(page.getByRole('heading', { name: 'API unavailable' })).toBeVisible()
  await expect(page.getByText('Unknown')).toBeVisible()
  await expect(page.getByText('Up', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: 'Try again' }).click()
  await expectReady(page)
})

test('a proxy error cannot diagnose the database or expose raw error text', async ({ page }) => {
  await page.route(health, route => route.fulfill({ status: 502, body: 'Internal proxy message' }))
  await page.goto('/status')
  await expect(page.getByRole('heading', { name: 'API unavailable' })).toBeVisible()
  await expect(page.getByRole('listitem').filter({ hasText: 'PostgreSQL' })).toContainText('Unknown')
  await expect(page.getByText(/Spring Boot is running on port 8080/)).toBeVisible()
  await expect(page.getByText('Internal proxy message')).toHaveCount(0)
})

test('a database error keeps the API reachable and offers recovery on a phone', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.route(health, route => route.fulfill({
    status: 503,
    contentType: 'application/problem+json',
    json: { code: 'DATABASE_UNAVAILABLE', status: 503 },
  }), { times: 1 })
  await page.goto('/status')
  await expect(page.getByRole('heading', { name: 'Database unavailable' })).toBeVisible()
  await expect(page.getByRole('listitem').filter({ hasText: 'Spring Boot API' })).toContainText('Up')
  await expect(page.getByRole('listitem').filter({ hasText: 'PostgreSQL' })).toContainText('Unavailable')
  await page.getByRole('button', { name: 'Try again' }).click()
  await expectReady(page)
})

test('an unexpected payload cannot mark either service ready', async ({ page }) => {
  await page.route(health, route => route.fulfill({ json: { status: 'UP' } }))
  await page.goto('/status')
  await expect(page.getByRole('heading', { name: 'Unexpected response' })).toBeVisible()
  await expect(page.getByText('Up', { exact: true })).toHaveCount(0)
})

test('an HTML fallback with status 200 is a failed check', async ({ page }) => {
  await page.route(health, route => route.fulfill({ contentType: 'text/html', body: '<h1>Fallback</h1>' }))
  await page.goto('/status')
  await expect(page.getByRole('heading', { name: 'Unexpected response' })).toBeVisible()
  await expect(page.getByText('Unknown', { exact: true })).toHaveCount(2)
})

test('a stalled check suppresses duplicate requests, times out and can be retried', async ({ page }) => {
  let requests = 0
  page.on('request', request => {
    if (new URL(request.url()).pathname === health) requests++
  })
  // Leave one request unanswered so the browser's real timeout fires.
  await page.route(health, () => {}, { times: 1 })
  await page.goto('/status')
  const button = page.getByRole('button', { name: 'Checking…' })
  await expect(button).toBeDisabled()
  await button.focus()
  await page.keyboard.press('Enter')
  await expect(page.getByRole('heading', { name: 'Still checking' })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Check timed out' })).toBeVisible({ timeout: 12_000 })
  expect(requests).toBe(1)
  await page.getByRole('button', { name: 'Try again' }).click()
  await expectReady(page)
  expect(requests).toBe(2)
})
