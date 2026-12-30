import { CalendarDays, ChartColumn, MapPin, Pencil, ScanLine, Ticket, UsersRound } from 'lucide-react'
import { Link } from 'react-router'
import { category, eventsPath, price, when, type Listing, type Show } from './api'
import { Status } from './Workspace'
import artwork from './stage.svg'

export function EventBanner({ event, organizer }: { event: Listing, organizer?: string }) {
  return (
    <article className="event-banner">
      <title>{event.title + ' · ReserveX'}</title>
      <div className="event-copy">
        <div className="tools">
          <Status value={event.status} />
          <span className="eyebrow">{category(event.category)}</span>
        </div>
        <h1>{event.title}</h1>
        {organizer && <p className="organizer">Organized by <b>{organizer}</b></p>}
        <p className="description">{event.description}</p>
      </div>
      <img src={artwork} alt="" />
    </article>
  )
}

function ScheduleCard({ show, edit, conflict, operations }: {
  show: Show, edit?: string, conflict: boolean, operations: boolean,
}) {
  const { seats, timezone, startsAt } = show
  const available = seats.filter(s => !s.blocked)
  const blocked = seats.filter(s => s.blocked)
  const rates = new Map<string, number>()
  for (const seat of seats) rates.set(seat.sectionName, seat.pricePaise)
  const time = (utc: string) => when(utc, timezone, { timeStyle: 'short' })
  return (
    <article className={'panel performance' + (conflict ? ' conflict' : '')}>
      <div className="performance-top">
        <div className="calendar" aria-hidden>
          <span>{when(startsAt, timezone, { month: 'short' })}</span>
          <b>{when(startsAt, timezone, { day: '2-digit' })}</b>
        </div>
        <div className="performance-info">
          <h3>{when(startsAt, timezone, { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' })}</h3>
          <p>{time(startsAt)} – {when(startsAt, timezone, { dateStyle: 'short' }) === when(show.endsAt, timezone, { dateStyle: 'short' })
            ? time(show.endsAt) : when(show.endsAt, timezone)} · {timezone}</p>
          <p><MapPin aria-hidden /> {show.venueName}, {show.city}</p>
        </div>
        {edit && <Link className="nav-link" to={edit}><Pencil aria-hidden /> Edit show</Link>}
      </div>
      {operations && <div className="tools show-tools">
        <Link className="nav-link" to={'/organizer/shows/' + show.id + '/analytics'}><ChartColumn aria-hidden /> Analytics</Link>
        <Link className="nav-link" to={'/organizer/shows/' + show.id + '/attendees'}><UsersRound aria-hidden /> Attendees</Link>
        {show.status === 'PUBLISHED' &&
          <Link className="nav-link" to={'/organizer/shows/' + show.id + '/scan'}><ScanLine aria-hidden /> Check in</Link>}
      </div>}
      {conflict && <p className="warning">Venue conflict. This time overlaps another performance.</p>}
      <div className="inventory">
        <span><Ticket aria-hidden /> {available.length} of {seats.length} seats unblocked</span>
        {[...rates].map(([name, amount]) => <span key={name}>{name} <b>{price(amount)}</b></span>)}
      </div>
      <details>
        <summary>Sales window and blocked seats</summary>
        <p>Opens {when(show.salesOpenAt, timezone)} · Closes {when(show.salesCloseAt, timezone)}</p>
        <p>Blocked seats · {blocked.map(s => s.label).join(', ') || 'None'}</p>
      </details>
    </article>
  )
}

export function Performances({ event, edit = false, conflicts = [], operations = false }: {
  event: Listing, edit?: boolean, conflicts?: string[], operations?: boolean
}) {
  const path = eventsPath + '/' + event.id + '/shows'
  return <>
    <div className="section-heading">
      <h2>Shows <span className="count">{event.shows.length}</span></h2>
      {edit && <Link className="ghost" to={path}><CalendarDays aria-hidden /> Add show</Link>}
    </div>
    {event.shows.length === 0 && <div className="panel empty">
      <CalendarDays aria-hidden /><h3>No shows yet</h3><p>Add a date, venue and seat prices to submit this event.</p>
    </div>}
    {event.shows.map(show => <ScheduleCard key={show.id} show={show} operations={operations}
      edit={edit ? path + '?edit=' + show.id : undefined} conflict={conflicts.includes(show.id)} />)}
  </>
}
