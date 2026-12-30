import { useState, type FormEvent } from 'react'
import { CalendarDays, CircleAlert, MapPin, RefreshCw, ScanLine, UsersRound } from 'lucide-react'
import { Link, Navigate, useParams } from 'react-router'
import { authLink } from '../account/destination'
import { validId } from '../reservation/api'
import { useSnapshot } from '../reservation/snapshot'
import { price, read, when } from './api'
import { Back } from './Workspace'
import './analytics.css'

type Report = {
  showId: string, title: string, venueName: string, timezone: string, startsAt: string, showStatus: string,
  asOf: string, from: string | null, to: string | null, currency: 'INR',
  capacity: number, bookedSeats: number, heldSeats: number, usedTickets: number, bookedPaise: number,
  grossPaise: number, refundedPaise: number, netPaise: number, pendingRefundPaise: number, pendingRefundCount: number,
}

async function loadReport(path: string) {
  const data = await read<Report>(path)
  const url = new URL(path, location.origin)
  const totals = [data.capacity, data.bookedSeats, data.heldSeats, data.usedTickets, data.bookedPaise,
    data.grossPaise, data.refundedPaise, data.pendingRefundPaise, data.pendingRefundCount]
  if (url.pathname !== '/organizer/shows/' + data.showId + '/analytics' || data.currency !== 'INR'
    || data.from !== url.searchParams.get('from') || data.to !== url.searchParams.get('to')
    || ![data.title, data.venueName, data.timezone, data.showStatus].every(s => typeof s === 'string' && s)
    || ![data.asOf, data.startsAt].every(s => Number.isFinite(Date.parse(s)))
    || !totals.every(n => Number.isSafeInteger(n) && n >= 0) || data.usedTickets > data.bookedSeats
    || data.bookedSeats + data.heldSeats > data.capacity || data.netPaise !== data.grossPaise - data.refundedPaise) {
    throw new Error('Incomplete show report')
  }
  new Intl.DateTimeFormat('en-IN', { timeZone: data.timezone })
  return data
}

export function Analytics() {
  const { id = '' } = useParams()
  return validId(id) ? <ShowReport path={'/organizer/shows/' + id + '/analytics'} /> : <Missing />
}

function Missing() {
  return <><Back to="/organizer">All events</Back><p className="staff-problem" role="alert">Show unavailable</p></>
}

function ShowReport({ path }: { path: string }) {
  const [range, setRange] = useState('')
  const { data, error, refresh, loading, slow } = useSnapshot(path + range, loadReport)
  const [issue, setIssue] = useState('')

  if (error === 'SIGN_IN_REQUIRED') return <Navigate replace to={authLink('login', path)} />
  if (['SHOW_NOT_FOUND', 'WORKSPACE_FORBIDDEN', 'ACCOUNT_INACTIVE'].includes(error)) return <Missing />

  function apply(next: string) {
    setIssue('')
    if (range === next) refresh()
    else setRange(next)
  }

  function filter(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const from = String(form.get('from'))
    const to = String(form.get('to'))
    if (!from || !to) return setIssue('Choose both dates or select All time.')
    if (from > to) return setIssue('The end date must be on or after the start date.')
    apply('?' + new URLSearchParams({ from, to }))
  }

  return <>
    <title>Show analytics · ReserveX</title>
    <Back to="/organizer">All events</Back>
    <div className="report">
      <header>
        <div className="section-heading">
          <span className="eyebrow">Show analytics</span>
          <button type="button" className="ghost" onClick={refresh} disabled={loading}>
            <RefreshCw aria-hidden /> Refresh
          </button>
        </div>
        {data && <>
          <h1>{data.title}</h1>
          <div className="report-meta">
            <span><CalendarDays aria-hidden />{when(data.startsAt, data.timezone)}</span>
            <span><MapPin aria-hidden />{data.venueName}</span>
            <span className="state">{data.showStatus.toLowerCase()}</span>
            <Link className="nav-link" to={'/organizer/shows/' + data.showId + '/attendees'}><UsersRound aria-hidden /> Attendees</Link>
            {data.showStatus === 'PUBLISHED' &&
              <Link className="nav-link" to={'/organizer/shows/' + data.showId + '/scan'}><ScanLine aria-hidden /> Check in</Link>}
          </div>
        </>}
      </header>

      {data && <p className="report-stamp">Last refreshed <time dateTime={data.asOf}>{when(data.asOf, data.timezone,
        { dateStyle: 'medium', timeStyle: 'medium' })}</time> · {data.timezone}</p>}

      <form className="panel report-filter" onSubmit={filter} noValidate>
        <div>
          <h2>Payment dates</h2>
          <p>Includes both days in venue time.</p>
        </div>
        <label>From<input type="date" name="from" required /></label>
        <label>To<input type="date" name="to" required /></label>
        <button className="action" disabled={loading}>Apply dates</button>
        <button className="ghost" type="reset" disabled={loading} onClick={() => apply('')}>All time</button>
        {issue && <p className="warning" role="alert">{issue}</p>}
      </form>

      {loading ? <p role="status">{slow ? 'Waking up the demo server…' : 'Updating report…'}</p>
        : error ? <div role="alert" className="staff-problem">
          <CircleAlert aria-hidden />
          <div>
            <p>Data unavailable. {error === 'OFFLINE' ? 'You’re offline. Reconnect to refresh.'
              : error === 'INVALID_RANGE' ? 'Check the dates and apply them again.' : 'Check your connection and try again.'}</p>
            <button type="button" className="nav-link" onClick={refresh}>Try again</button>
          </div>
        </div> : data && <div className="report-panels">
          <Inventory report={data} />
          <Revenue report={data} />
        </div>}
    </div>
  </>
}

function Inventory({ report: r }: { report: Report }) {
  const percent = r.capacity ? 100 * r.bookedSeats / r.capacity : 0
  const occupancy = r.capacity ? percent.toLocaleString('en-IN', { maximumFractionDigits: 1 }) + '%' : 'N/A'
  return <section className="panel">
    <h2>Current occupancy</h2>
    <p>Snapshot of unblocked seats</p>
    <div className="report-occupancy">
      <div className="report-ring" aria-hidden style={{ background: `conic-gradient(var(--accent) ${percent}%, var(--tint) 0)` }}>
        <b>{occupancy}</b>
      </div>
      <table aria-label="Current seat counts">
        <tbody>
          <tr><th scope="row">Capacity</th><td>{r.capacity}</td></tr>
          <tr><th scope="row">Booked seats</th><td>{r.bookedSeats}</td></tr>
          <tr><th scope="row">On hold</th><td>{r.heldSeats}</td></tr>
          <tr><th scope="row">Checked in</th><td>{r.usedTickets}</td></tr>
          <tr className="sr-only"><th scope="row">Occupancy</th><td>{occupancy}</td></tr>
        </tbody>
      </table>
    </div>
    <div className="report-total"><span>Booked value</span><strong>{price(r.bookedPaise)}</strong></div>
    <p>Booked seats include check-ins and exclude holds.</p>
  </section>
}

function Revenue({ report: r }: { report: Report }) {
  return <section className="panel">
    <h2>Payments and refunds</h2>
    <p>{r.from ? r.from + ' – ' + r.to : 'All time'} · Simulated INR</p>
    <table aria-label="Settled amounts">
      <tbody>
        <tr><th scope="row">Gross captured</th><td>{price(r.grossPaise)}</td></tr>
        <tr><th scope="row">Completed refunds</th><td>{price(r.refundedPaise)}</td></tr>
      </tbody>
    </table>
    <div className="report-total">
      <span>Net collected</span>
      <strong>{r.netPaise < 0 ? '−' : ''}{price(Math.abs(r.netPaise))}</strong>
    </div>
    {!r.grossPaise && !r.refundedPaise && <p>No payments or refunds in this period.</p>}
    <div className="report-pending">
      <span>Pending refunds now ({r.pendingRefundCount})</span>
      <b>{price(r.pendingRefundPaise)}</b>
    </div>
  </section>
}
