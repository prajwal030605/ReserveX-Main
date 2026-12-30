import { CalendarDays, CircleAlert, CircleCheck, Clock3, MapPin, Ticket } from 'lucide-react'
import { useEffect, type ReactNode } from 'react'
import { Navigate, useLocation, useParams } from 'react-router'
import { authLink } from '../account/destination'
import { price, when } from '../catalog'
import { validId } from '../reservation/api'
import { Unavailable, Waiting } from '../reservation/Summary'
import type { Booking } from './api'

export function BookingPage({ title, view }: { title: string, view: (id: string) => ReactNode }) {
  const { id = '' } = useParams()
  const { key } = useLocation()
  useEffect(() => { window.scrollTo(0, 0) }, [key])
  return <main className="guide-wrap guide reservation wallet">
    <title>{title + ' · ReserveX'}</title>
    <div className="wallet-body" key={id + title}>
      {validId(id) ? view(id) : <Unavailable title="Booking unavailable" />}
    </div>
  </main>
}

export function ReadIssue({ error, loading, slow, refresh }: {
  error: string, loading: boolean, slow: boolean, refresh: () => void,
}) {
  const { pathname } = useLocation()
  if (error === 'SIGN_IN_REQUIRED') return <Navigate replace to={authLink('login', pathname)} />
  if (['BOOKING_NOT_FOUND', 'ACCOUNT_INACTIVE', 'WORKSPACE_FORBIDDEN'].includes(error)) {
    return <Unavailable title="Booking unavailable" />
  }
  if (loading) return <Waiting slow={slow} />
  return <div className="seat-warning" role="alert">
    {error === 'OFFLINE' ? 'You’re offline. Reconnect to check the latest status.' : 'Couldn’t verify your booking.'}
    <button className="nav-link" onClick={refresh}>Try again</button>
  </div>
}

export function schedule(b: Booking, time = b.startsAt) {
  return when(time, b.timezone, { day: 'numeric', weekday: 'short', month: 'short', year: 'numeric',
    hour: 'numeric', minute: '2-digit', timeZoneName: 'short' })
}

export function Reference({ value, label }: { value: string, label: string }) {
  return <div className="wallet-ref"><span>{label}</span><code>{value}</code></div>
}

export function Receipt({ booking: b, children }: { booking: Booking, children?: ReactNode }) {
  return <article className="ticket wallet-receipt">
    <div className="wallet-event">
      <div className="wallet-stamp" aria-hidden>
        <span>{when(b.startsAt, b.timezone, { month: 'short' })}</span>
        <b>{when(b.startsAt, b.timezone, { day: '2-digit' })}</b>
      </div>
      <div>
        <h2>{b.title}</h2>
        <p><CalendarDays aria-hidden />{schedule(b)}</p>
        <p><MapPin aria-hidden />{b.venueName}, {b.city}</p>
      </div>
    </div>
    <div className="perforation" />
    <div className="wallet-lines">
      <div className="guide-row"><span><Ticket aria-hidden />{b.seatLabels.length === 1 ? '1 seat' : b.seatLabels.length + ' seats'}</span>
        <strong>{b.seatLabels.join(', ')}</strong></div>
      <div className="guide-row"><span>Total · No fees</span><strong>{price(b.totalPaise)}</strong></div>
      {b.bookingRef && <Reference label="Booking reference" value={b.bookingRef} />}
      {children}
    </div>
  </article>
}

export function Policy({ booking: b }: { booking: Booking }) {
  const closed = Date.parse(b.serverNow) > Date.parse(b.cancelUntil)
  return <p className="wallet-policy">{closed ? 'Full cancellation ended ' : 'Full cancellation until '}
    <time dateTime={b.cancelUntil}>{schedule(b, b.cancelUntil)}</time>.</p>
}

export function Refund({ booking: b, refresh, loading }: { booking: Booking, refresh: () => void, loading: boolean }) {
  if (!b.refundStatus) return null
  const review = b.refundNeedsReview
  const done = !review && b.refundStatus === 'SUCCEEDED'
  const failed = !review && b.refundStatus === 'FAILED'
  const Icon = done ? CircleCheck : review || failed ? CircleAlert : Clock3
  const label = review ? 'needs review' : done ? 'completed' : b.refundStatus.toLowerCase()
  return <section className="refund-summary" data-status={review ? 'REVIEW' : b.refundStatus} aria-labelledby="refund-title">
    <div className="guide-row" role="status" aria-atomic="true">
      <h2 id="refund-title"><Icon aria-hidden />Refund <span>{label}</span></h2>
      <strong>{price(b.totalPaise)}</strong>
    </div>
    {review ? <p>We could not verify the refund outcome. Keep your reference and check back for updates.</p>
      : done ? <p>Full simulated refund completed{b.refundCompletedAt && <> on <time dateTime={b.refundCompletedAt}>
      {schedule(b, b.refundCompletedAt)}</time></>}.</p>
      : failed ? <p>Your seats remain released. Keep the refund reference and check back for updates.</p>
      : <p>Your seats were released. A simulated refund is in progress.</p>}
    {b.refundId && <Reference label="Refund reference" value={b.refundId} />}
    <div className="guide-row">
      <span>Refund attempts · {b.refundAttempts}</span>
      {!done && <button disabled={loading} className="nav-link" onClick={refresh}>Check refund status</button>}
    </div>
  </section>
}
