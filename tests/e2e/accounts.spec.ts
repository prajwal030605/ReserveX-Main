import { randomUUID } from 'node:crypto'
import { expect, test, type Page } from '@playwright/test'

const emailField = (page: Page) => page.getByLabel('Email address')
const passwordField = (page: Page) => page.getByLabel('Password', { exact: true })
const signIn = (page: Page) => page.getByRole('button', { name: 'Sign in', exact: true })

// A fresh account per test. No credentials are written to a browser storage fixture.
async function createCustomer(page: Page) {
  const email = 'test-' + randomUUID() + '@example.test'
  const password = randomUUID()
  await page.getByRole('link', { name: 'Create account' }).click()
  await page.getByLabel('Display name').fill('Alex Demo')
  await emailField(page).fill(email)
  await passwordField(page).fill(password)
  const response = page.waitForResponse('**/api/v1/auth/register')
  await page.getByRole('button', { name: 'Create account' }).click()
  expect((await response).status()).toBe(201)
  await expect(page.getByRole('status')).toContainText('Account created')
  await expect(emailField(page)).toHaveValue(email)
  return { email, password }
}

async function logIn(page: Page, password: string) {
  await passwordField(page).fill(password)
  const response = page.waitForResponse('**/api/v1/auth/login')
  await passwordField(page).press('Enter')
  expect((await response).status()).toBe(200)
}

test('a phone user can register, recover from a bad password, reload and sign out', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/')
  await page.getByRole('link', { name: 'My account' }).click()
  const { email, password } = await createCustomer(page)
  await page.getByRole('button', { name: 'Show password' }).click()
  await expect(passwordField(page)).toHaveAttribute('type', 'text')
  await page.getByRole('button', { name: 'Hide password' }).click()
  await passwordField(page).fill(randomUUID())
  await signIn(page).click()
  await expect(page.getByRole('alert')).toContainText('Email or password is incorrect')
  await expect(emailField(page)).toHaveValue(email)
  await logIn(page, password)
  await expect(page.getByText(email)).toBeVisible()
  await page.reload()
  await expect(page.getByRole('link', { name: 'Customer Active' })).toBeVisible()
  await expect(page.getByText('Alex Demo')).toBeVisible()
  const cookie = (await page.context().cookies()).find(c => c.name === 'JSESSIONID')
  expect(cookie?.httpOnly).toBe(true)
  expect(cookie?.sameSite).toBe('Lax')
  expect(await page.evaluate(() => document.cookie.includes('JSESSIONID'))).toBe(false)
  await page.getByRole('button', { name: 'Sign out' }).click()
  await expect(page.getByRole('status')).toContainText('signed out')
  expect((await page.request.get('/api/v1/me')).status()).toBe(401)
  await page.goto('/account')
  await expect(signIn(page)).toBeVisible()
  await expect(page.getByText(email)).toHaveCount(0)
})

test('sign-in preserves the original customer workspace across registration', async ({ page }) => {
  await page.goto('/account?workspace=CUSTOMER')
  const { password } = await createCustomer(page)
  await logIn(page, password)
  await expect(page).toHaveURL(/\/account\?workspace=CUSTOMER$/)
  await expect(page.getByRole('link', { name: 'Customer Active' })).toBeVisible()
})

test('browser edits cannot grant organizer or admin access', async ({ page }) => {
  await page.goto('/account?workspace=ORGANIZER')
  const { password } = await createCustomer(page)
  const denial = page.waitForResponse('**/api/v1/me?workspace=ORGANIZER')
  await logIn(page, password)
  expect((await denial).status()).toBe(403)
  await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible()
  await page.getByRole('link', { name: 'Back to my account' }).click()
  await expect(page.getByRole('link', { name: 'Customer Active' })).toBeVisible()
  await page.evaluate(() => {
    localStorage.setItem('roles', JSON.stringify(['ADMIN', 'ORGANIZER']))
    sessionStorage.setItem('role', 'ADMIN')
  })
  await page.goto('/account?workspace=ADMIN')
  await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible()
  const me = await page.request.get('/api/v1/me')
  expect((await me.json()).roles).toEqual(['CUSTOMER'])
  for (const role of ['ADMIN', 'ORGANIZER']) {
    expect((await page.request.get('/api/v1/me?workspace=' + role)).status()).toBe(403)
  }
})

test('an external destination falls back to the signed-in account', async ({ page, baseURL }) => {
  await page.goto('/login')
  const { email, password } = await createCustomer(page)
  await page.goto('/login?next=' + encodeURIComponent('//example.invalid/account'))
  await emailField(page).fill(email)
  await logIn(page, password)
  await expect(page).toHaveURL(baseURL + '/account')
  await expect(page.getByText(email)).toBeVisible()
})

test('an interrupted sign-in keeps form values and needs an explicit retry', async ({ page }) => {
  await page.goto('/login')
  const { email, password } = await createCustomer(page)
  await page.route('/api/v1/auth/login', route => route.abort(), { times: 1 })
  await passwordField(page).fill(password)
  await signIn(page).click()
  await expect(page.getByRole('alert')).toContainText('Check your connection')
  await expect(emailField(page)).toHaveValue(email)
  await signIn(page).click()
  await expect(page.getByText(email)).toBeVisible()
})
