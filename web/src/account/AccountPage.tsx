import { useEffect, useState } from 'react'
import { ArrowRight, Building2, CircleAlert, CircleCheck, LogOut, ShieldCheck, Ticket } from 'lucide-react'
import { Link, Navigate, useNavigate, useSearchParams } from 'react-router'
import { AccountError, explain, getProfile, logout, type Profile } from './api'
import { authLink, destination } from './destination'
import { CurrentHolds } from '../reservation/CurrentHolds'
import { Notifications } from './Notifications'

const workspaceDetails = {
  CUSTOMER: { name: 'Customer', Icon: Ticket },
  ORGANIZER: { name: 'Organizer', Icon: Building2 },
  ADMIN: { name: 'Admin', Icon: ShieldCheck },
}

export function AccountPage() {
  const [params] = useSearchParams()
  const workspace = params.get('workspace')
  return (
    <main className="@container mx-auto max-w-[720px] px-4 py-8 md:py-16">
      <title>My account · ReserveX</title>
      <section className="ticket rounded-xl border border-line bg-white p-5 @lg:p-10">
        <Account key={workspace} workspace={workspace} />
      </section>
    </main>
  )
}

function Account({ workspace }: { workspace: string | null }) {
  const navigate = useNavigate()
  const [profile, setProfile] = useState<Profile>()
  const [failure, setFailure] = useState<unknown>()
  const [attempt, setAttempt] = useState(0)
  const [busy, setBusy] = useState(false)
  const [logoutError, setLogoutError] = useState('')

  useEffect(() => {
    let current = true
    setFailure(undefined)
    setProfile(undefined)
    getProfile(workspace).then(
      account => { if (current) setProfile(account) },
      error => { if (current) setFailure(error) },
    )
    // A restored tab may have been signed out in another window.
    function refresh() {
      if (document.visibilityState === 'visible') setAttempt(value => value + 1)
    }
    document.addEventListener('visibilitychange', refresh)
    return () => {
      current = false
      document.removeEventListener('visibilitychange', refresh)
    }
  }, [workspace, attempt])

  async function signOut() {
    if (busy) return
    setBusy(true)
    setLogoutError('')
    try {
      await logout()
      navigate('/login', { replace: true, state: { signedOut: true } })
    } catch (error) {
      if (error instanceof AccountError && error.code === 'SIGN_IN_REQUIRED') {
        navigate('/login', { replace: true })
      } else {
        setLogoutError(explain(error))
      }
    } finally {
      setBusy(false)
    }
  }

  if (failure) {
    const code = failure instanceof AccountError ? failure.code : ''
    if (code === 'SIGN_IN_REQUIRED') {
      const next = destination(workspace ? '/account?workspace=' + workspace : '/account')
      return <Navigate replace to={authLink('login', next)} />
    }
    const denied = code === 'WORKSPACE_FORBIDDEN'
    const inactive = code === 'ACCOUNT_INACTIVE'
    return (
      <>
        <h1 className="text-2xl font-bold">{denied ? 'Access denied' : inactive ? 'Account inactive' : 'Account unavailable'}</h1>
        <p role="alert" className="notice text-error"><CircleAlert aria-hidden="true" />{explain(failure)}</p>
        {denied || inactive ? (
          <Link className="nav-link mt-4" to={denied ? '/account' : '/login'}>
            {denied ? 'Back to my account' : 'Sign in'} <ArrowRight size={18} aria-hidden="true" />
          </Link>
        ) : (
          <button className="primary-action mt-5" onClick={() => setAttempt(attempt + 1)}>Try again</button>
        )}
      </>
    )
  }

  if (!profile) return <p role="status">Loading your account…</p>
  const active = workspace ?? profile.roles[0]
  return (
    <>
      <h1 className="text-[2rem] leading-tight font-bold tracking-[-0.045em] @lg:text-5xl">My account</h1>
      <div className="flex items-center gap-4 border-b border-line py-6">
        <span className="grid size-14 shrink-0 place-items-center rounded-full bg-primary text-2xl font-bold text-white" aria-hidden="true">
          {Array.from(profile.displayName)[0]?.toUpperCase()}
        </span>
        <div className="min-w-0 wrap-anywhere">
          <p className="text-xl font-semibold">{profile.displayName}</p>
          <p className="text-sm text-secondary @lg:text-base">{profile.email}</p>
        </div>
      </div>
      <h2 className="mt-6 text-xl font-bold">Workspaces</h2>
      <ul className="my-4 grid gap-3">
        {profile.roles.map(role => {
          const { name, Icon } = workspaceDetails[role]
          return (
            <li key={role}>
              <Link to={role === 'ORGANIZER' ? '/organizer' : role === 'ADMIN' ? '/admin' : '/account?workspace=CUSTOMER'}
                aria-current={role === 'CUSTOMER' && active === role ? 'page' : undefined}
                className="flex min-h-16 items-center gap-3 rounded-lg border border-line p-3 font-semibold hover:border-primary aria-[current=page]:border-primary aria-[current=page]:bg-tint">
                <Icon aria-hidden="true" className="text-primary" size={22} />
                {name}
                {role === 'CUSTOMER' && role === active ? (
                  <span className="ml-auto flex items-center gap-1 text-sm text-primary">
                    <CircleCheck aria-hidden="true" size={16} /> Active
                  </span>
                ) : <ArrowRight className="ml-auto" aria-hidden="true" size={18} />}
              </Link>
            </li>
          )
        })}
      </ul>
      {profile.roles.includes('CUSTOMER') && <>
        <Link className="nav-link" to="/bookings">My bookings <ArrowRight aria-hidden size={18} /></Link>
        <CurrentHolds />
      </>}
      {logoutError && <p role="alert" className="notice text-error"><CircleAlert aria-hidden="true" />{logoutError}</p>}
      <button type="button" className="nav-link mt-2" onClick={signOut} disabled={busy}>
        <LogOut size={18} aria-hidden="true" />{busy ? 'Signing out…' : 'Sign out'}
      </button>
      <Notifications />
    </>
  )
}
