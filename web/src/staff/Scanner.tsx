import { ArrowLeft, Camera, CheckCircle2, CircleAlert, ScanLine } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { Link, useParams } from 'react-router'
import { AccountError, refreshToken, request } from '../account/api'
import { when } from '../catalog'
import { validId } from '../reservation/api'
import { Resource } from './Workspace'
import './scanner.css'

type Entry = {
  showId: string, title: string, venueName: string, timezone: string,
  startsAt: string, opensAt: string, endsAt: string, status: string, serverNow: string,
}
type Attempt = { key: string, credential: string, ticketRef?: string }
type Result = { admitted: boolean, title: string, message: string }
const credentialPattern = /^[A-Za-z0-9_-]{43}$/

export function Scanner() {
  const { id = '' } = useParams()
  if (!validId(id)) return <Link className="nav-link" to="/organizer">Choose a show</Link>
  return <Resource<Entry> path={'/organizer/shows/' + id + '/entry'}>
    {entry => <Door entry={entry} />}
  </Resource>
}

const refusals: Record<string, string> = {
  ALREADY_USED: 'Already used', WRONG_SHOW: 'Wrong show', INVALID_TICKET: 'Invalid ticket',
  TICKET_INACTIVE: 'Ticket inactive', ENTRY_CLOSED: 'Check-in closed', SHOW_NOT_FOUND: 'Show unavailable',
  ENTRY_LIMIT: 'Scan limit reached', KEY_REUSED: 'Start a new scan', INVALID_INPUT: 'Check the code and reference',
  SIGN_IN_REQUIRED: 'Sign in again', WORKSPACE_FORBIDDEN: 'Access denied', ACCOUNT_INACTIVE: 'Access denied',
  INVALID_CSRF: 'Session changed',
}

function Door({ entry }: { entry: Entry }) {
  const [camera, setCamera] = useState(false)
  const [hint, setHint] = useState('')
  const [online, setOnline] = useState(navigator.onLine)
  const [result, setResult] = useState<Result>()
  const [busy, setBusy] = useState(false)
  const manual = useRef<HTMLInputElement>(null)
  const reference = useRef<HTMLInputElement>(null)
  const outcome = useRef<HTMLDivElement>(null)
  const pending = useRef<Attempt | null>(null)
  const running = useRef(false)

  useEffect(() => {
    function change() {
      setOnline(navigator.onLine)
      if (document.hidden || !navigator.onLine) setCamera(false)
    }
    window.addEventListener('online', change)
    window.addEventListener('offline', change)
    document.addEventListener('visibilitychange', change)
    return () => {
      window.removeEventListener('online', change)
      window.removeEventListener('offline', change)
      document.removeEventListener('visibilitychange', change)
    }
  }, [])

  useEffect(() => {
    if (result) outcome.current?.focus()
    else if (hint) manual.current?.focus()
  }, [result, hint])

  async function check(attempt: Attempt) {
    if (running.current || !navigator.onLine) return
    running.current = true
    pending.current = attempt
    setCamera(false)
    setBusy(true)
    setHint('')
    setResult(undefined)
    if (manual.current) manual.current.value = ''
    if (reference.current) reference.current.value = ''
    try {
      const { key, ...body } = attempt
      const response = await request('/organizer/shows/' + entry.showId + '/check-ins', {
        method: 'POST', body: JSON.stringify(body),
        headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': await refreshToken(), 'Idempotency-Key': key },
      })
      const data = await response.json()
      if (data.status !== 'ADMITTED' || !data.seatLabel || typeof data.replayed !== 'boolean') throw new Error()
      const time = when(data.usedAt, entry.timezone, { timeStyle: 'medium' })
      setResult({ admitted: !data.replayed, title: data.replayed ? 'Previous entry' : 'Admitted',
        message: 'Seat ' + data.seatLabel + ' · ' + time + (data.replayed ? ' · Same scan. Do not admit again.' : ' · Admit one person.') })
      pending.current = null
    } catch (failure) {
      if (failure instanceof AccountError && refusals[failure.code]) {
        pending.current = null
        setResult({ admitted: false, title: refusals[failure.code], message: failure.message })
      } else {
        setResult({ admitted: false, title: 'Entry unverified', message: 'Do not admit. Reconnect and check this same scan.' })
      }
    } finally {
      running.current = false
      setBusy(false)
    }
  }

  function scan(credential: string, ticketRef?: string) {
    if (!credentialPattern.test(credential)) {
      setCamera(false)
      setHint('Use the 43-character manual code printed with the QR.')
      manual.current?.focus()
      return
    }
    void check({ key: crypto.randomUUID(), credential, ticketRef })
  }

  return <div className="door">
    <title>Check in · ReserveX</title>
    <Link className="nav-link" to="/organizer"><ArrowLeft aria-hidden /> Events</Link>
    <h1>Ticket check-in</h1>
    <div className="panel door-session">
      <h2>{entry.title}</h2><p>{when(entry.startsAt, entry.timezone)} · {entry.venueName}</p>
      <p>Entry from {when(entry.opensAt, entry.timezone)} to {when(entry.endsAt, entry.timezone)} · {entry.timezone}</p>
    </div>
    {!online && <p role="alert">Offline. Reconnect before checking a ticket.</p>}
    {busy && <p role="status">Checking this ticket…</p>}
    {result ? <div ref={outcome} tabIndex={-1} className={'panel door-result' + (result.admitted ? ' admitted' : '')}>
      <div role="status">
        {result.admitted ? <CheckCircle2 aria-hidden /> : <CircleAlert aria-hidden />}
        <h2>{result.title}</h2><p>{result.message}</p>
      </div>
      {pending.current && <button disabled={!online} className="action" onClick={() => {
        if (pending.current) void check(pending.current)
      }}>Check same scan</button>}
      <button className="ghost" onClick={() => {
        pending.current = null
        setResult(undefined)
        setHint('')
        requestAnimationFrame(() => manual.current?.focus())
      }}>Next ticket</button>
    </div> : !busy && <section className="panel door-form">
      {camera ? <>
        <Viewfinder onCode={scan} onFailure={() => {
          setCamera(false)
          setHint('Camera unavailable. Enter the manual code below.')
        }} />
        <button className="ghost" onClick={() => setCamera(false)}>Stop camera</button>
      </> : <button className="action" disabled={!online} onClick={() => {
        setHint('')
        setCamera(true)
      }}><Camera aria-hidden /> Scan QR with camera</button>}
      <div className="perforation" />
      <form autoComplete="off" onSubmit={event => {
        event.preventDefault()
        scan(manual.current?.value.trim() ?? '', reference.current?.value.trim() || undefined)
      }}>
        <h2>Manual entry</h2>
        <p id="entry-instructions">Use the private code beneath the QR. A reference alone cannot admit.</p>
        {hint && <p role="alert">{hint}</p>}
        <label htmlFor="entry-code">Manual entry code</label>
        <input ref={manual} id="entry-code" required autoComplete="off" autoCapitalize="none" spellCheck={false}
          aria-describedby="entry-instructions" maxLength={64} placeholder="Paste or type the code" />
        <label htmlFor="entry-ticket">Ticket reference (optional)</label>
        <input ref={reference} id="entry-ticket" spellCheck={false} autoCapitalize="none" maxLength={40} placeholder="T-…" />
        <button className="ghost" disabled={!online}><ScanLine aria-hidden /> Check ticket</button>
      </form>
    </section>}
  </div>
}

// Load the decoder only on demand. Frames and the decoded value never leave the device as images.
function Viewfinder({ onCode, onFailure }: { onCode: (code: string) => void, onFailure: () => void }) {
  const video = useRef<HTMLVideoElement>(null)
  useEffect(() => {
    let stream: MediaStream | undefined
    let cancelled = false
    let timer: number | undefined
    const stop = () => stream?.getTracks().forEach(track => track.stop())
    async function start() {
      const player = video.current!
      const canvas = document.createElement('canvas')
      const ctx = canvas.getContext('2d', { willReadFrequently: true })!
      const { default: decode } = await import('jsqr')
      if (cancelled) return
      stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: { ideal: 'environment' } }, audio: false })
      if (cancelled) return stop()
      player.srcObject = stream
      await player.play()
      if (cancelled) return
      const ratio = Math.min(1, 900 / Math.max(player.videoWidth, player.videoHeight))
      canvas.width = Math.round(player.videoWidth * ratio)
      canvas.height = Math.round(player.videoHeight * ratio)
      function frame() {
        if (cancelled) return
        try {
          ctx.drawImage(player, 0, 0, canvas.width, canvas.height)
          const image = ctx.getImageData(0, 0, canvas.width, canvas.height)
          const qr = decode(image.data, image.width, image.height)
          if (qr) return onCode(qr.data)
          timer = window.setTimeout(frame, 140)
        } catch { onFailure() }
      }
      frame()
    }
    start().catch(() => { if (!cancelled) onFailure() })
    return () => {
      cancelled = true
      window.clearTimeout(timer)
      stop()
    }
  }, [onCode, onFailure])
  return <video ref={video} muted playsInline aria-label="Point the camera at a ticket QR code" />
}
