import { Info, X } from 'lucide-react'
import { Link } from 'react-router'
import { price } from '../catalog'
import { localTime } from '../discovery/catalog'
import type { Plan, Seat } from './api'

export function Details({ plan }: { plan: Plan }) {
  return <div className="show-info">
    <strong>{plan.title}</strong>
    <span>{localTime(plan)}</span>
    <span>{plan.venueName}, {plan.city}</span>
  </div>
}

export function Lines({ seats, remove, locked }: { seats: Seat[], remove?: (s: Seat) => void, locked?: boolean }) {
  const split = seats.some(a => seats.some(b => a.sectionName === b.sectionName
    && a.rowLabel === b.rowLabel && a.segment !== b.segment))
  return <>
    <ul>{seats.map(s => <li className="seat-cost" key={s.id}>
      <span>{s.sectionName} · {s.label}{s.accessible && ' · Wheelchair'}</span>
      <span>{price(s.pricePaise)}</span>
      {remove && <button aria-label={'Remove ' + s.label} onClick={() => remove(s)} disabled={locked}><X aria-hidden /></button>}
    </li>)}</ul>
    {split && <p className="aisle-note"><Info aria-hidden />These seats are separated by an aisle.</p>}
  </>
}

export function Waiting({ slow }: { slow: boolean }) {
  return <div className="guide-loading" role="status"><div aria-hidden />
    {slow ? 'Waking up the demo server…' : 'Checking availability…'}
  </div>
}

export function Stale({ error, refresh }: { error: string, refresh: () => void }) {
  return <div role="alert" className="seat-warning">
    {error === 'OFFLINE' ? 'You’re offline.' : 'Couldn’t refresh.'} Seat information may be out of date.
    <button className="nav-link" onClick={refresh}>Try again</button>
  </div>
}

export function Unavailable({ title }: { title: string }) {
  return <div className="guide-message"><h1>{title}</h1><Link className="guide-button" to="/events">Browse events</Link></div>
}
