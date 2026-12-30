import { useEffect, useRef, useState } from 'react'
import { ArrowLeft, Radio, RefreshCw, WifiOff } from 'lucide-react'
import { Link, Navigate, useNavigate, useParams } from 'react-router'
import { AccountError } from '../account/api'
import { authLink } from '../account/destination'
import { price } from '../catalog'
import { code, createHold, seatPath, validId, type Plan, type Seat } from './api'
import { useLiveSeats, type LinkState } from './liveSeats'
import { Details, Lines, Stale, Unavailable, Waiting } from './Summary'
import { SeatPicker } from './SeatPicker'

export function SeatsPage() {
  const { id = '' } = useParams()
  return <main className="guide-wrap guide reservation">
    <title>Choose seats · ReserveX</title>
    {validId(id) ? <Show key={id} id={id} /> : <Unavailable title="Show unavailable" />}
  </main>
}

function Show({ id }: { id: string }) {
  const { data, loading, error, refresh, slow, link } = useLiveSeats(id)
  useEffect(() => { window.scrollTo(0, 0) }, [])
  if (error === 'SHOW_NOT_FOUND') return <Unavailable title="Show unavailable" />
  if (error === 'ACCOUNT_INACTIVE') return <Unavailable title="Account inactive" />
  if (data?.orderId) return <Navigate replace to={'/checkout/' + data.orderId} />
  if (!data?.plan) return loading ? <Waiting slow={slow} /> : <Stale error={error} refresh={refresh} />
  return <Selection key={data.buyer ?? 'guest'} plan={data.plan} buyer={data.buyer}
    denied={data.denied} loading={loading} error={error} refresh={refresh} link={link} />
}

// Only public, unconfirmed seat IDs cross the sign-in screen. Revalidate them on return.
function fromLogin(key: string, plan: Plan) {
  try {
    const ids = sessionStorage.getItem(key)?.split(',')
    return plan.seats.filter(s => ids?.includes(s.id)).slice(0, 6)
  } catch { return [] }
}

type Props = {
  plan: Plan, buyer: string | null, denied: boolean, loading: boolean, error: string, refresh: () => void, link: LinkState,
}

const updates = {
  connecting: 'Connecting…',
  live: 'Live updates',
  reconnecting: 'Reconnecting · Seat information may be out of date.',
  polling: 'Reconnecting · Checking every 5 seconds.',
  periodic: 'Checking every 5 seconds.',
}

function Selection({ plan, buyer, denied, loading, error, refresh, link }: Props) {
  const navigate = useNavigate()
  const path = seatPath(plan.showId)
  const [chosen, setChosen] = useState(() => fromLogin(path, plan))
  const [warning, setWarning] = useState('')
  const [busy, setBusy] = useState(false)
  const retry = useRef<string | null>(null)
  const message = useRef<HTMLDivElement>(null)
  const focusWarning = useRef(false)
  const mounted = useRef(true)
  const [cooldown, setCooldown] = useState(0)
  const now = Date.parse(plan.serverNow)
  const upcoming = Date.parse(plan.salesOpenAt) > now
  const closed = Date.parse(plan.salesCloseAt) <= now
  const empty = !plan.seats.some(s => s.state === 'AVAILABLE')
  const locked = loading || !!error || busy || closed || upcoming
  const total = chosen.reduce((sum, s) => sum + s.pricePaise, 0)

  function saveChoices() {
    try { sessionStorage.setItem(path, chosen.map(s => s.id).join(',')) } catch { /* Continue without storage. */ }
  }

  useEffect(() => {
    if (!cooldown) return
    const timer = setTimeout(() => { setCooldown(0); setWarning('') }, cooldown * 1000)
    return () => clearTimeout(timer)
  }, [cooldown])

  useEffect(() => {
    try { sessionStorage.removeItem(path) } catch { /* Storage is optional. */ }
    return () => { mounted.current = false }
  }, [path])

  useEffect(() => {
    const delay = Date.parse(upcoming ? plan.salesOpenAt : plan.salesCloseAt) - now
    if (delay <= 0) return
    const timer = setTimeout(refresh, Math.min(delay + 100, 2_000_000_000))
    return () => clearTimeout(timer)
  }, [plan, upcoming, now, refresh])

  useEffect(() => {
    if (busy || loading || error) return
    const lost = chosen.filter(s => !plan.seats.some(item => item.id === s.id && item.state === 'AVAILABLE'))
    if (lost.length) {
      // Announce a live change without moving the keyboard away from the map.
      focusWarning.current = false
      retry.current = null
      setChosen(chosen.filter(s => !lost.includes(s)))
      setWarning(lost.map(s => s.label).join(', ') + ' no longer available. Choose another seat.')
    }
  }, [plan, chosen, busy, loading, error])

  useEffect(() => {
    if (warning && !loading && focusWarning.current) {
      message.current?.focus()
      focusWarning.current = false
    }
  }, [warning, loading])

  function toggle(seat: Seat) {
    if (locked) return
    const exists = chosen.some(s => s.id === seat.id)
    if (!exists && chosen.length === 6) {
      focusWarning.current = true
      setWarning('Choose up to 6 seats. Remove one to select another.')
      return
    }
    retry.current = null
    setWarning('')
    setChosen(exists ? chosen.filter(s => s.id !== seat.id) : [...chosen, seat])
  }

  async function hold() {
    if (!buyer || locked || cooldown || !chosen.length) return
    setBusy(true)
    setWarning('')
    retry.current ??= crypto.randomUUID()
    try {
      const result = await createHold(buyer, plan.showId, chosen.map(s => s.id), retry.current)
      // A replay returns the original receipt. Checkout reads the current status and time.
      if (mounted.current) navigate('/checkout/' + result.orderId)
    } catch (failure) {
      if (!mounted.current) return
      focusWarning.current = true
      const reason = code(failure)
      if (reason === 'SEAT_CONFLICT' && failure instanceof AccountError) {
        const lost = chosen.filter(s => failure.conflictingSeatIds.includes(s.id))
        const left = chosen.filter(s => !lost.includes(s))
        const labels = lost.map(s => s.label).join(', ')
        const subject = !lost.length ? 'Some seats were' : labels + (lost.length === 1 ? ' was' : ' were')
        setChosen(left)
        const kept = left.length ? ' Still selected · ' + left.map(s => s.label).join(', ') : ''
        setWarning(subject + ' just taken. Choose another seat. No seats were held.' + kept)
        retry.current = null
      } else if (reason === 'HOLD_EXISTS' || reason === 'SALES_CLOSED') {
        retry.current = null
        setWarning(reason === 'HOLD_EXISTS' ? 'Checking your existing hold…' : 'Sales have closed. Change show.')
      } else if (reason === 'HOLD_LIMIT' || reason === 'RESERVATION_BUSY') {
        setCooldown(failure instanceof AccountError && failure.retryAfter || (reason === 'HOLD_LIMIT' ? 60 : 2))
        setWarning('Please wait before retrying your hold.')
      } else if (['SIGN_IN_REQUIRED', 'ACCOUNT_INACTIVE', 'WORKSPACE_FORBIDDEN', 'ACCOUNT_CHANGED'].includes(reason)) {
        if (reason === 'SIGN_IN_REQUIRED') saveChoices()
        setWarning('Your session changed. Check your account and try again.')
      } else {
        setWarning('Couldn’t confirm the hold. Check availability and retry with the same seats.')
      }
      refresh()
    } finally {
      setBusy(false)
    }
  }

  return <>
    <div className="show-bar">
      <Link className="nav-link" to={'/events/' + plan.eventId + '?show=' + plan.showId}><ArrowLeft aria-hidden /> Change show</Link>
      <Details plan={plan} />
      <span aria-live="polite" className="seat-updates" data-link={link}>
        {!error && <>
          {link === 'live' ? <Radio aria-hidden /> : link === 'periodic' ? <RefreshCw aria-hidden /> : <WifiOff aria-hidden />}
          {updates[link]}
        </>}
      </span>
      <button className="nav-link" onClick={refresh} disabled={busy || loading}><RefreshCw aria-hidden />Refresh</button>
    </div>
    {error && <Stale error={error} refresh={refresh} />}
    {warning && <div ref={message} role="alert" tabIndex={-1} className="seat-warning">{warning}</div>}
    {denied && <p role="alert">Only customers can hold seats. Sign in with a customer account.</p>}
    {(closed || upcoming || empty) && <p className="seat-warning" role="status">
      {closed ? 'Sales closed.' : upcoming ? 'Sales haven’t opened yet.' : 'No seats available.'} Change show or refresh later.
    </p>}
    <div className="seat-layout">
      <section className="picker">
        {!plan.seats.length && <h1>Seating plan unavailable</h1>}
        {plan.seats.length > 0 && <SeatPicker seats={plan.seats} chosen={chosen} locked={locked} toggle={toggle} />}
      </section>
      <aside className="ticket seat-summary" aria-label="Your selection">
        <h2>Your selection</h2>
        <p className="seat-help">{chosen.length ? 'Selected only. No seats held yet.' : 'Pick seats on the map or list.'}</p>
        <Lines seats={chosen} remove={toggle} locked={locked} />
        <div className="perforation" />
        <div className="seat-action">
          <div className="total" aria-live="polite" aria-atomic="true">
            <span>{chosen.length} {chosen.length === 1 ? 'ticket' : 'tickets'}</span><strong>{price(total)}</strong>
          </div>
          {buyer ? <button className="primary-action" onClick={hold} disabled={locked || cooldown > 0 || !chosen.length}>
            {busy ? 'Checking seats…' : cooldown ? 'Please wait…' : !chosen.length ? 'Hold seats'
              : 'Hold ' + chosen.length + (chosen.length === 1 ? ' seat' : ' seats')}
          </button> : <Link to={denied ? '/account' : authLink('login', path)} className="primary-action" onClick={saveChoices}>
            {denied ? 'My account' : 'Sign in to hold seats'}
          </Link>}
        </div>
        <p className="seat-help">Demo only · No payment required</p>
      </aside>
    </div>
  </>
}
