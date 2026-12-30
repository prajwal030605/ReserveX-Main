import { useState } from 'react'
import { Check, RefreshCw } from 'lucide-react'
import { Link } from 'react-router'
import { refreshToken, request } from './api'
import { when } from '../catalog'
import { useSnapshot } from '../reservation/snapshot'

type Notice = { id: string, orderId: string | null, message: string, createdAt: string, readAt: string | null }

async function inbox(cursor: string): Promise<{ items: Notice[], nextCursor: string | null }> {
  const params = new URLSearchParams({ limit: '5' })
  if (cursor) params.set('cursor', cursor)
  return (await request('/notifications?' + params)).json()
}

export function Notifications() {
  const [cursor, setCursor] = useState('')
  const [busy, setBusy] = useState(false)
  const [issue, setIssue] = useState('')
  const { data, error, loading, refresh } = useSnapshot(cursor, inbox)

  async function markRead(id: string) {
    setBusy(true)
    setIssue('')
    try {
      await request('/notifications/' + id, {
        method: 'PATCH', body: '{}', headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': await refreshToken() },
      })
      refresh()
    } catch {
      setIssue('Couldn’t mark this as read. Refresh notifications and try again.')
    } finally {
      setBusy(false)
    }
  }

  return <section className="mt-5 border-t border-line pt-4">
    <div className="flex items-center justify-between gap-2">
      <h2 className="text-xl font-bold">Notifications</h2>
      <button className="nav-link min-w-11" disabled={loading || busy} aria-label="Refresh notifications"
        onClick={() => { setIssue(''); setCursor(''); refresh() }}><RefreshCw size={18} aria-hidden /></button>
    </div>
    {issue && <p role="alert" className="text-error">{issue}</p>}
    {loading ? <p className="text-secondary">Checking notifications…</p>
      : error ? <p role="alert" className="text-error">Notifications unavailable. Try refreshing.</p>
        : data && <>
          {!data.items.length ? <p className="text-secondary">No notifications yet.</p> :
            <ul className="divide-y divide-line">{data.items.map(note => <li key={note.id} className="py-3">
              <div className="mb-1 flex flex-wrap justify-between gap-2 text-sm text-secondary">
                <time dateTime={note.createdAt}>{when(note.createdAt, 'Asia/Kolkata')} IST</time>
                <b className={note.readAt ? '' : 'text-primary'}>{note.readAt ? 'Read' : 'New'}</b>
              </div>
              <p className="wrap-anywhere">{note.message}</p>
              <div className="flex flex-wrap gap-x-4">
                {note.orderId && <Link className="nav-link" to={'/bookings/' + note.orderId}>View booking</Link>}
                {!note.readAt && <button className="nav-link" disabled={busy} onClick={() => markRead(note.id)}>
                  <Check size={16} aria-hidden /> Mark as read
                </button>}
              </div>
            </li>)}</ul>}
          {cursor && <button className="nav-link mr-5" onClick={() => setCursor('')}>Latest</button>}
          {data.nextCursor && <button className="nav-link" onClick={() => setCursor(data.nextCursor!)}>Older notifications</button>}
        </>}
  </section>
}
