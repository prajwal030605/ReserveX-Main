import { Activity, ArrowRight, UserRound } from 'lucide-react'
import { Link, useLocation, useSearchParams } from 'react-router'
import { authLink, destination } from './account/destination'
import { SearchHeader } from './discovery/Filters'

export function Header() {
  const { pathname } = useLocation()
  const [params] = useSearchParams()
  const next = destination(params.get('next'))
  const login = pathname === '/login'
  const staff = pathname.startsWith('/organizer') || pathname.startsWith('/admin')
  const logo = (
    <span className="flex min-h-11 shrink-0 items-center gap-2 text-xl font-bold tracking-tight @2xl:text-2xl">
      <img src="/ticket.svg" width="32" height="32" alt="" />
      ReserveX
    </span>
  )
  const brand = <Link className="shrink-0" to="/" aria-label="ReserveX home">{logo}</Link>
  if (pathname === '/' || pathname === '/events' || pathname.startsWith('/events/') || pathname.startsWith('/shows/')) {
    return <SearchHeader brand={brand} />
  }
  return (
    <header className="@container border-b border-line">
      <div className={'mx-auto flex min-h-16 flex-wrap items-center justify-between gap-2 px-4 @2xl:min-h-20 @2xl:px-8 '
        + (staff ? 'max-w-[1312px]' : 'max-w-6xl')}>
        {brand}
        {login || pathname === '/register' ? (
          <div className="flex items-center gap-3 text-sm">
            <span className="hidden text-secondary @xl:block">
              {login ? 'New to ReserveX?' : 'Already have an account?'}
            </span>
            <Link className="nav-link" to={authLink(login ? 'register' : 'login', next)}>
              {login ? 'Create account' : 'Sign in'} <ArrowRight size={16} aria-hidden="true" />
            </Link>
          </div>
        ) : pathname === '/account' ? (
          <Link className="nav-link" to="/status"><Activity size={18} aria-hidden="true" /> System status</Link>
        ) : (
          <Link className="nav-link" to="/account"><UserRound size={18} aria-hidden="true" /> My account</Link>
        )}
      </div>
    </header>
  )
}
