import { type FormEvent, type ReactNode, useEffect, useRef, useState } from 'react'
import { ChevronDown, MapPin, Search, SlidersHorizontal, TicketCheck, Tickets, UserRound, X } from 'lucide-react'
import { Link, useNavigate } from 'react-router'
import { categories, category, paise, price } from '../catalog'
import { eventsUrl, useFilters } from './catalog'

export function SearchHeader({ brand }: { brand: ReactNode }) {
  const filters = useFilters()
  const navigate = useNavigate()
  const [cityOpen, setCityOpen] = useState(false)
  const city = filters.get('city') || 'All cities'
  const query = filters.get('q') ?? ''
  return <header className="guide-header">
    <div className="guide-wrap guide-nav">
      {brand}
      <button className="guide-city" aria-label={'Change city, ' + city} onClick={() => setCityOpen(true)}>
        <MapPin aria-hidden /><span>{city}</span><ChevronDown aria-hidden />
      </button>
      <form className="guide-search" role="search" onSubmit={event => {
        event.preventDefault()
        const q = String(new FormData(event.currentTarget).get('q') ?? '')
        navigate(eventsUrl(filters, { q }))
      }}>
        <button aria-label="Search" type="submit"><Search aria-hidden /></button>
        <input key={query} name="q" type="search" maxLength={150} aria-label="Search events or venues"
          defaultValue={query} placeholder="Search events or venues" />
      </form>
      <Link className="browse-link" to="/events"><Tickets aria-hidden /> All events</Link>
      <Link className="browse-link" to="/bookings"><TicketCheck aria-hidden /> My bookings</Link>
      <Link className="guide-outline account-link" to="/account" aria-label="My account">
        <UserRound aria-hidden /><span>My account</span>
      </Link>
      {cityOpen && <FilterSheet cityOnly dismiss={() => setCityOpen(false)} />}
    </div>
  </header>
}

const rupees = (value: string | null) => value && Number.isSafeInteger(Number(value))
  ? (Number(value) / 100).toFixed(2) : ''

function FilterSheet({ dismiss, cityOnly = false }: { dismiss: () => void, cityOnly?: boolean }) {
  const dialog = useRef<HTMLDialogElement>(null)
  const [error, setError] = useState('')
  const navigate = useNavigate()
  const filters = useFilters()
  useEffect(() => { dialog.current?.showModal() }, [])

  function apply(changes: Record<string, string>) {
    dialog.current?.close()
    navigate(eventsUrl(filters, changes))
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    const value = (key: string) => String(fields.get(key) ?? '').trim()
    const city = value('city')
    if (cityOnly) return apply({ city })
    const low = value('min') ? paise(value('min')) : undefined
    const high = value('max') ? paise(value('max')) : undefined
    if (low === null || high === null) return setError('Use rupees with up to two decimal places.')
    if (low !== undefined && high !== undefined && high < low) {
      return setError('Maximum price must be at least the minimum price.')
    }
    apply({ city, category: value('category'), date: value('date'),
      minPaise: String(low ?? ''), maxPaise: String(high ?? '') })
  }

  return <dialog ref={dialog} aria-labelledby="filter-heading" className="guide-sheet" onClose={dismiss}>
    <form onSubmit={submit}>
      <div className="guide-row">
        <h2 id="filter-heading">{cityOnly ? 'Choose your city' : 'Filters'}</h2>
        <button type="button" aria-label="Close" onClick={() => dialog.current?.close()}><X aria-hidden /></button>
      </div>
      <label>City<input name="city" maxLength={100} defaultValue={filters.get('city') ?? ''} placeholder="All cities" /></label>
      {cityOnly ? <div className="guide-choices">
        {['', 'Delhi'].map(name => <button key={name} type="button" className="guide-outline"
          onClick={() => apply({ city: name })}>{name || 'All cities'}</button>)}
      </div> : <>
        <label>Category<select name="category" defaultValue={filters.get('category') ?? ''}>
          <option value="">All events</option>
          {Object.entries(categories).map(([key, name]) => <option value={key} key={key}>{name}</option>)}
        </select></label>
        <label>Show date<input type="date" name="date" defaultValue={filters.get('date') ?? ''} /></label>
        <div className="guide-prices">
          <label>Minimum price (₹)<input inputMode="decimal" name="min" placeholder="0"
            defaultValue={rupees(filters.get('minPaise'))} /></label>
          <label>Maximum price (₹)<input inputMode="decimal" name="max" placeholder="Any"
            defaultValue={rupees(filters.get('maxPaise'))} /></label>
        </div>
      </>}
      {error && <p role="alert">{error}</p>}
      <button type="submit" className="guide-button">{cityOnly ? 'Set city' : 'Apply filters'}</button>
    </form>
  </dialog>
}

export function FilterBar({ featured }: { featured: boolean }) {
  const filters = useFilters()
  const [open, setOpen] = useState(false)
  const city = filters.get('city')
  const selected = filters.get('category') ?? ''
  const date = filters.get('date')
  const low = filters.get('minPaise')
  const high = filters.get('maxPaise')
  const title = featured ? 'More in ' + city : city ? 'Events in ' + city : 'All events'
  const Heading = featured ? 'h2' : 'h1'
  const summary = [filters.get('q') && '“' + filters.get('q') + '”', selected && category(selected),
    date, low && 'From ' + price(Number(low)), high && 'Up to ' + price(Number(high))].filter(Boolean).join(' · ')
  return <div className="guide-filters">
    <div className="guide-row">
      <Heading>{title}</Heading>
      <button className="guide-outline" onClick={() => setOpen(true)}><SlidersHorizontal aria-hidden /> Filters</button>
    </div>
    <nav className="guide-choices category-links" aria-label="Categories">
      {['', ...Object.keys(categories)].map(key => <Link key={key} className="guide-outline"
        to={eventsUrl(filters, { category: key })} aria-current={key === selected ? 'page' : undefined}>
        {key ? category(key) : 'All events'}
      </Link>)}
    </nav>
    {(summary || !featured && filters.size > 0) && <div className="guide-row guide-summary">
      <span>{summary}</span><Link className="nav-link" to="/events">Clear filters</Link>
    </div>}
    {open && <FilterSheet dismiss={() => setOpen(false)} />}
  </div>
}
