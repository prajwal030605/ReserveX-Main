import { ArrowLeft, ArrowRight, Check, ChevronRight, Printer, TicketCheck, Tickets as TicketIcon } from 'lucide-react'
import { useEffect } from 'react'
import { Link, Navigate, useSearchParams } from 'react-router'
import { price, when } from '../catalog'
import { useSnapshot } from '../reservation/snapshot'
import { confirmed, history, passes, receipt, refundPending, type Booking, type Pass } from './api'
import { BookingActions, useBookingUpdates } from './Cancellation'
import { BookingPage, Policy, ReadIssue, Receipt, Reference, Refund, schedule } from './Receipt'

const filters = ['All', 'Upcoming', 'Past', 'Cancelled', 'Payments']

function refundLabel(status: NonNullable<Booking['refundStatus']>, review: boolean) {
  if (review) return 'Refund needs review'
  return status === 'SUCCEEDED' ? 'Refunded' : 'Refund ' + status.toLowerCase()
}

function ticketLabel(b: Booking) {
  if (!b.ticketStatus) return 'Not issued'
  if (b.status === 'CANCELLED' || b.showStatus === 'CANCELLED') return 'Void'
  if (b.ticketStatus === 'VALID' && Date.parse(b.endsAt) <= Date.parse(b.serverNow)) return 'Expired'
  return b.ticketStatus === 'MIXED' ? 'Partly used' : b.ticketStatus.toLowerCase()
}

function state(b: Booking) {
  if (b.showStatus === 'CANCELLED' || b.status === 'CANCELLED') return 'Cancelled'
  if (b.refundStatus) return refundLabel(b.refundStatus, b.refundNeedsReview)
  if (confirmed(b)) return Date.parse(b.endsAt) <= Date.parse(b.serverNow) ? 'Past' : 'Confirmed'
  if (b.paymentStatus === 'PENDING') return 'Payment pending'
  if (b.paymentStatus === 'FAILED') return 'Payment failed'
  return b.status[0] + b.status.slice(1).toLowerCase()
}

export function History() {
  const [params] = useSearchParams()
  const filter = filters.find(f => f.toUpperCase() === params.get('filter')) ?? 'All'
  const query = new URLSearchParams({ filter: filter.toUpperCase(), limit: '10' })
  const cursor = params.get('cursor')
  if (cursor) query.set('cursor', cursor)
  return <main className="guide-wrap guide wallet">
    <title>My bookings · ReserveX</title>
    <div className="wallet-list">
      <h1>My bookings</h1>
      <nav className="wallet-tabs" aria-label="Filter bookings">
        {filters.map(f => <Link key={f} aria-current={filter === f ? 'page' : undefined}
          to={f === 'All' ? '/bookings' : '?filter=' + f.toUpperCase()}>{f}</Link>)}
      </nav>
      <Orders key={query.toString()} query={query.toString()} filter={filter} paged={!!cursor} />
    </div>
  </main>
}

function Orders({ query, filter, paged }: { query: string, filter: string, paged: boolean }) {
  const snapshot = useSnapshot(query, history)
  const { data, error } = snapshot
  useEffect(() => { window.scrollTo(0, 0) }, [])
  if (!data || error) return <ReadIssue {...snapshot} />
  const first = '?filter=' + filter.toUpperCase()
  return <>
    {filter === 'Payments' && <p>Payment attempts without a confirmed booking, including late refunds.</p>}
    {!data.items.length && <div className="wallet-empty">
      <TicketIcon aria-hidden /><h2>{filter === 'Payments' ? 'No separate payments' : 'No bookings here yet'}</h2>
      <Link className="guide-button" to="/events">Browse events</Link>
    </div>}
    {data.items.map(b => <Link className="wallet-row" key={b.orderId} to={'/bookings/' + b.orderId}>
      <div><span className={'wallet-state' + (state(b) === 'Confirmed' ? ' valid' : '')}>{state(b)}</span>
        {b.status === 'CANCELLED' && b.refundStatus && <span className="wallet-refund-state">
          {refundLabel(b.refundStatus, b.refundNeedsReview)}
        </span>}
        <h2>{b.title}</h2><p>{schedule(b)} · {b.venueName}, {b.city}</p></div>
      <div className="wallet-seats"><strong>{price(b.totalPaise)}</strong><span>{b.seatLabels.join(', ')}</span></div>
      <ChevronRight aria-hidden />
    </Link>)}
    <div className="guide-row">
      {paged && <Link className="nav-link" to={first}>First page</Link>}
      {data.nextCursor && <Link className="nav-link" to={first + '&cursor=' + encodeURIComponent(data.nextCursor)}>Next page <ArrowRight aria-hidden /></Link>}
    </div>
  </>
}

function Back() {
  return <Link className="nav-link wallet-back" to="/bookings"><ArrowLeft aria-hidden /> My bookings</Link>
}

export function BookingDetail({ confirmed: success = false }: { confirmed?: boolean }) {
  return <BookingPage title={success ? 'Booking status' : 'Booking details'} view={id => <Detail id={id} success={success} />} />
}

function Detail({ id, success }: { id: string, success: boolean }) {
  const snapshot = useSnapshot(id, receipt)
  const { data, loading, error, refresh } = snapshot
  const b = data?.hold
  useBookingUpdates(id, refresh)
  useEffect(() => {
    if (!refundPending(b) || loading || error) return
    const timer = setTimeout(refresh, 2500)
    return () => clearTimeout(timer)
  }, [b, loading, error, refresh])
  if (!data || !b || error) return <ReadIssue {...snapshot} />
  const active = confirmed(b)
  if (success && !active) return <Navigate replace to={'/bookings/' + id} />
  const pending = b.paymentStatus === 'PENDING'
  const cancelled = b.status === 'CANCELLED'
  return <div className="wallet-single">
    {!success && <Back />}
    {success ? <div className="wallet-success" role="status">
      <span><Check aria-hidden strokeWidth={3} /></span><h1>Booking confirmed</h1>
      <p>{b.seatLabels.length === 1 ? 'Your ticket is ready.' : 'Your ' + b.seatLabels.length + ' tickets are ready.'}</p>
    </div> : <h1>{cancelled ? 'Booking cancelled' : 'Booking details'}</h1>}
    {cancelled && <p role="status">All seats have been released. The tickets are no longer valid.</p>}
    <Receipt booking={b}>
      {!success && <div className="wallet-facts">
        <div className="guide-row"><span>Order</span><strong>{b.status.toLowerCase()}</strong></div>
        <div className="guide-row"><span>Tickets</span><strong>{ticketLabel(b)}</strong></div>
        <div className="guide-row"><span>Simulated payment</span><strong>{b.paymentStatus?.toLowerCase() ?? 'Not started'}</strong></div>
        {b.paymentId && <details className="wallet-payment"><summary>Payment reference</summary>
          <code>{b.paymentId}</code></details>}
      </div>}
    </Receipt>
    {b.refundStatus && <Refund booking={b} refresh={refresh} loading={loading} />}
    {active && !success && <BookingActions booking={b} started={data.started} loading={loading} refresh={refresh} />}
    {success && <>
      <Policy booking={b} />
      <Link className="primary-action" to={'/bookings/' + id + '/tickets'}><TicketCheck aria-hidden /> View tickets</Link>
      <Link className="guide-outline" to={'/bookings/' + id}>Booking details</Link>
    </>}
    {(pending || (b.status === 'HELD' && b.showStatus === 'PUBLISHED')) &&
      <Link className="primary-action" to={'/checkout/' + id + '/pay'}>{pending ? 'Check payment status' : 'Resume payment'}</Link>}
    {success && <Link className="nav-link" to="/bookings">My bookings <ArrowRight aria-hidden /></Link>}
  </div>
}

export function Tickets() {
  return <BookingPage title="Your tickets" view={id => <Group id={id} />} />
}

function Group({ id }: { id: string }) {
  const snapshot = useSnapshot(id, passes)
  const { data, error, loading, refresh } = snapshot
  useBookingUpdates(id, refresh)
  // Avoid displaying a cached credential during a reconnect or tab switch.
  if (!data || error || loading) return <ReadIssue {...snapshot} />
  return <div className="wallet-list">
    <div className="guide-row"><Back />
      <button className="nav-link" onClick={refresh}>Refresh tickets</button></div>
    <h1>Your tickets</h1>
    {data.booking.status === 'CANCELLED' ? <p className="wallet-info">This booking was cancelled. All tickets are void.
      {' '}<Link className="nav-link" to={'/bookings/' + id}>View refund details</Link></p>
      : <p>Show one ticket per person at the door. Keep your QR and manual code private.</p>}
    <div className="pass-grid">
      {data.tickets.map((ticket, i) => <Admission key={ticket.id} booking={data.booking} ticket={ticket} number={i + 1} />)}
    </div>
  </div>
}

function Admission({ booking: b, ticket: t, number }: { booking: Booking, ticket: Pass, number: number }) {
  const valid = t.status === 'VALID' && !!t.credential && !!t.qrPng
  return <article className="ticket admission" aria-label={'Ticket for seat ' + t.label}>
    <div className="pass-top">
      <span><TicketIcon aria-hidden /> ReserveX</span><span>Demo · {number} of {b.seatLabels.length}</span>
    </div>
    <div className="pass-info">
      <h2>{b.title}</h2><p>{schedule(b)}</p><p>{b.venueName}, {b.city}</p>
      <div className="guide-row"><strong>{t.section} · Seat {t.label}</strong>
        <span className={'wallet-state' + (valid ? ' valid' : '')}>{t.status.toLowerCase()}</span></div>
    </div>
    <div className="perforation" />
    <div className="pass-code">
      {valid ? <img width="212" height="212" alt={'Admission QR for seat ' + t.label} src={'data:image/png;base64,' + t.qrPng} />
        : <p>{t.usedAt ? 'Entry recorded ' + when(t.usedAt, b.timezone) : 'Unavailable for entry.'}</p>}
      <Reference label="Ticket reference" value={t.ticketRef} />
      {valid && <>
        <details><summary>Manual entry code</summary><code>{t.credential}</code></details>
        <a className="guide-outline" target="_blank" rel="noreferrer" href={'/api/v1/tickets/' + t.id + '/print'}>
          <Printer aria-hidden /> Print seat {t.label}<span className="sr-only"> (opens printable ticket)</span>
        </a>
      </>}
    </div>
  </article>
}
