import { TicketCheck } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { price } from '../catalog'
import { code } from '../reservation/api'
import { cancelBooking, type Booking } from './api'
import { Policy, schedule } from './Receipt'

const messages: Record<string, string> = {
  CANCELLATION_CLOSED: 'The full cancellation deadline has passed.',
  TICKET_USED: 'Cancellation is unavailable after check-in.',
  NOT_CANCELLABLE: 'This booking is no longer eligible for cancellation.',
  CONFIRM_REQUIRED: 'Review the seats and confirm the full cancellation.',
}

// Other tabs must re-read the server. A message can never change a booking by itself.
export function useBookingUpdates(id: string, refresh: () => void) {
  useEffect(() => {
    if (!('BroadcastChannel' in window)) return
    const channel = new BroadcastChannel('reservex-bookings')
    channel.onmessage = event => { if (event.data === id) refresh() }
    return () => channel.close()
  }, [id, refresh])
}

export function BookingActions({ booking: b, started, loading, refresh }: {
  booking: Booking, started: number, loading: boolean, refresh: () => void,
}) {
  const dialog = useRef<HTMLDialogElement>(null)
  const sending = useRef(false)
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState('')
  const used = b.ticketStatus === 'USED' || b.ticketStatus === 'MIXED'
  const eligible = b.canCancel && b.ticketStatus === 'VALID' && b.showStatus === 'PUBLISHED'
    && Date.parse(b.serverNow) <= Date.parse(b.cancelUntil)

  useEffect(() => {
    if (!eligible || busy || loading) return
    const delay = Date.parse(b.cancelUntil) - Date.parse(b.serverNow) - (performance.now() - started)
    // Recheck after the inclusive cutoff. Only the server decides eligibility.
    const timer = setTimeout(refresh, Math.min(2_147_483_647, Math.max(0, delay) + 100))
    return () => clearTimeout(timer)
  }, [eligible, busy, loading, refresh, b, started])

  async function confirm() {
    if (!eligible || sending.current || loading || !navigator.onLine) return
    sending.current = true
    dialog.current?.close()
    setBusy(true)
    setFailure('')
    try {
      await cancelBooking(b.orderId)
    } catch (problem) {
      setFailure(messages[code(problem)] ?? 'Couldn’t verify cancellation. Review the latest status before trying again.')
    } finally {
      // A reply can be lost after the server commits. Resolve through the owner read.
      refresh()
      if ('BroadcastChannel' in window) {
        const channel = new BroadcastChannel('reservex-bookings')
        channel.postMessage(b.orderId)
        channel.close()
      }
      sending.current = false
      setBusy(false)
    }
  }

  if (busy || loading) return <p role="status">Checking your booking…</p>
  return <>
    <Policy booking={b} />
    {failure ? <p role="alert">{failure}</p>
      : used ? <p className="wallet-info">Cancellation is unavailable after check-in.</p>
      : !eligible && Date.parse(b.serverNow) <= Date.parse(b.cancelUntil)
        ? <p className="wallet-info">This booking is currently ineligible for cancellation.</p> : null}
    {b.ticketStatus !== 'VOID' && <Link className="primary-action" to={'/bookings/' + b.orderId + '/tickets'}>
      <TicketCheck aria-hidden /> View tickets
    </Link>}
    {eligible && <>
      <button className="guide-outline cancel-open" onClick={() => dialog.current?.showModal()}>Cancel booking</button>
      <dialog ref={dialog} className="guide-sheet cancel-sheet" aria-labelledby="cancel-title"
        aria-describedby="cancel-impact cancel-total">
        <h2 id="cancel-title">Cancel this booking?</h2>
        <p id="cancel-impact">All seats will be released and every ticket will become invalid immediately. This cannot be undone.</p>
        <div className="cancel-order">
          <h3>{b.title}</h3>
          <p>{schedule(b)}</p>
          <div className="guide-row"><span>Seats</span><strong>{b.seatLabels.join(', ')}</strong></div>
          <div className="guide-row" id="cancel-total"><span>Full simulated refund</span><strong>{price(b.totalPaise)}</strong></div>
        </div>
        <p>Track the refund separately in My bookings.</p>
        <div className="cancel-choices">
          <button className="guide-outline" onClick={() => dialog.current?.close()}>Keep booking</button>
          <button className="guide-button" onClick={confirm}>Confirm cancellation</button>
        </div>
      </dialog>
    </>}
  </>
}
