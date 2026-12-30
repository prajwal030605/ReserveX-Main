import { type ReactNode, useCallback, useEffect, useState } from 'react'
import { Link } from 'react-router'
import { RefreshCw } from 'lucide-react'
import { AccountError, request } from '../account/api'
import { portfolio, wakeMessage } from '../portfolio'

type ReadProps<T> = {
  path: string
  validate: (data: T) => boolean
  children: (data: T, refresh: () => void) => ReactNode
}

// A new search gets a new component, so no previous result or selection can flash on screen.
export function CatalogRead<T>(props: ReadProps<T>) {
  return <Read key={props.path} {...props} />
}

function Read<T>({ path, validate, children }: ReadProps<T>) {
  const [result, setResult] = useState<{ data: T } | { error: string }>()
  const [slow, setSlow] = useState(false)
  const [attempt, setAttempt] = useState(0)
  // Changing a selected radio button must not restart a server deadline.
  const refresh = useCallback(() => {
    setResult(undefined)
    setSlow(false)
    setAttempt(n => n + 1)
  }, [])

  useEffect(() => {
    const controller = new AbortController()
    const slowTimer = setTimeout(() => setSlow(true), 1500)
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(12_000)])
    async function load() {
      try {
        const response = await request(path, { signal })
        const data: T = await response.json()
        if (!validate(data)) throw new Error('Invalid catalog')
        if (!controller.signal.aborted) setResult({ data })
      } catch (error) {
        if (!controller.signal.aborted) setResult({ error: error instanceof AccountError ? error.code : 'UNAVAILABLE' })
      } finally {
        clearTimeout(slowTimer)
      }
    }
    void load()
    const revisit = () => { if (document.visibilityState === 'visible') refresh() }
    document.addEventListener('visibilitychange', revisit)
    return () => {
      controller.abort()
      clearTimeout(slowTimer)
      document.removeEventListener('visibilitychange', revisit)
    }
  }, [path, attempt, validate, refresh])

  if (!result) return <div className="guide-loading" role="status">
    <div aria-hidden="true" />{slow ? 'Waking up the demo server…' : 'Loading events…'}
  </div>
  if ('data' in result) return children(result.data, refresh)
  const single = path.startsWith('/events/')
  const invalid = result.error.startsWith('INVALID_')
  const missing = single && (invalid || result.error === 'EVENT_NOT_FOUND')
  return <section className="guide-message">
    <h1>{missing ? 'Event unavailable' : invalid ? 'Check your search' : 'Can’t load events'}</h1>
    <p role="alert">{missing ? 'This listing has no public upcoming shows. Try another event.'
      : invalid ? 'Check your filters or clear them to start again.'
      : portfolio ? wakeMessage : 'Event information is unavailable. Please try again.'}</p>
    {invalid && !single && <Link className="nav-link" to="/events">Clear filters</Link>}
    {!missing && !invalid && <button className="guide-button" onClick={refresh}><RefreshCw aria-hidden /> Try again</button>}
  </section>
}
