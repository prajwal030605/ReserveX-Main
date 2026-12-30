import { ArrowLeft, Clock3, RefreshCw, ShieldCheck } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { Link, Navigate } from 'react-router'
import { price, when } from '../catalog'
import { seatPath } from '../reservation/api'
import { useDeadline } from '../reservation/Checkout'
import { useSnapshot } from '../reservation/snapshot'
import { confirmed, pay, receipt, refundPending } from './api'
import { BookingPage, Policy, ReadIssue, Receipt } from './Receipt'

export function Payment() {
  return <BookingPage title="Simulated payment" view={id => <Progress id={id} />} />
}

function Progress({ id }: { id: string }) {
  const snapshot = useSnapshot(id, receipt)
  const { data, loading, error, refresh } = snapshot
  const booking = data?.hold
  const pending = booking?.paymentStatus === 'PENDING'
  const { seconds, announcement } = useDeadline(pending ? undefined : data)
  const running = useRef(false)
  const [submitting, setSubmitting] = useState(false)
  const [uncertain, setUncertain] = useState(false)

  useEffect(() => {
    if ((!pending && !refundPending(booking)) || loading || error) return
    const handle = setTimeout(refresh, 2000)
    return () => clearTimeout(handle)
  }, [booking, pending, loading, error, refresh])

  if (!booking) return <ReadIssue {...snapshot} />
  const detail = '/bookings/' + id
  if (booking.status === 'CANCELLED' || booking.refundNeedsReview
    || booking.refundStatus === 'SUCCEEDED' || booking.refundStatus === 'FAILED') {
    return <Navigate replace to={detail} />
  }
  if (confirmed(booking)) return <Navigate replace to={detail + '/confirmed'} />
  const expired = booking.status === 'EXPIRED' || seconds === 0
  const payable = booking.status === 'HELD' && booking.showStatus === 'PUBLISHED'
    && !expired && (!booking.paymentStatus || booking.paymentStatus === 'FAILED')
  const blocked = loading || !!error || submitting || !seconds
  const failed = booking.paymentStatus === 'FAILED'

  async function submit() {
    if (!booking || blocked || !payable || running.current || !navigator.onLine) return
    running.current = true
    setSubmitting(true)
    setUncertain(false)
    try {
      await pay(booking)
    } catch {
      setUncertain(true)
    } finally {
      // Even a successful POST is just acceptance. Only the owner read can confirm this booking.
      refresh()
      running.current = false
      setSubmitting(false)
    }
  }

  const title = pending ? 'Payment pending' : booking.refundStatus ? 'Refund pending'
    : payable ? 'Simulated payment' : expired ? 'Hold expired' : 'Checkout closed'
  return <div className="wallet-single">
    {payable && !submitting && <Link className="nav-link wallet-back" to={'/checkout/' + id}><ArrowLeft aria-hidden /> Checkout</Link>}
    <h1>{title}</h1>
    <span role="status" className="sr-only" aria-atomic="true">
      {pending || !payable ? title : submitting ? 'Submitting payment' : announcement}
    </span>
    {payable && seconds !== undefined && <div className="hold-clock">
      <strong role="timer" aria-live="off"><Clock3 aria-hidden />
        {String(Math.floor(seconds / 60)).padStart(2, '0')}:{String(seconds % 60).padStart(2, '0')} left</strong>
      <span>Ends at {when(booking.expiresAt, booking.timezone, {
        hour: 'numeric', minute: '2-digit', second: '2-digit', timeZoneName: 'short',
      })}</span>
    </div>}
    <Receipt booking={booking} />
    {error && <ReadIssue {...snapshot} />}
    {pending ? <>
      <p className="wallet-info">We’re checking your simulated payment. You can leave this page and return through My bookings.
        {Date.parse(booking.serverNow) >= Date.parse(booking.expiresAt) && ' The hold has expired. A late payment will be refunded.'}</p>
      <button className="primary-action" onClick={refresh} disabled={loading || !navigator.onLine}>
        <RefreshCw aria-hidden /> Check payment status</button>
      <Link className="nav-link" to={detail}>View payment details</Link>
    </> : booking.refundStatus ? <>
      <p className="wallet-info">Your seats were released. A simulated refund is in progress.</p>
      <Link className="primary-action" to={detail}>View refund details</Link>
    </> : payable ? <>
      <Policy booking={booking} />
      {failed && <p role="alert">The simulated payment failed. Try again before the hold ends.</p>}
      {uncertain && !failed && !error && <p role="alert">{loading ? 'Checking the payment status…'
        : 'No payment recorded yet. Retrying uses the same request.'}</p>}
      <button className="primary-action" disabled={blocked} onClick={submit}>
        <ShieldCheck aria-hidden />{submitting ? 'Submitting…' : (failed || uncertain ? 'Retry payment · ' : 'Simulate payment · ') + price(booking.totalPaise)}
      </button>
      <p className="wallet-note">Demo only. No card required. No money moves.</p>
    </> : <>
      <p>This order can no longer be paid. Check your bookings before choosing seats again.</p>
      <Link className="primary-action" to={seatPath(booking.showId)}>Choose seats again</Link>
      <Link className="nav-link" to="/bookings">My bookings</Link>
    </>}
  </div>
}
