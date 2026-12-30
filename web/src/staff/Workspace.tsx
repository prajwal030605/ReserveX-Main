import { useEffect, useRef, useState, type ReactNode } from 'react'
import { ArrowLeft, ArrowRight, Building2, CalendarDays, CircleAlert, CircleCheck, Clock3,
  FilePenLine, Inbox, RefreshCw, ShieldCheck, Ticket } from 'lucide-react'
import { Link, Navigate, NavLink, Outlet, useLocation, useSearchParams } from 'react-router'
import { AccountError, explain, getProfile, type Profile } from '../account/api'
import { authLink, destination } from '../account/destination'
import { read, type Page, type State } from './api'

function ReturnToLogin() {
  const { pathname, search } = useLocation()
  return <Navigate replace to={authLink('login', destination(pathname + search))} />
}

export function Problem({ error, retry }: { error: unknown, retry?: () => void }) {
  const code = error instanceof AccountError ? error.code : ''
  if (code === 'SIGN_IN_REQUIRED') return <ReturnToLogin />
  const access = code === 'WORKSPACE_FORBIDDEN' || code === 'ACCOUNT_INACTIVE'
  const missing = code === 'EVENT_NOT_FOUND' || code === 'VENUE_NOT_FOUND'
  const stale = code === 'STALE_VERSION' || code === 'EVENT_LOCKED' || code === 'SHOW_LOCKED'
  return (
    <div className="staff-problem" role="alert">
      <CircleAlert size={20} aria-hidden />
      <div>
        {access && <h1>Access denied</h1>}
        <p>{explain(error)}</p>
        {access ? <Link className="nav-link" to="/account">Back to my account</Link>
          : stale ? <button className="nav-link" onClick={() => window.location.reload()} type="button">Reload latest version</button>
          : retry && !missing ? <button type="button" className="nav-link" onClick={retry}>Try again</button> : null}
      </div>
    </div>
  )
}

export function Workspace({ role }: { role: 'ADMIN' | 'ORGANIZER' }) {
  const [user, setUser] = useState<Profile>()
  const [error, setError] = useState<unknown>()
  const [attempt, setAttempt] = useState(0)
  const location = useLocation()
  const admin = role === 'ADMIN'
  useEffect(() => {
    let active = true
    setUser(undefined)
    setError(undefined)
    function check() {
      if (document.hidden) return
      getProfile(role).then(
        account => { if (active) { setUser(account); setError(undefined) } },
        failure => { if (active) { setError(failure); setUser(undefined) } },
      )
    }
    check()
    document.addEventListener('visibilitychange', check)
    return () => {
      active = false
      document.removeEventListener('visibilitychange', check)
    }
  }, [role, attempt])

  useEffect(() => { window.scrollTo(0, 0) }, [location.key])
  if (error) return <main className="staff narrow"><Problem error={error} retry={() => setAttempt(attempt + 1)} /></main>
  if (!user || !user.roles.includes(role)) return <main className="staff narrow" role="status">Opening workspace…</main>
  return (
    <div className="staff desk">
      <aside className="rail">
        <div className="identity">
          {admin ? <ShieldCheck aria-hidden /> : <Building2 aria-hidden />}
          <div><b>{admin ? 'Admin' : 'Organizer'}</b><span>{user.displayName}</span></div>
        </div>
        <nav aria-label="Workspace">
          {admin ? <NavLink to="/admin/events"><Inbox aria-hidden /> Review queue</NavLink> : <>
            <NavLink to="/organizer" end className={location.pathname.includes('/events/') ? 'active' : undefined}>
              <CalendarDays aria-hidden />Events
            </NavLink>
            <NavLink to="/organizer/venues"><Ticket aria-hidden />Venues</NavLink>
          </>}
        </nav>
      </aside>
      <main key={user.id + location.key} className="desk-main"><Outlet /></main>
    </div>
  )
}

// Keep a failed read retryable. Writes are always a separate, explicit action.
export function Resource<T>({ path, children }: { path: string, children: (data: T) => ReactNode }) {
  const [result, setResult] = useState<{ path: string, data: T }>()
  const [failure, setFailure] = useState<unknown>()
  const [attempt, setAttempt] = useState(0)
  useEffect(() => {
    let current = true
    setFailure(undefined)
    read<T>(path).then(
      data => { if (current) setResult({ path, data }) },
      error => { if (current) setFailure(error) },
    )
    return () => { current = false }
  }, [path, attempt])
  if (failure) return <Problem error={failure} retry={() => setAttempt(attempt + 1)} />
  if (!result || result.path !== path) return <p className="loading" role="status">Loading…</p>
  return children(result.data)
}

export function Paged<T>({ path, children }: { path: string, children: (items: T[]) => ReactNode }) {
  const [params, setParams] = useSearchParams()
  const cursor = params.get('cursor')
  return (
    <Resource<Page<T>> path={path + (cursor ? '?cursor=' + encodeURIComponent(cursor) : '')}>
      {({ items, nextCursor }) => <>
        {children(items)}
        {(cursor || nextCursor) && <div className="tools">
          {cursor && <button className="nav-link" onClick={() => setParams({})}>First page</button>}
          {nextCursor && <button className="nav-link" onClick={() => setParams({ cursor: nextCursor })}>Next page <ArrowRight /></button>}
        </div>}
      </>}
    </Resource>
  )
}

export function useCommand() {
  const running = useRef(false)
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState<unknown>()
  async function run(action: () => Promise<void>) {
    if (running.current) return
    running.current = true
    setBusy(true)
    setFailure(undefined)
    try {
      await action()
    } catch (error) {
      setFailure(error)
    } finally {
      running.current = false
      setBusy(false)
    }
  }
  return { busy, run, error: failure ? <Problem error={failure} /> : null }
}

export function Title({ title, children }: { title: string, children?: ReactNode }) {
  return <div className="desk-heading">
    <title>{title + ' · ReserveX'}</title><h1>{title}</h1>{children}
  </div>
}

export function Back({ to, children }: { to: string, children: ReactNode }) {
  return <Link to={to} className="nav-link back"><ArrowLeft aria-hidden />{children}</Link>
}

export function Refresh() {
  const location = useLocation()
  return <Link className="ghost" replace to={location.pathname + location.search}><RefreshCw aria-hidden /> Refresh</Link>
}

export function Status({ value }: { value: State }) {
  const names = { DRAFT: 'Draft', REVIEW: 'In review', APPROVED: 'Approved', REJECTED: 'Changes requested', ARCHIVED: 'Archived' }
  const Icon = { DRAFT: FilePenLine, REVIEW: Clock3, APPROVED: CircleCheck, REJECTED: CircleAlert, ARCHIVED: Inbox }[value]
  return <span className={'state ' + value}><Icon aria-hidden /> {names[value]}</span>
}

export function Empty({ title, children }: { title: string, children: ReactNode }) {
  return <section className="panel empty"><Inbox aria-hidden /><h2>{title}</h2><p>{children}</p></section>
}
