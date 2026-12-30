import { expect, test, type Locator, type Page } from '@playwright/test'

const password = process.env.RESERVEX_DEMO_PASSWORD
test.skip(!password, 'Requires a fresh disposable local demo.')
// Never save a ticket, printed QR or an input value in a trace, video or screenshot.
test.use({ screenshot: 'off', trace: 'off', video: 'off' })

const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true })
const link = (page: Page, name: string) => page.getByRole('link', { name, exact: true })
const seat = (page: Page, label: string) => page.getByRole('button', { name: new RegExp(' ' + label + ',') })
const heading = (page: Page, name: string) => page.getByRole('heading', { name, exact: true })
const payments = '/api/v1/payments'

async function tabTo(page: Page, element: Locator) {
  await expect(element).toBeVisible()
  for (let i = 0; i < 24 && !await element.evaluate(node => node === document.activeElement); i++) {
    await page.keyboard.press('Tab')
  }
  await expect(element).toBeFocused()
  await expect(element).toBeInViewport()
  if (await element.evaluate(node => node.matches('a,button'))) await expect(element).toHaveCSS('outline-style', 'solid')
}

async function signIn(page: Page, user: string, path: string) {
  await page.goto('/login?next=' + encodeURIComponent(path))
  const email = page.getByLabel('Email address')
  await tabTo(page, email)
  await page.keyboard.type(user + '@demo.reservex.test')
  await page.keyboard.press('Tab')
  await expect(page.getByLabel('Password', { exact: true })).toBeFocused()
  await page.keyboard.insertText(password!)
  await page.keyboard.press('Enter')
  await expect(page).toHaveURL(path)
}

async function chooseShow(page: Page, name: string) {
  const listing = await (await page.request.get('/api/v1/events?q=' + encodeURIComponent(name))).json()
  const event = listing.items.find((item: { title: string }) => item.title === name)
  expect(event, 'Use a fresh catalog with the requested show').toBeTruthy()
  const performance = (await (await page.request.get('/api/v1/events/' + event.id)).json()).shows[0]
  await signIn(page, 'customer.one', '/shows/' + performance.id + '/seats')
  await expect(seat(page, 'A1')).toBeVisible()
  return { event: event.id, show: performance.id }
}

async function fits(page: Page) {
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
}

async function single(page: Page, label: string) {
  await chooseShow(page, 'Midnight Frequencies')
  await seat(page, label).click()
  await button(page, 'Hold 1 seat').click()
  await link(page, 'Continue to payment').click()
  await expect(button(page, 'Simulate payment · ₹4,999')).toBeEnabled()
}

test('keyboard purchase survives refresh, lost payment reply and zoom, then prints one ticket per seat', async ({ page }) => {
  await chooseShow(page, 'Midnight Frequencies')
  await tabTo(page, seat(page, 'A1'))
  for (const key of ['ArrowDown', 'ArrowDown', 'ArrowRight', 'ArrowRight', 'Space', 'ArrowRight', 'Space']) {
    await page.keyboard.press(key)
  }
  await expect(seat(page, 'C4')).toHaveAccessibleName('Gold C4, ₹2,499, Selected')
  await tabTo(page, button(page, 'Hold 2 seats'))
  await page.keyboard.press('Enter')
  await expect(page.getByRole('timer')).toBeVisible()
  const deadline = await page.locator('time').getAttribute('datetime')
  await page.reload()
  await expect(page.locator('time')).toHaveAttribute('datetime', deadline!)
  await tabTo(page, link(page, 'Continue to payment'))
  await page.keyboard.press('Enter')
  await expect(heading(page, 'Simulated payment')).toBeVisible()
  await expect(page.getByText(/Full cancellation until.*IST/)).toBeVisible()
  await page.evaluate(() => { document.body.style.zoom = '2' })
  await fits(page)
  const pay = button(page, 'Simulate payment · ₹4,998')
  await expect(pay).toBeEnabled()
  await page.context().setOffline(true)
  await expect(pay).toBeDisabled()
  await expect(page.getByText('C3, C4')).toBeVisible()
  await page.context().setOffline(false)
  await expect(pay).toBeEnabled()
  await tabTo(page, pay)
  let writes = 0
  await page.route('**' + payments, async route => {
    writes++
    const accepted = await route.fetch()
    expect(accepted.status()).toBe(202)
    await route.abort()
  })
  await page.keyboard.press('Enter')
  await expect(heading(page, 'Booking confirmed')).toBeVisible()
  await fits(page)
  expect(writes).toBe(1)
  await tabTo(page, link(page, 'View tickets'))
  await page.keyboard.press('Enter')
  for (const label of ['C3', 'C4']) {
    await expect(page.getByRole('img', { name: 'Admission QR for seat ' + label })).toBeVisible()
  }
  await fits(page)
  const print = page.getByRole('link', { name: /Print seat C3/ })
  await tabTo(page, print)
  const popup = page.waitForEvent('popup')
  await page.keyboard.press('Enter')
  const paper = await popup
  await expect(paper.getByRole('img', { name: 'Admission QR' })).toHaveCount(1)
  await expect(paper.getByRole('heading', { name: /Seat C3/ })).toBeVisible()
  await paper.emulateMedia({ media: 'print' })
  await fits(paper)
  await paper.close()
  await tabTo(page, link(page, 'My bookings'))
  await page.keyboard.press('Enter')
  await tabTo(page, link(page, 'Upcoming'))
  await page.keyboard.press('Enter')
  await expect(page.getByText('C3, C4')).toBeVisible()
  await fits(page)
  await link(page, 'Cancelled').press('Enter')
  await expect(link(page, 'Browse events')).toBeVisible()
})

test('failed and pending reads never produce a false confirmation or second charge', async ({ page }) => {
  await single(page, 'B7')
  const payment = page.url()
  const id = new URL(payment).pathname.split('/')[2]
  const order = '**/api/v1/bookings/' + id
  const keys: string[] = []
  let mode: 'failed' | 'pending' | 'late' | 'expired' = 'failed'
  await page.route(order, async route => {
    const read = await route.fetch()
    const booking = await read.json()
    booking.paymentId = 'a0027a79-a6af-4446-b737-2de24bbec31a'
    booking.paymentStatus = mode === 'pending' ? 'PENDING' : mode === 'late' ? 'SUCCEEDED' : 'FAILED'
    if (mode === 'late' || mode === 'expired') booking.status = 'EXPIRED'
    if (mode === 'late') booking.refundStatus = 'QUEUED'
    await route.fulfill({ json: booking })
  })
  await page.route('**' + payments, async route => {
    keys.push(route.request().headers()['idempotency-key'])
    await route.fulfill({ status: 202, json: { status: 'PENDING' } })
  })
  await button(page, 'Simulate payment · ₹4,999').click()
  await expect(page.getByRole('alert')).toContainText('payment failed')
  mode = 'pending'
  await button(page, 'Retry payment · ₹4,999').click()
  await expect(heading(page, 'Payment pending')).toBeVisible()
  await page.reload()
  await expect(button(page, 'Check payment status')).toBeVisible()
  await expect(page.getByRole('button', { name: /Simulate payment|Retry payment/ })).toHaveCount(0)
  await page.goto('/bookings/' + id + '/confirmed')
  await expect(heading(page, 'Booking details')).toBeVisible()
  await expect(link(page, 'View tickets')).toHaveCount(0)
  mode = 'late'
  await page.route('**/api/v1/reservations/' + id, route =>
    route.fulfill({ status: 410, json: { code: 'HOLD_EXPIRED' } }), { times: 1 })
  await page.goto('/checkout/' + id)
  await expect(page.getByText(/simulated refund is in progress/)).toBeVisible()
  await link(page, 'View refund details').click()
  await expect(page.getByText('queued', { exact: true })).toBeVisible()
  await expect(link(page, 'View tickets')).toHaveCount(0)
  mode = 'expired'
  await page.goto(payment)
  await expect(link(page, 'Choose seats again')).toBeVisible()
  expect(keys).toHaveLength(2)
  expect(new Set(keys).size).toBe(2)
  await page.goto('/checkout/' + id)
  await button(page, 'Release seats').click()
  await expect(heading(page, 'Seats released')).toBeVisible()
})

test('unacknowledged attempt uses the same key on retry after reload', async ({ page }) => {
  await single(page, 'B8')
  const keys: string[] = []
  await page.route('**' + payments, async route => {
    keys.push(route.request().headers()['idempotency-key'])
    if (keys.length === 1) await route.abort()
    else await route.continue()
  })
  await button(page, 'Simulate payment · ₹4,999').click()
  await expect(page.getByRole('alert')).toContainText('No payment recorded')
  await page.reload()
  await button(page, 'Simulate payment · ₹4,999').click()
  await expect(heading(page, 'Booking confirmed')).toBeVisible()
  expect(keys).toHaveLength(2)
  expect(new Set(keys).size).toBe(1)
  await link(page, 'My bookings').click()
  await page.getByRole('link', { name: /Midnight Frequencies.*B8/ }).click()
  await expect(link(page, 'View tickets')).toBeVisible()
})

// The opt-in show starts in 50 minutes. Use a fresh local seed and the DELAYED_SUCCESS simulator.
if (process.env.RESERVEX_ENTRY_DEMO === '1') test.describe('Live entry', () => {
  test.use({ viewport: { width: 390, height: 844 }, hasTouch: true })

  test('phone purchase, delayed payment recovery, manual entry, duplicate and camera replay', async ({ page, browser }) => {
    const { event, show } = await chooseShow(page, 'Soundcheck Live')
    await seat(page, 'A5').tap()
    await seat(page, 'A6').tap()
    await button(page, 'Hold 2 seats').tap()
    await expect(page.getByRole('timer')).toBeVisible()
    const checkout = page.url()
    await page.reload()
    await link(page, 'Continue to payment').tap()
    await expect(heading(page, 'Simulated payment')).toBeVisible()
    await expect(page.getByText(/Full cancellation ended/)).toBeVisible()
    await fits(page)
    let paymentsSent = 0
    page.on('request', r => { if (r.url().endsWith(payments)) paymentsSent++ })
    await button(page, 'Simulate payment · ₹9,998').tap()
    await expect(heading(page, 'Payment pending')).toBeVisible()
    await page.goto(checkout)
    await expect(button(page, 'Check payment status')).toBeVisible()
    await expect(button(page, 'Release seats')).toHaveCount(0)
    await page.reload()
    await expect(heading(page, 'Booking confirmed')).toBeVisible({ timeout: 12000 })
    expect(paymentsSent).toBe(1)
    await fits(page)
    await link(page, 'View tickets').tap()
    const first = page.getByRole('article', { name: 'Ticket for seat A5' })
    const second = page.getByRole('article', { name: 'Ticket for seat A6' })
    await expect(first.getByRole('img')).toBeVisible()
    await fits(page)
    await first.getByText('Manual entry code').tap()
    const code = await first.locator('details code').innerText()
    const qr = await second.getByRole('img').getAttribute('src')
    await first.getByText('Manual entry code').tap()
    const staff = await browser.newPage({ viewport: { width: 390, height: 844 }, hasTouch: true })
    try {
      await signIn(staff, 'organizer.one', '/organizer/events/' + event)
      await link(staff, 'Check in').tap()
      await expect(staff).toHaveURL('/organizer/shows/' + show + '/scan')
      await fits(staff)
      const camera = button(staff, 'Scan QR with camera')
      await staff.evaluate(() => {
        navigator.mediaDevices.getUserMedia = async () => { throw new DOMException('Denied', 'NotAllowedError') }
      })
      await camera.tap()
      const field = staff.getByLabel('Manual entry code')
      await expect(field).toBeFocused()
      await expect(staff.getByRole('alert')).toContainText('Camera unavailable')
      await staff.context().setOffline(true)
      await expect(button(staff, 'Check ticket')).toBeDisabled()
      await staff.context().setOffline(false)
      for (const title of ['Admitted', 'Already used']) {
        await field.fill(code)
        await button(staff, 'Check ticket').tap()
        await expect(heading(staff, title)).toBeVisible()
        await expect(staff.getByRole('status')).toContainText(title === 'Admitted' ? 'Seat A5' : 'Do not admit again')
        await fits(staff)
        await button(staff, 'Next ticket').tap()
      }

      // Supply the actual second QR as a camera frame. Decode it in the real browser scanner.
      await staff.evaluate(async src => {
        const canvas = document.createElement('canvas')
        const image = new Image()
        image.src = src!
        await image.decode()
        canvas.width = canvas.height = image.naturalWidth
        const stream = canvas.captureStream(10)
        navigator.mediaDevices.getUserMedia = async () => stream
        const timer = window.setInterval(() => {
          if (!stream.active) {
            document.body.dataset.cameraStopped = 'yes'
            clearInterval(timer)
          } else canvas.getContext('2d')!.drawImage(image, 0, 0)
        }, 100)
      }, qr)
      await staff.route('**/check-ins', async route => {
        const accepted = await route.fetch()
        expect(accepted.status()).toBe(200)
        await route.abort()
      }, { times: 1 })
      await camera.tap()
      await expect(heading(staff, 'Entry unverified')).toBeVisible()
      await expect(staff.locator('body')).toHaveAttribute('data-camera-stopped', 'yes')
      await button(staff, 'Check same scan').tap()
      await expect(heading(staff, 'Previous entry')).toBeVisible()
      await expect(staff.getByRole('status')).toContainText('Seat A6')
      await expect(staff.getByRole('status')).toContainText('Do not admit again')
    } finally {
      await staff.close()
    }
    await button(page, 'Refresh tickets').tap()
    await expect(page.getByText(/Entry recorded/)).toHaveCount(2)
    await expect(page.locator('.pass-code img, .pass-code a, .pass-code details')).toHaveCount(0)
  })
})
