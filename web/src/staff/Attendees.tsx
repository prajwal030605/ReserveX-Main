import { ChartColumn, Download, ScanLine } from 'lucide-react'
import { Link, useParams } from 'react-router'
import { request } from '../account/api'
import { validId } from '../reservation/api'
import { when } from './api'
import { Badge, Records } from './Records'
import { Back, Resource, useCommand } from './Workspace'

type Entry = { title: string, startsAt: string, timezone: string, status: string, venueName: string }
type Attendee = { id: string, ticketRef: string, seatLabel: string, status: 'VALID' | 'USED' }

export function Attendees() {
  const { id = '' } = useParams()
  const show = '/organizer/shows/' + id
  return <>
    <Back to="/organizer">All events</Back>
    {validId(id) ? <Resource<Entry> path={show + '/entry'}>{entry =>
      <Records<Attendee> title="Attendees" path={show + '/attendees'}
        description={<>
          <h2>{entry.title}</h2>
          <p>{entry.venueName} · {when(entry.startsAt, entry.timezone)} · {entry.timezone}</p>
          <div className="tools">
            <Badge status={entry.status} />
            <Link className="nav-link" to={show + '/analytics'}><ChartColumn aria-hidden /> Analytics</Link>
            {entry.status === 'PUBLISHED' &&
              <Link className="nav-link" to={show + '/scan'}><ScanLine aria-hidden /> Check in</Link>}
          </div>
        </>}
        empty="Only active tickets appear here. Try a different reference or entry status."
        exportAction={query => <ExportCsv path={show + '/attendees'} query={query} />}
        row={item => <>
          <strong>{item.seatLabel}</strong>
          <code className="attendee-ref">{item.ticketRef}</code>
          <span className={'state ' + item.status}>{item.status === 'USED' ? 'Checked in' : 'Awaiting entry'}</span>
        </>}>
        <label>Ticket reference<input type="search" name="reference" placeholder="T-…" maxLength={38} /></label>
        <label>Entry status<select name="status">
          <option value="">All attendees</option>
          <option value="VALID">Awaiting entry</option>
          <option value="USED">Checked in</option>
        </select></label>
      </Records>}
    </Resource> : <p role="alert">Show unavailable</p>}
  </>
}

function ExportCsv({ path, query }: { path: string, query: string }) {
  const { busy, run, error } = useCommand()
  function download() {
    run(async () => {
      const params = new URLSearchParams(query)
      params.set('format', 'csv')
      const response = await request(path + '?' + params)
      if (!response.headers.get('content-type')?.startsWith('text/csv')) throw new Error('Unexpected format')
      const url = URL.createObjectURL(await response.blob())
      const anchor = document.createElement('a')
      anchor.href = url
      anchor.download = 'attendees.csv'
      anchor.click()
      setTimeout(() => URL.revokeObjectURL(url), 1000)
    })
  }
  return <div className="section-heading">
    <p>Export all matching ticket references, seats and entry states.</p>
    <button type="button" className="ghost" disabled={busy} onClick={download}><Download aria-hidden /> Export CSV</button>
    {error}
  </div>
}
