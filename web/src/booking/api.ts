import { request, refreshToken } from '../account/api'
import { validId } from '../reservation/api'

export type Booking = {
  orderId: string, showId: string, title: string, venueName: string, city: string, timezone: string,
  startsAt: string, endsAt: string, cancelUntil: string, expiresAt: string, serverNow: string,
  status: 'HELD' | 'CONFIRMED' | 'CANCELLED' | 'EXPIRED' | 'RELEASED', showStatus: string,
  bookingRef: string | null, seatLabels: string[], totalPaise: number, currency: 'INR',
  paymentId: string | null, paymentStatus: 'PENDING' | 'SUCCEEDED' | 'FAILED' | null,
  canCancel: boolean, ticketStatus: 'VALID' | 'USED' | 'MIXED' | 'VOID' | null,
  refundId: string | null, refundStatus: 'QUEUED' | 'PROCESSING' | 'FAILED' | 'SUCCEEDED' | null,
  refundAttempts: number, refundCompletedAt: string | null, refundNeedsReview: boolean,
}
export type Pass = {
  id: string, ticketRef: string, label: string, section: string, status: 'VALID' | 'USED' | 'VOID' | 'EXPIRED',
  usedAt?: string, credential?: string, qrPng?: string,
}

function check(booking: Booking, id: string) {
  if (!validId(id) || booking.orderId !== id || !validId(booking.showId) || booking.currency !== 'INR'
    || !Number.isSafeInteger(booking.totalPaise) || booking.totalPaise <= 0
    || !Array.isArray(booking.seatLabels) || !booking.seatLabels.length
    || ![booking.startsAt, booking.endsAt, booking.cancelUntil, booking.expiresAt, booking.serverNow]
      .every(value => Number.isFinite(Date.parse(value)))
    || !['HELD', 'CONFIRMED', 'CANCELLED', 'EXPIRED', 'RELEASED'].includes(booking.status)
    || typeof booking.canCancel !== 'boolean'
    || (booking.ticketStatus !== null && !['VALID', 'USED', 'MIXED', 'VOID'].includes(booking.ticketStatus))
    || (booking.refundStatus !== null && !['QUEUED', 'PROCESSING', 'FAILED', 'SUCCEEDED'].includes(booking.refundStatus))
    || (booking.refundId !== null && !validId(booking.refundId))
    || !Number.isSafeInteger(booking.refundAttempts) || booking.refundAttempts < 0
    || typeof booking.refundNeedsReview !== 'boolean'
    || (booking.refundCompletedAt !== null && !Number.isFinite(Date.parse(booking.refundCompletedAt)))
    || !(booking.paymentStatus === null ? booking.paymentId === null
      : ['PENDING', 'SUCCEEDED', 'FAILED'].includes(booking.paymentStatus) && validId(booking.paymentId ?? ''))) {
    throw new Error('Incomplete receipt')
  }
  new Intl.DateTimeFormat('en-IN', { timeZone: booking.timezone })
  return booking
}

export async function history(query: string) {
  const page: { items: Booking[], nextCursor: string | null } = await (await request('/bookings?' + query)).json()
  return { items: page.items.map(b => check(b, b.orderId)), nextCursor: page.nextCursor }
}

export async function receipt(id: string) {
  const started = performance.now()
  const hold = check(await (await request('/bookings/' + id)).json(), id)
  return { hold, started }
}

export const confirmed = (b: Booking) => b.status === 'CONFIRMED' && b.showStatus !== 'CANCELLED'
  && b.paymentStatus === 'SUCCEEDED' && !!b.bookingRef

export const refundPending = (booking?: Booking) =>
  !booking?.refundNeedsReview && (booking?.refundStatus === 'QUEUED' || booking?.refundStatus === 'PROCESSING')

export async function cancelBooking(orderId: string) {
  // One whole-order cancellation. The same key works across reloads and lost replies.
  await request('/bookings/' + orderId + '/cancel', {
    method: 'POST', body: JSON.stringify({ confirm: true }),
    headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': await refreshToken(), 'Idempotency-Key': 'cancel:' + orderId },
  })
}

export async function passes(id: string) {
  const page: { booking: Booking, tickets: Pass[] } = await (await request('/bookings/' + id + '/tickets')).json()
  check(page.booking, id)
  if (!page.booking.bookingRef || page.tickets.length !== page.booking.seatLabels.length
    || !page.tickets.every(t => validId(t.id) && page.booking.seatLabels.includes(t.label)
      && (t.status !== 'VALID' || (confirmed(page.booking) && !!t.qrPng && /^[\w-]{43}$/.test(t.credential ?? ''))))) {
    throw new Error('Incomplete ticket group')
  }
  return page
}

export async function pay(booking: Booking) {
  // A lost response or tab reload keeps the same key. Only a recorded failure starts a new attempt.
  const key = 'checkout:' + booking.orderId + ':' + (booking.paymentId ?? 'first')
  await request('/payments', {
    method: 'POST', body: JSON.stringify({ orderId: booking.orderId }),
    headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': await refreshToken(), 'Idempotency-Key': key },
  })
}
