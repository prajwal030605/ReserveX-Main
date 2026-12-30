import { AccountError, getProfile, refreshToken, request } from '../account/api'

export type Seat = {
  id: string, label: string, sectionName: string, rowLabel: string, seatNo: number,
  x: number, y: number, segment: number, accessible: boolean, pricePaise: number,
  state: 'AVAILABLE' | 'HELD' | 'BOOKED' | 'BLOCKED',
}
export type Plan = {
  showId: string, eventId: string, title: string, venueName: string, city: string, timezone: string,
  serverNow: string, salesOpenAt: string, salesCloseAt: string, startsAt: string, cancelUntil: string, seats: Seat[],
}
export type Hold = {
  orderId: string, showId: string, status: string, seatLabels: string[], showSeatIds: string[],
  totalPaise: number, currency: string, serverNow: string, expiresAt: string, paymentPending?: boolean,
}

export const validId = (id: string) => /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(id)
const text = (s: string) => typeof s === 'string' && s.trim().length > 0
const date = (s: string) => text(s) && Number.isFinite(Date.parse(s))
const money = (n: number) => Number.isSafeInteger(n) && n > 0
export const code = (error: unknown) => error instanceof AccountError ? error.code : 'UNAVAILABLE'
export const seatPath = (id: string) => '/shows/' + id + '/seats'

export async function inventory(id: string): Promise<Plan> {
  // Repeated public availability reads should not extend an idle account session.
  const plan: Plan = await (await request(seatPath(id), { credentials: 'omit' })).json()
  if (plan.showId !== id || !validId(plan.eventId) || ![plan.title, plan.venueName, plan.city, plan.timezone].every(text)
    || ![plan.serverNow, plan.startsAt, plan.salesOpenAt, plan.salesCloseAt, plan.cancelUntil].every(date)
    || !Array.isArray(plan.seats) || new Set(plan.seats.map(s => s.id)).size !== plan.seats.length
    || !plan.seats.every(s => validId(s.id) && [s.label, s.rowLabel, s.sectionName].every(text)
      && [s.seatNo, s.x, s.y, s.segment].every(Number.isSafeInteger) && typeof s.accessible === 'boolean'
      && money(s.pricePaise) && ['AVAILABLE', 'HELD', 'BLOCKED', 'BOOKED'].includes(s.state))) {
    throw new Error('Invalid seating plan')
  }
  new Intl.DateTimeFormat('en-IN', { timeZone: plan.timezone })
  return plan
}

function receipt(hold: Hold) {
  if (!validId(hold.orderId) || !validId(hold.showId) || !date(hold.serverNow) || !date(hold.expiresAt)
    || !money(hold.totalPaise) || hold.currency !== 'INR' || !text(hold.status)
    || !Array.isArray(hold.showSeatIds) || !hold.showSeatIds.every(validId)
    || hold.showSeatIds.length < 1 || hold.showSeatIds.length > 6
    || !Array.isArray(hold.seatLabels) || hold.seatLabels.length !== hold.showSeatIds.length
    || !hold.seatLabels.every(text)) throw new Error('Invalid receipt')
  return hold
}

export async function readHold(id: string) {
  // Include time spent waiting for the response, so a delayed packet cannot give extra time.
  const started = performance.now()
  const hold = receipt(await (await request('/reservations/' + id)).json())
  if (hold.orderId !== id) throw new Error('Wrong receipt')
  return { hold, started }
}

export async function activeHolds(cursor = '') {
  const response = await request('/me/holds?limit=100' + (cursor ? '&cursor=' + encodeURIComponent(cursor) : ''))
  const data: { items: Hold[], nextCursor: string | null } = await response.json()
  if (!Array.isArray(data.items) || !(data.nextCursor === null || text(data.nextCursor))) {
    throw new Error('Invalid holds')
  }
  return { items: data.items.map(receipt), nextCursor: data.nextCursor }
}

export async function loadShow(id: string) {
  const profile = await getProfile(null).catch(error => {
    if (code(error) === 'SIGN_IN_REQUIRED') return null
    throw error
  })
  const customer = profile?.roles.includes('CUSTOMER')
  if (customer) {
    let cursor: string | null = null
    do {
      const page = await activeHolds(cursor ?? '')
      const active = page.items.find(h => h.showId === id)
      if (active) return { orderId: active.orderId }
      cursor = page.nextCursor
    } while (cursor)
  }
  return { plan: await inventory(id), buyer: profile && customer ? profile.id : null, denied: !!profile && !customer }
}

export async function createHold(buyer: string, showId: string, showSeatIds: string[], key: string) {
  const token = await refreshToken()
  if ((await getProfile('CUSTOMER')).id !== buyer) throw new AccountError('ACCOUNT_CHANGED', 'Account changed')
  const response = await request('/reservations', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': token, 'Idempotency-Key': key },
    body: JSON.stringify({ showId, showSeatIds }),
  })
  return receipt(await response.json())
}

export async function release(id: string) {
  await request('/reservations/' + id, { method: 'DELETE', headers: { 'X-CSRF-TOKEN': await refreshToken() } })
}
