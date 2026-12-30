import { useEffect, useRef, useState } from 'react'
import { Link, Navigate, useParams } from 'react-router'
import { CheckCircle2, Clock3 } from 'lucide-react'
import { authLink } from '../account/destination'
import { receipt as bookingReceipt } from '../booking/api'
import { price, when } from '../catalog'
import { localTime } from '../discovery/catalog'
import { code, inventory, readHold, release, seatPath, validId, type Hold } from './api'
import { Details, Lines, Stale, Unavailable, Waiting } from './Summary'
import { useSnapshot } from './snapshot'

export function Checkout() {
  const { id = '' } = useParams()
  return <main className="guide-wrap guide reservation">
    <title>Checkout · ReserveX</title>
    {validId(id) ? <Receipt key={id} id={id} /> : <Unavailable title="Hold unavailable" />}
  </main>
}

type Reading = { started: number, hold: Pick<Hold, 'expiresAt' | 'serverNow' | 'status'> }

// Only elapsed time comes from the device. The database fixes the start and end of the remaining interval.
function remaining({ hold, started }: Reading) {
  const ms = Date.parse(hold.expiresAt) - Date.parse(hold.serverNow) - (performance.now() - started)
  return Math.max(0, Math.ceil(ms / 1000))
}

export function useDeadline(data?: Reading) {
  const [seconds, setSeconds] = useState<number>()
  const [announcement, setAnnouncement] = useState('')
  const announced = useRef(new Set<number>())
  useEffect(() => {
    if (!data || data.hold.status !== 'HELD') return
    function update(reading: Reading) {
      const left = remaining(reading)
      setSeconds(left)
      if (!left) return
      const mark = left <= 15 ? 15 : left <= 60 ? 60 : undefined
      if (mark && !announced.current.has(mark)) {
        announced.current.add(mark)
        setAnnouncement(left + ' seconds left on your hold.')
      }
    }
    update(data)
    const timer = setInterval(() => {
      update(data)
      if (remaining(data) === 0) clearInterval(timer)
    }, 250)
    return () => clearInterval(timer)
  }, [data])
  return { seconds, announcement }
}

async function checkout(id: string) {
  try {
    return await readHold(id)
  } catch (failure) {
    if (code(failure) !== 'HOLD_EXPIRED') throw failure
    // A 410 ends seat ownership. The payment may still be pending or due a refund.
    const { hold } = await bookingReceipt(id)
    if (hold.paymentStatus === 'PENDING' || hold.refundStatus) return { reviewPayment: true }
    throw failure
  }
}

function Receipt({ id }: { id: string }) {
  const snapshot = useSnapshot(id, checkout)
  const { error, loading, slow, refresh } = snapshot
  const data = snapshot.data && 'hold' in snapshot.data ? snapshot.data : undefined
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState('')
  const [closed, setClosed] = useState('')
  const { seconds, announcement } = useDeadline(closed || error === 'HOLD_EXPIRED' ? undefined : data)
  const hold = data?.hold
  useEffect(() => { window.scrollTo(0, 0) }, [])

  async function giveUp() {
    if (busy || loading || error) return
    setBusy(true)
    setFailure('')
    try {
      await release(id)
      setClosed('RELEASED')
    } catch (problem) {
      if (code(problem) === 'HOLD_EXPIRED') setClosed('EXPIRED')
      else {
        setFailure('Couldn’t verify release. Check the current hold before trying again.')
        refresh()
      }
    } finally {
      setBusy(false)
    }
  }

  if (error === 'SIGN_IN_REQUIRED') return <Navigate replace to={authLink('login', '/checkout/' + id)} />
  if (['HOLD_NOT_FOUND', 'ACCOUNT_INACTIVE', 'WORKSPACE_FORBIDDEN'].includes(error)) {
    return <Unavailable title="Hold unavailable" />
  }
  const released = closed === 'RELEASED' || hold?.status === 'RELEASED'
  if (hold?.status === 'CONFIRMED') return <Navigate replace to={'/bookings/' + id + '/confirmed'} />
  if (hold?.status === 'CANCELLED') return <Navigate replace to={'/bookings/' + id} />
  if (hold?.paymentPending || (snapshot.data && 'reviewPayment' in snapshot.data)) {
    return <Navigate replace to={'/checkout/' + id + '/pay'} />
  }
  const expired = !released && (error === 'HOLD_EXPIRED' || closed === 'EXPIRED' || seconds === 0)
  if (!hold && !expired) return loading ? <Waiting slow={slow} /> : <Stale error={error} refresh={refresh} />
  if (hold && !released && hold.status !== 'HELD') return <Unavailable title="This order is no longer a hold" />
  const ended = expired || released
  return <div className="checkout">
    <h1>{expired ? 'Hold expired' : released ? 'Seats released' : 'Checkout'}</h1>
    <span role="status" aria-atomic="true" className="sr-only">{expired ? 'Hold expired.' : released ? 'Seats released.' : announcement}</span>
    {ended ? <p>Availability may have changed. Choose seats again to start a new hold.</p>
      : <p className="hold-success"><CheckCircle2 aria-hidden />{error ? 'Last known hold' : 'Seats held for you'}</p>}
    {!ended && error && <Stale error={error} refresh={refresh} />}
    {hold && <Ticket hold={hold} seconds={ended ? undefined : seconds} ended={ended} />}
    {ended ? <Link className="primary-action" to={hold ? seatPath(hold.showId) : '/events'}>Choose seats again</Link> : <>
      <p>Demo checkout · No payment will be taken.</p>
      {failure && <p role="alert">{failure}</p>}
      {!busy && !loading && !error && !!seconds &&
        <Link className="primary-action" to={'/checkout/' + id + '/pay'}>Continue to payment</Link>}
      <button className="guide-outline" onClick={giveUp} disabled={busy || !!error || loading || !seconds}>
        {busy ? 'Releasing…' : 'Release seats'}
      </button>
    </>}
  </div>
}

function Ticket({ hold, seconds, ended }: { hold: Hold, seconds?: number, ended: boolean }) {
  const { data: plan, error, refresh } = useSnapshot(hold.showId, inventory)
  const seats = plan?.seats.filter(s => hold.showSeatIds.includes(s.id)) ?? []
  const detailed = seats.length === hold.showSeatIds.length
    && seats.reduce((sum, s) => sum + s.pricePaise, 0) === hold.totalPaise
  const zone = plan?.timezone ?? 'UTC'
  return <>
    {seconds !== undefined && <div className="hold-clock">
      <strong role="timer" aria-live="off"><Clock3 aria-hidden />
        {String(Math.floor(seconds / 60)).padStart(2, '0')}:{String(seconds % 60).padStart(2, '0')} left
      </strong>
      <span>Ends at <time dateTime={hold.expiresAt}>{when(hold.expiresAt, zone, {
        hour: 'numeric', minute: '2-digit', second: '2-digit', timeZoneName: 'short',
      })}</time></span>
    </div>}
    <section className="ticket seat-summary">
      {plan && <Details plan={plan} />}
      {error && !plan && <button className="nav-link" onClick={refresh}>Retry show details</button>}
      {detailed ? <Lines seats={seats} /> : <strong>Seats · {hold.seatLabels.join(', ')}</strong>}
      <div className="perforation" />
      <div className="total"><span>{ended ? 'Previous total' : 'Total · No fees'}</span><strong>{price(hold.totalPaise)}</strong></div>
    </section>
    {!ended && plan && <p className="seat-help">
      {Date.parse(hold.expiresAt) - (seconds ?? 300) * 1000 > Date.parse(plan.cancelUntil)
        ? 'Full cancellation ended ' : 'Full cancellation until '}
      {localTime(plan, plan.cancelUntil)}
    </p>}
  </>
}
