import { useEffect, type ReactNode } from 'react'
import { ArrowLeft, ArrowRight, CalendarDays, Clock3, MapPin, RefreshCw, Ticket, Accessibility } from 'lucide-react'
import { Link, useLocation, useParams, useSearchParams } from 'react-router'
import { category, price, when } from '../catalog'
import { CatalogRead } from './CatalogRead'
import { FilterBar } from './Filters'
import {
  artwork, availability, eventsUrl, eventUrl, localTime, range, useFilters, validateDetail, validateResults,
  type Card, type Detail, type Show,
} from './catalog'

function Guide({ children }: { children: ReactNode }) {
  const { pathname, search } = useLocation()
  const page = new URLSearchParams(search).get('cursor')
  useEffect(() => { window.scrollTo(0, 0) }, [pathname, page])
  return <>
    <main className="guide-wrap guide">{children}</main>
    <footer className="guide-footer">
      <div className="guide-wrap guide-row">
        <span>ReserveX · Demo events</span><Link className="nav-link" to="/status">System status</Link>
      </div>
    </footer>
  </>
}

function Feature({ item }: { item: Card }) {
  const filters = useFilters()
  const show = item.nextShow
  return <section className="feature">
    <img className="feature-photo" src={artwork(item)} alt="" fetchPriority="high" />
    <div>
      <p className="guide-label">Featured {category(item.category).toLowerCase()}</p>
      <h1>{item.title}</h1>
      <p className="guide-meta"><CalendarDays aria-hidden />{localTime(show)}</p>
      <p className="guide-meta"><MapPin aria-hidden />{show.venueName}, {show.city}</p>
      {show.state !== 'ON_SALE' && <p className="guide-meta">{availability(show)}</p>}
      <div className="feature-action">
        {item.fromPaise !== null && <div><span>Tickets</span><strong>From {price(item.fromPaise)}</strong></div>}
        <Link className="guide-button" to={eventUrl(item, filters)}>View show <ArrowRight aria-hidden /></Link>
      </div>
    </div>
  </section>
}

function Poster({ item }: { item: Card }) {
  const filters = useFilters()
  const show = item.nextShow
  return <Link className="guide-poster" to={eventUrl(item, filters)}>
    <img src={artwork(item)} alt="" loading="lazy" />
    <h3>{item.title}</h3>
    <div>
      <time dateTime={show.startsAt}>{when(show.startsAt, show.timezone, { day: 'numeric', month: 'short' })}</time>
      {item.fromPaise !== null && <b>From {price(item.fromPaise)}</b>}
    </div>
    <p>{show.venueName}, {show.city}</p>
    {show.state !== 'ON_SALE' && <p className="guide-state">{availability(show)}</p>}
  </Link>
}

export function Browse() {
  const location = useLocation()
  const filters = useFilters()
  const home = location.pathname === '/' && filters.size === 1
  return <Guide>
    <title>Discover events · ReserveX</title>
    <CatalogRead path={eventsUrl(filters)} validate={validateResults}>{data => {
      const feature = home && data.items[0]
      const rest = feature ? data.items.slice(1) : data.items
      return <>
        {feature && <Feature item={feature} />}
        <FilterBar featured={Boolean(feature)} />
        {rest.length ? <ul className="poster-grid">
          {rest.map(item => <li key={item.id}><Poster item={item} /></li>)}
        </ul> : <section className="guide-message">
          <h2>{feature ? 'That’s the full line-up' : 'No events found'}</h2>
          <p>{filters.size ? 'Try a different city or broaden your search.' : 'Check back for newly published shows.'}</p>
          {feature && <Link className="nav-link" to="/events">Explore all cities</Link>}
        </section>}
        <nav className="guide-row guide-pages" aria-label="Result pages">
          {filters.has('cursor') && <Link className="nav-link" to={eventsUrl(filters, { cursor: '' })}>
            <ArrowLeft aria-hidden /> First page
          </Link>}
          {data.nextCursor && <Link className="nav-link" to={eventsUrl(filters, { cursor: data.nextCursor })}>
            Next events <ArrowRight aria-hidden />
          </Link>}
        </nav>
      </>
    }}</CatalogRead>
  </Guide>
}

export function EventPage() {
  const { id } = useParams()
  const filters = useFilters()
  return <Guide>
    <Link className="nav-link guide-back" to={eventsUrl(filters)}><ArrowLeft aria-hidden /> Back to events</Link>
    <CatalogRead path={'/events/' + encodeURIComponent(id!)} validate={validateDetail}>
      {(detail, refresh) => <ShowPicker event={detail} refresh={refresh} />}
    </CatalogRead>
  </Guide>
}

function duration(show: Show) {
  const minutes = Math.ceil((Date.parse(show.endsAt) - Date.parse(show.startsAt)) / 60000)
  const hours = Math.floor(minutes / 60)
  return [hours && hours + ' hr', minutes % 60 && minutes % 60 + ' min'].filter(Boolean).join(' ')
}

function ShowPicker({ event, refresh }: { event: Detail, refresh: () => void }) {
  const [params, setParams] = useSearchParams()
  const requested = params.get('show')
  const target = requested ? event.shows.find(show => show.id === requested)
    : event.shows.find(show => show.state === 'ON_SALE') ?? event.shows[0]
  const selected = target?.state === 'ON_SALE' ? target : undefined
  const possible = event.shows.some(show => show.state === 'ON_SALE')

  // Use the server clock to re-read at a sales boundary. Tab restoration also refreshes this snapshot.
  useEffect(() => {
    const changes = event.shows.flatMap(show => [show.salesOpenAt, show.salesCloseAt, show.startsAt, show.cancelUntil]
      .map(time => Date.parse(time) - Date.parse(show.serverNow)).filter(delay => delay > 0))
    if (changes.length === 0) return
    const timer = setTimeout(refresh, Math.min(...changes, 2_000_000_000) + 100)
    return () => clearTimeout(timer)
  }, [event, refresh])

  function choose(show: Show) {
    const next = new URLSearchParams(params)
    next.set('show', show.id)
    setParams(next, { replace: true })
  }

  return <article className="event-detail">
    <title>{event.title + ' · ReserveX'}</title>
    <div className="event-story">
      <img src={artwork(event)} alt="" />
      <p className="guide-label">{category(event.category)}</p>
      <h1>{event.title}</h1>
      <p className="event-copy-text">{event.description}</p>
    </div>
    <div className="event-dates">
      <div className="guide-row">
        <h2 id="show-heading">Choose a show</h2>
        <button className="nav-link" onClick={refresh}><RefreshCw aria-hidden /> Refresh</button>
      </div>
      {requested && !selected && target?.state !== 'UPCOMING' && <p role="alert">This show is no longer available. {possible
        ? 'Choose another show.' : 'Check the other dates below.'}</p>}
      <fieldset aria-labelledby="show-heading">
        {event.shows.map(show => <label key={show.id} className="show-choice">
          <input type="radio" name="show" value={show.id} disabled={show.state !== 'ON_SALE'}
            checked={selected?.id === show.id} onChange={() => choose(show)} />
          <span>
            <strong>{localTime(show)}</strong>
            <span>{show.venueName}, {show.city} · {duration(show)}</span>
            <span className="guide-row"><span>{range(show)}</span><span className="guide-state">{availability(show)}</span></span>
          </span>
        </label>)}
      </fieldset>
      <div aria-live="polite">
        {target && <ShowSummary show={target} />}
        {!possible && <p className="no-sales">No shows are on sale right now. Check back later or browse other events.</p>}
      </div>
      <div className="guide-policy">
        <h3>Before you book</h3>
        <p>Choose up to {event.maxSeats} seats for one show. A confirmed hold gives you {event.holdSeconds / 60} minutes to pay.</p>
        <p>Demo only. Choosing a show does not reserve seats.</p>
      </div>
      {selected && <Link className="primary-action mt-4" to={'/shows/' + selected.id + '/seats'}>
        Choose seats <ArrowRight aria-hidden />
      </Link>}
    </div>
  </article>
}

function ShowSummary({ show }: { show: Show }) {
  const accessible = show.accessibleRemaining
  const passed = Date.parse(show.serverNow) > Date.parse(show.cancelUntil)
  return <section className="show-summary">
    <h3>{show.state === 'ON_SALE' ? 'Selected show' : 'Show details'}</h3>
    <p className="guide-meta"><CalendarDays aria-hidden />{localTime(show)}</p>
    <p className="guide-meta"><MapPin aria-hidden /><span>{show.venueName}, <span>{show.address}</span>, {show.city}</span></p>
    <p className="guide-meta"><Accessibility aria-hidden />{accessible
      ? accessible + (accessible === 1 ? ' wheelchair space available' : ' wheelchair spaces available')
      : 'No wheelchair spaces available'}</p>
    <p className="guide-meta"><Clock3 aria-hidden />{show.state === 'CLOSED' ? 'Sales closed ' : 'Sales close '}
      {localTime(show, show.salesCloseAt)}</p>
    <p className="guide-meta"><Ticket aria-hidden />{passed ? 'Cancellation closed on ' : 'Full cancellation until '}
      {localTime(show, show.cancelUntil)}</p>
  </section>
}
