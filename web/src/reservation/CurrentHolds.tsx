import { Link } from 'react-router'
import { useEffect, useState } from 'react'
import { price } from '../catalog'
import { activeHolds } from './api'
import { useSnapshot } from './snapshot'

// A buyer can return here even if their group took the last available seats.
export function CurrentHolds() {
  const [cursor, setCursor] = useState('')
  const { data, error, loading, refresh } = useSnapshot(cursor, activeHolds)
  useEffect(() => {
    if (!data?.items.length || error) return
    const firstExpiry = Math.min(...data.items.map(h => Date.parse(h.expiresAt) - Date.parse(h.serverNow)))
    const timer = setTimeout(refresh, Math.max(firstExpiry, 0) + 100)
    return () => clearTimeout(timer)
  }, [data, error, refresh])
  if (loading) return <p>Checking active holds…</p>
  if (error) return <button className="nav-link" onClick={refresh}>Retry active holds</button>
  if (!data || !cursor && !data.items.length) return null
  return <section className="my-4 border-y border-line py-4">
    <h2 className="text-xl font-bold">Active holds</h2>
    {data.items.map(h => <div key={h.orderId}>
      <Link className="nav-link" to={'/checkout/' + h.orderId + (h.paymentPending ? '/pay' : '')}>
        {h.paymentPending ? 'Check payment status' : 'Resume hold'} · {h.seatLabels.join(', ')} · {price(h.totalPaise)}
      </Link>
    </div>)}
    {cursor && <button className="nav-link mr-4" onClick={() => setCursor('')}>First page</button>}
    {data.nextCursor && <button className="nav-link" onClick={() => setCursor(data.nextCursor!)}>More holds</button>}
  </section>
}
