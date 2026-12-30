import { ArrowUpRight, CalendarDays, CircleDollarSign, Inbox, RotateCcw } from 'lucide-react'
import { Link } from 'react-router'
import { when } from '../api'
import { Badge, human, Records, short } from '../Records'
import { Refresh, Resource, Title } from '../Workspace'
import { Decision } from './Decision'

type Summary = { pendingEvents: number, unresolvedPayments: number, failedRefunds: number, activeCancellations: number }
type User = { id: string, displayName: string, status: string, roles: string[], self: boolean }
type Show = {
  id: string, title: string, startsAt: string, status: string,
  remainingOrders: number, pendingRefunds: number, canCancel: boolean,
}
type Activity = {
  id: string, actor: string, action: string, entityType: string, entityId: string, requestId: string,
  createdAt: string, reason: string | null,
}
type HealthReport = {
  asOf: string, database: string, readyJobs: number, runningJobs: number,
  deadJobs: number, staleJobs: number, oldestReadyAt: string | null,
}

export const stamp = (value: string) => when(value, 'Asia/Kolkata') + ' IST'

export function Dashboard() {
  return <>
    <Title title="Operations"><Refresh /></Title>
    <Resource<Summary> path="/admin/dashboard">{report => {
      const cards = [
        ['Pending reviews', report.pendingEvents, 'events', Inbox],
        ['Unresolved payments', report.unresolvedPayments, 'payments', CircleDollarSign],
        ['Refunds to review', report.failedRefunds, 'payments', RotateCcw],
        ['Active cancellations', report.activeCancellations, 'shows', CalendarDays],
      ] as const
      return <div className="ops-board">
        {cards.map(([label, count, route, Icon]) =>
          <Link key={label} className="panel ops-tile" to={'/admin/' + route} state={{ review: route === 'payments' }}>
            <div><Icon aria-hidden /><ArrowUpRight aria-hidden /></div>
            <strong>{count ?? 'Unknown'}</strong>
            <span>{label}</span>
          </Link>)}
      </div>
    }}</Resource>
    <section className="panel ops-guide">
      <h2>Trace a booking</h2>
      <p>Find an order by reference to check the payment, ticket and refund history before taking action.</p>
      <Link className="action" to="/admin/bookings">Find booking <ArrowUpRight aria-hidden /></Link>
    </section>
  </>
}

export function Users() {
  return <Records<User> title="Users" path="/admin/users" empty="Try a different display name."
    row={(user, done) => <div className="ops-row">
      <div>
        <h2>{user.displayName}</h2>
        <p>{user.roles.map(human).join(' · ')} · Account {short(user.id)}</p>
      </div>
      <Badge status={user.status} />
      {user.self ? <b>Your account</b> : user.status === 'ACTIVE'
        ? <Decision label="Suspend" confirmation="Confirm suspension" status="SUSPENDED"
          target={user.displayName + ' · ' + short(user.id)} path={'/admin/users/' + user.id + '/status'}
          impact="This person will lose access on their next private request. Existing orders will stay on record."
          done={done} success="Account suspended." />
        : <Decision label="Reactivate" confirmation="Confirm reactivation" status="ACTIVE"
          target={user.displayName + ' · ' + short(user.id)} path={'/admin/users/' + user.id + '/status'}
          impact="This person can sign in again with their existing roles."
          done={done} success="Account reactivated." />}
    </div>}>
    <label>Display name<input type="search" name="q" maxLength={80} placeholder="Find an account" /></label>
  </Records>
}

export function Shows() {
  return <Records<Show> title="Shows" path="/admin/shows" empty="Try another title."
    description={<p>Cancel only before the first admission. Refresh to check remaining orders and refunds.</p>}
    row={(show, done) => <div className="ops-row">
      <div>
        <h2>{show.title}</h2>
        <p>{stamp(show.startsAt)} · Show {short(show.id)}</p>
        {show.status === 'CANCELLED' && <p>Remaining orders · {show.remainingOrders} &nbsp; Pending refunds · {show.pendingRefunds}</p>}
      </div>
      <Badge status={show.status} />
      {show.canCancel && <Decision label="Cancel show" confirmation="Confirm cancellation"
        target={show.title + ' · ' + stamp(show.startsAt)} path={'/admin/shows/' + show.id + '/cancel'}
        impact="Sales and entry stop immediately. All holds will be released and paid bookings refunded in batches. This cannot be undone."
        done={done} success="Cancellation accepted. Refresh to follow order and refund progress." />}
    </div>}>
    <label>Show title<input type="search" name="q" maxLength={150} placeholder="Find a performance" /></label>
  </Records>
}

export function Audit() {
  return <Records<Activity> title="Audit history" path="/admin/audit" empty="Try a wider search."
    row={item => <div className="ops-row">
      <div>
        <h2>{human(item.action)}</h2>
        <p>{item.actor} · {stamp(item.createdAt)}</p>
        {item.reason && <p className="ops-reason">{item.reason}</p>}
      </div>
      <span className="ops-meta">{human(item.entityType)} {short(item.entityId)}<br />Request {short(item.requestId)}</span>
    </div>}>
    <label>Actor<input name="actor" type="search" maxLength={80} placeholder="Display name" /></label>
    <label>Action<input name="action" type="search" maxLength={80} placeholder="CHECK_IN" /></label>
    <label>Date (IST)<input name="date" type="date" /></label>
  </Records>
}

export function Health() {
  return <>
    <Title title="Health"><Refresh /></Title>
    <Resource<HealthReport> path="/admin/health">{health => <>
      <section className="panel ops-row">
        <div><h2>Database</h2><p>Last checked {stamp(health.asOf)}</p></div>
        <span className="state">{health.database ?? 'Unknown'}</span>
      </section>
      <section className="panel ops-guide">
        <h2>Background work</h2>
        <dl className="ops-health">
          <div><dt>Ready</dt><dd>{health.readyJobs ?? 'Unknown'}</dd></div>
          <div><dt>Running</dt><dd>{health.runningJobs ?? 'Unknown'}</dd></div>
          <div><dt>Stale jobs</dt><dd>{health.staleJobs ?? 'Unknown'}</dd></div>
          <div><dt>Exhausted retries</dt><dd>{health.deadJobs ?? 'Unknown'}</dd></div>
        </dl>
        <p>Oldest ready job · {health.oldestReadyAt ? stamp(health.oldestReadyAt) : health.readyJobs === 0 ? 'None' : 'Unknown'}</p>
        <Link className="nav-link" to="/admin/payments" state={{ review: true }}>Check payments needing review</Link>
      </section>
    </>}</Resource>
  </>
}
